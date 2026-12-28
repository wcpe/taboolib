package taboolib.common.classloader;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import taboolib.common.ClassAppender;
import taboolib.common.PrimitiveIO;
import taboolib.common.PrimitiveSettings;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.security.AccessController;
import java.security.PrivilegedAction;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 跨插件共享的叶子库空间。
 * <p>
 * 不同插件拥有各自的类加载器，同名类在不同加载器中是不同的 Class，无法共享。本类通过
 * {@link System#getProperties()}（{@link Properties} 继承 {@code Hashtable<Object,Object>}，
 * 任何类加载器都可见）注册一个进程级的 {@link URLClassLoader}，让所有插件把没有插件状态的
 * 叶子库（reflex/analyser、ASM、jar-relocator 等注入其中的 jar）都交给它定义，从而在整个
 * 服务端只保留一份。
 * <p>
 * key 必须是纯 String（不能用 Class 作 key，否则不同加载器里的同名 Class 互不相等）。
 * 注册表键统一加 {@code taboolib.shared-space.} 前缀，避免与其它插件冲突。
 * <p>
 * 非隔离模式下类共享由服务端插件加载器组完成，本类只负责"已注入"登记；隔离模式或
 * 服务器不支持跨插件查找时，由本类的共享加载器兜底。
 */
public final class SharedLibrarySpace {

    /**
     * 注册表键前缀
     * <p>
     * 用 {@link PrimitiveSettings#ID} 拼接而不是字面量 "taboolib"：构建期 Gradle 插件会把
     * 字面量重写成 {@code <插件包名>.taboolib}，不同插件的包名不同会导致注册键不一致、
     * 跨插件共享静默失效；{@code "!taboolib".substring(1)} 形式的 ID 不会被重写。
     */
    public static final String REGISTRY_PREFIX = PrimitiveSettings.ID + ".shared-space.";

    /**
     * 当前共享加载器的注册键（值是 URLClassLoader 对象本身）
     */
    private static final String SPACE_KEY = REGISTRY_PREFIX + "loader";

    /**
     * 已注入的命名空间集合前缀（值是以逗号分隔的命名空间键）
     */
    private static final String INJECTED_KEY = REGISTRY_PREFIX + "injected";

    /**
     * 参与共享空间的插件类加载器列表（值是 {@code List<WeakReference<ClassLoader>>}）。
     * 共享加载器在自身找不到类时回落询问这些加载器，用于 reflex 等共享叶子库解析插件类。
     */
    private static final String PARTICIPANTS_KEY = REGISTRY_PREFIX + "participants";

    /**
     * 共享加载器「正在回落询问插件加载器」的线程级状态（进程级共享的 ThreadLocal 对象）。
     * 防止 共享加载器 → 插件隔离加载器 → 共享兜底 → 共享加载器 的递归死循环。
     */
    private static final String RESOLVING_KEY = REGISTRY_PREFIX + "resolving";

    private SharedLibrarySpace() {
    }

    /**
     * 加入（或创建）共享空间。
     * <p>
     * 注意：不能按 {@code SharedLibrarySpace.class} 加锁——每个插件都内嵌一份 common 模块，
     * 各插件加载器里存在多份同名但不同的 Class 副本，锁不住跨插件的并发创建。
     * 这里改以 JVM 全局唯一的 {@link System#getProperties()} 对象作为锁。
     *
     * @param parent 共享加载器的父加载器（应为插件加载器的最近非插件祖先）
     * @return 进程级共享加载器；并发创建时只保留先注册的那一个
     */
    @NotNull
    public static URLClassLoader join(@NotNull ClassLoader parent) {
        Properties properties = System.getProperties();
        synchronized (properties) {
            Object existing = properties.get(SPACE_KEY);
            if (existing instanceof URLClassLoader) {
                return (URLClassLoader) existing;
            }
            URLClassLoader loader = ClassAppender.createSharedLoader(parent, PARTICIPANTS_KEY, resolvingState());
            properties.put(SPACE_KEY, loader);
            PrimitiveIO.debug("已创建叶子库共享空间，父加载器：{0}", String.valueOf(parent));
            return loader;
        }
    }

    /**
     * 获取已注册的共享加载器。
     *
     * @return 共享加载器；尚未创建时为 null
     */
    @Nullable
    public static URLClassLoader get() {
        Object existing = System.getProperties().get(SPACE_KEY);
        return existing instanceof URLClassLoader ? (URLClassLoader) existing : null;
    }

    /**
     * 登记参与共享空间的插件类加载器（隔离模式下的 IsolatedClassLoader）。
     * <p>
     * 共享加载器与插件隔离加载器是兄弟关系，共享加载器里的 reflex 用单参
     * {@code Class.forName(name)}（以其自身加载器为调用者加载器）解析插件类时找不到，
     * 需要回落询问这里登记的加载器。使用弱引用，避免插件卸载后仍被共享空间钉住。
     *
     * @param loader 插件类加载器
     */
    public static void registerParticipant(@NotNull ClassLoader loader) {
        Properties properties = System.getProperties();
        synchronized (properties) {
            Object existing = properties.get(PARTICIPANTS_KEY);
            List<WeakReference<ClassLoader>> list;
            if (existing instanceof List) {
                //noinspection unchecked
                list = (List<WeakReference<ClassLoader>>) existing;
            } else {
                list = new CopyOnWriteArrayList<>();
                properties.put(PARTICIPANTS_KEY, list);
            }
            for (WeakReference<ClassLoader> ref : list) {
                if (ref.get() == loader) {
                    return;
                }
            }
            list.add(new WeakReference<>(loader));
        }
    }

    /** 卸载后立即停止回落查询该插件，并顺带清除已失效的弱引用。 */
    public static void unregisterParticipant(@Nullable ClassLoader loader) {
        Properties properties = System.getProperties();
        synchronized (properties) {
            Object raw = properties.get(PARTICIPANTS_KEY);
            if (raw instanceof List) {
                ((List<?>) raw).removeIf(item -> {
                    Object participant = item instanceof WeakReference ? ((WeakReference<?>) item).get() : item;
                    return participant == null || participant == loader;
                });
            }
        }
    }

    /**
     * 共享加载器是否正在回落询问插件加载器（供 IsolatedClassLoader 的共享兜底做递归保护）。
     */
    static boolean isResolvingParticipants() {
        return Boolean.TRUE.equals(resolvingState().get());
    }

    @SuppressWarnings("unchecked")
    private static ThreadLocal<Boolean> resolvingState() {
        Properties properties = System.getProperties();
        synchronized (properties) {
            Object existing = properties.get(RESOLVING_KEY);
            if (existing instanceof ThreadLocal) {
                return (ThreadLocal<Boolean>) existing;
            }
            ThreadLocal<Boolean> state = new ThreadLocal<>();
            properties.put(RESOLVING_KEY, state);
            return state;
        }
    }

    /**
     * 进程级共享叶子库加载器。
     * <p>
     * 自身找不到类时，回落询问已登记的插件类加载器（{@link #registerParticipant}）：
     * 共享加载器的父级被刻意跳过插件加载器（见 {@link #findSharedParent}），因此看不到插件类；
     * 而共享出去的 reflex 在分析插件类时需要用调用者加载器（即本加载器）解析插件类。
     */
    static final class SharedLoader extends URLClassLoader {

        private final String participants;
        private final ThreadLocal<Boolean> resolving;

        // 共享加载器本身不引用外层类。隔离构造栈，避免 URLClassLoader 的访问上下文保留创建者。
        @SuppressWarnings("removal")
        public static URLClassLoader create(ClassLoader parent, String participants, ThreadLocal<Boolean> resolving) {
            return AccessController.doPrivileged((PrivilegedAction<URLClassLoader>)
                    () -> new SharedLoader(parent, participants, resolving));
        }

        private SharedLoader(ClassLoader parent, String participants, ThreadLocal<Boolean> resolving) {
            super(new URL[0], parent);
            this.participants = participants;
            this.resolving = resolving;
        }

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            try {
                return super.findClass(name);
            } catch (ClassNotFoundException ex) {
                Object raw = System.getProperties().get(participants);
                if (!(raw instanceof List) || Boolean.TRUE.equals(resolving.get())) {
                    throw ex;
                }
                // 递归保护：回落查找期间 IsolatedClassLoader 的共享兜底不再查回共享加载器
                resolving.set(Boolean.TRUE);
                try {
                    for (Object item : (List<?>) raw) {
                        Object candidate = item instanceof WeakReference ? ((WeakReference<?>) item).get() : item;
                        if (!(candidate instanceof ClassLoader) || candidate == this) {
                            continue;
                        }
                        // 各插件内嵌的 common 类是不同的类副本，只能按方法名反射调用：
                        // 只查该插件隔离加载器自身的 URL（findOwnClassOrNull），不走父级与 Paper 插件组，
                        // 否则会把属于其他插件的类交给其 PluginClassLoader 定义，破坏隔离语义。
                        try {
                            Method lookup = candidate.getClass().getMethod("findOwnClassOrNull", String.class);
                            Object found = lookup.invoke(candidate, name);
                            if (found instanceof Class) {
                                return (Class<?>) found;
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                } finally {
                    resolving.remove();
                }
                throw ex;
            }
        }
    }

    /**
     * 登记某命名空间已被注入。
     *
     * @param namespaceKey 命名空间键（如 {@code reflex:v1_2_5_wcpe_1}）
     * @return true 表示本次是首次注入；false 表示此前已注入过
     */
    public static boolean markInjected(@NotNull String namespaceKey) {
        Properties properties = System.getProperties();
        synchronized (properties) {
            Object existing = properties.get(INJECTED_KEY);
            String current = existing instanceof String ? (String) existing : "";
            for (String item : current.split(",")) {
                if (item.equals(namespaceKey)) {
                    return false;
                }
            }
            properties.put(INJECTED_KEY, current.isEmpty() ? namespaceKey : current + "," + namespaceKey);
            return true;
        }
    }

    /**
     * 判断某命名空间是否已被注入。
     */
    public static boolean isInjected(@NotNull String namespaceKey) {
        Object existing = System.getProperties().get(INJECTED_KEY);
        String current = existing instanceof String ? (String) existing : "";
        for (String item : current.split(",")) {
            if (item.equals(namespaceKey)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 从给定加载器向上寻找最近的非插件祖先，作为共享加载器的父加载器。
     * <p>
     * 必须跳过 {@link IsolatedClassLoader} 与各种插件类加载器：共享加载器是进程级单例，
     * 若其父是某个插件的加载器，其他插件解析共享类时会沿父链错误地加载到第一个插件的
     * 类（版本可能不兼容），且该插件卸载后共享空间被拖下水。
     *
     * @param start 起点（通常是插件自己的类加载器）
     * @param forceSystem true 时直接使用系统加载器
     */
    @NotNull
    public static ClassLoader findSharedParent(@NotNull ClassLoader start, boolean forceSystem) {
        if (forceSystem) {
            return ClassLoader.getSystemClassLoader();
        }
        ClassLoader current = start;
        while (current != null && (isPluginLoader(current) || current instanceof IsolatedClassLoader)) {
            current = current.getParent();
        }
        return current != null ? current : ClassLoader.getSystemClassLoader();
    }

    /**
     * 判断是否为服务端的插件类加载器（Bukkit/Paper/Bungee/Velocity 等实现均以 PluginClassLoader 命名）。
     */
    public static boolean isPluginLoader(@NotNull ClassLoader loader) {
        return loader.getClass().getName().contains("PluginClassLoader");
    }
}
