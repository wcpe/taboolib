package taboolib.common.classloader;

import java.net.URL;
import java.net.URLClassLoader;
import java.util.Collection;
import java.util.HashSet;
import java.util.ServiceLoader;
import java.util.Set;

public class IsolatedClassLoader extends URLClassLoader {

    /**
     * 当前项目正在使用的加载器
     * 由 "插件主类" 初始化
     */
    public static IsolatedClassLoader INSTANCE;

    private final Set<String> excludedClasses = new HashSet<>();
    private final Set<String> excludedPackages = new HashSet<>();

    /**
     * 自打包模式判定：插件 jar 内带有 `META-INF/taboolib/bundled.properties` 时，
     * TabooLib 模块已内嵌在插件 jar 里，应由插件类加载器统一加载。
     */
    private static boolean isBundled(Class<?> clazz) {
        ClassLoader loader = clazz.getClassLoader();
        return loader != null && loader.getResource("META-INF/taboolib/bundled.properties") != null;
    }

    public static void init(Class<?> clazz) {
        // 自打包模式：模块类就在插件 jar 内，隔离加载器不能再持有插件 jar。
        // 它是 child-first（先在自己 URL 里找），会把同一批类再定义一份，
        // 与插件类加载器里的副本冲突（LinkageError: bad field type alias）。
        // 这里改用空 URL —— 隔离加载器退化成「只走父级」的代理。
        if (isBundled(clazz)) {
            INSTANCE = new IsolatedClassLoader(new URL[0], clazz.getClassLoader());
            INSTANCE.excludedClasses.add(clazz.getName());
        } else {
            // 初始化隔离类加载器
            INSTANCE = new IsolatedClassLoader(clazz);
        }
        // 登记到共享空间：共享加载器里的叶子库（reflex 等）解析插件类时，会回落到本插件的隔离加载器
        SharedLibrarySpace.registerParticipant(INSTANCE);
        // 加载启动类
        try {
            Class<?> delegateClass = Class.forName("taboolib.common.PrimitiveLoader", false, INSTANCE);
            Object delegateObject = delegateClass.getConstructor().newInstance();
            delegateClass.getMethod("init").invoke(delegateObject);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public IsolatedClassLoader(Class<?> clazz) {
        this(new URL[]{clazz.getProtectionDomain().getCodeSource().getLocation()}, clazz.getClassLoader());
        excludedClasses.add(clazz.getName());
    }

    public IsolatedClassLoader(URL[] urls, ClassLoader parent) {
        super(urls, parent);

        // 默认排除类
        excludedPackages.add("java.");
        // JavaPlugin 直接访问
        excludedClasses.add("taboolib.common.classloader.IsolatedClassLoader");

        // 储存数据
        excludedClasses.add("taboolib.common.TabooLib");
        excludedClasses.add("taboolib.common.TabooLib$1");
        excludedClasses.add("taboolib.common.TabooLib$2");
        excludedClasses.add("taboolib.common.TabooLib$ClassFinder");
        // 上下文注册表必须全进程唯一一份：P2 起生命周期/扫描/注入全部按上下文隔离，
        // 若隔离加载器再各自定义一份 TabooLibContext，模块 init 期注册的模板与
        // 平台入口 claim 的上下文会落进不同的注册表（split-brain），模板传播整体失效
        excludedClasses.add("taboolib.common.TabooLibContext");
        excludedClasses.add("taboolib.common.ClassAppender");
        excludedClasses.add("taboolib.common.ClassAppender$Callback");

        // 其他插件访问
        excludedClasses.add("taboolib.common.platform.Plugin");
        excludedClasses.add("taboolib.common.OpenAPI");
        excludedClasses.add("taboolib.common.OpenListener");
        excludedClasses.add("taboolib.common.OpenResult");

        // 交叉访问
        excludedClasses.add("taboolib.common.LifeCycle");
        excludedClasses.add("taboolib.common.LifeCycleTask");
        excludedClasses.add("taboolib.common.PrimitiveIO");
        // 引导和运行时注入可能由不同加载器执行，统计必须汇入同一份框架。
        excludedClasses.add("taboolib.common.CacheStatistics");
        excludedClasses.add("taboolib.common.DependencySource");
        excludedClasses.add("taboolib.common.PrimitiveSettings");
        excludedClasses.add("taboolib.common.SharedFrameworkCheck");
        excludedClasses.add("taboolib.common.platform.Platform");
        excludedClasses.add("taboolib.common.platform.PlatformSide");

        // Load excluded classes and packages by SPI
        ServiceLoader<IsolatedClassLoaderConfig> serviceLoader = ServiceLoader.load(IsolatedClassLoaderConfig.class, parent);
        for (IsolatedClassLoaderConfig config : serviceLoader) {
            Set<String> configExcludedClasses = config.excludedClasses();
            if (configExcludedClasses != null && !configExcludedClasses.isEmpty()) {
                excludedClasses.addAll(configExcludedClasses);
            }
            Set<String> configExcludedPackages = config.excludedPackages();
            if (configExcludedPackages != null && !configExcludedPackages.isEmpty()) {
                excludedPackages.addAll(configExcludedPackages);
            }
        }
    }

    @Override
    public void addURL(URL url) {
        super.addURL(url);
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        return loadClass(name, resolve, true);
    }

    public Class<?> loadClass(String name, boolean resolve, boolean checkParents) throws ClassNotFoundException {
        synchronized (getClassLoadingLock(name)) {
            Class<?> findClass = findLoadedClass(name);
            // Check isolated classes and libraries before parent to:
            //   - prevent accessing classes of other plugins
            //   - prevent the usage of old patch classes (which stay in memory after reloading)
            // 在检查父类加载器之前先检查隔离的类和库：
            //   - 防止访问其他插件的类
            //   - 防止使用旧的补丁类（这些类在重新加载后仍然存在于内存中）
            if (findClass == null && !excludedClasses.contains(name)) {
                boolean flag = true;
                for (String excludedPackage : excludedPackages) {
                    if (name.startsWith(excludedPackage)) {
                        flag = false;
                        break;
                    }
                }
                if (flag) {
                    findClass = findClassOrNull(name);
                }
            }
            if (findClass == null && checkParents) {
                findClass = loadClassFromParentOrNull(name);
            }
            // 共享空间兜底：叶子库（reflex 等）注入进程级共享加载器后，隔离空间中的框架类
            // 需要经这里解析到它们。共享加载器与插件加载器是兄弟关系，无法靠 parent 链到达，
            // 只能在此显式查找。查找结果不缓存为本地定义（共享类由共享加载器定义，身份唯一）。
            if (findClass == null) {
                findClass = loadClassFromSharedSpaceOrNull(name);
            }
            if (findClass == null) {
                throw new ClassNotFoundException(name);
            }
            if (resolve) {
                resolveClass(findClass);
            }
            return findClass;
        }
    }

    /**
     * 仅在自身 URL 中查找类（不走共享空间）；排除类与包按隔离语义交给父级（PluginClassLoader）加载。
     * 供共享空间的共享加载器回落查找插件类使用，避免父级（Paper 插件类加载器组）
     * 把属于其他插件的类交给本插件的 PluginClassLoader 定义。
     */
    public Class<?> findOwnClassOrNull(String name) {
        boolean excluded = excludedClasses.contains(name);
        if (!excluded) {
            for (String excludedPackage : excludedPackages) {
                if (name.startsWith(excludedPackage)) {
                    excluded = true;
                    break;
                }
            }
        }
        if (excluded) {
            // 排除类（如跨插件 SPI 接口）本就由父级（PluginClassLoader）加载
            return loadClassFromParentOrNull(name);
        }
        synchronized (getClassLoadingLock(name)) {
            Class<?> loaded = findLoadedClass(name);
            return loaded != null ? loaded : findClassOrNull(name);
        }
    }

    /**
     * 经进程级共享库空间解析类（叶子库共享用）。
     * 若尚未创建共享空间或共享空间中不存在该类，返回 null。
     */
    private Class<?> loadClassFromSharedSpaceOrNull(String name) {
        // 递归保护：共享加载器正在回落询问插件加载器时，禁止这里再查回共享加载器（否则会无限递归）
        if (SharedLibrarySpace.isResolvingParticipants()) {
            return null;
        }
        try {
            ClassLoader shared = SharedLibrarySpace.get();
            if (shared != null && shared != this) {
                return shared.loadClass(name);
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private Class<?> findClassOrNull(String name) {
        try {
            return findClass(name);
        } catch (ClassNotFoundException ignored) {
            return null;
        }
    }

    private Class<?> loadClassFromParentOrNull(String name) {
        try {
            return getParent().loadClass(name);
        } catch (ClassNotFoundException ignored) {
            return null;
        }
    }

    public void addExcludedClass(String name) {
        excludedClasses.add(name);
    }

    public void addExcludedClasses(Collection<String> names) {
        excludedClasses.addAll(names);
    }

    public void addExcludedPackage(String name) {
        excludedPackages.add(name);
    }

    public void addExcludedPackages(Collection<String> names) {
        excludedPackages.addAll(names);
    }
}

