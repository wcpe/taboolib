package taboolib.common;

import java.io.File;
import java.io.InputStream;
import java.util.Properties;

import static taboolib.common.PrimitiveIO.t;

/**
 * 共享框架支撑入口。
 * <p>
 * 共享部署拓扑（胖提供者 + 瘦消费者）下，瘦消费者插件自身 jar 不含 {@code taboolib.*} 字节，
 * 其框架类经服务端跨插件类查找解析到先加载的提供者插件所定义的同名类。
 * <p>
 * <b>不做版本校验</b>：TabooLib 默认向前兼容旧版本 API，运维也会直接换用最新版提供者，
 * 因此这里**不再比对**插件 jar 内 {@code version.properties} 的版本号，任何版本的消费者
 * 都直接放行（只有真正缺类时才会在运行期以 {@link NoClassDefFoundError} 暴露）。
 * 这里只保留共享框架的另一项职责：按消费者自己 jar 的 {@code env.properties} 声明补齐模块。
 * <p>
 * 检测方式（无配置、无加载顺序依赖）：比较框架主类与插件 main 类的定义加载器。
 * 两者相同 ⇒ 插件自我托管（内嵌字节永远优先于跨插件查找），无需做任何事；
 * 两者不同 ⇒ 框架来自他人，执行模块补全。
 * <p>
 * 注意：本类必须与 {@link PrimitiveSettings} 一样经由插件类加载器（而非隔离加载器）可见，
 * 因此它被登记在 IsolatedClassLoader 的排除清单中。
 */
public final class SharedFrameworkCheck {

    private SharedFrameworkCheck() {
    }

    /**
     * 判断当前插件是否运行在别人提供的共享框架上。
     *
     * @param frameworkClass 平台入口框架类（如 {@code taboolib.platform.BukkitPlugin}）
     * @param pluginClass    当前插件的 main 类（继承框架类的那个）
     */
    public static boolean isForeignFramework(Class<?> frameworkClass, Class<?> pluginClass) {
        ClassLoader frameworkLoader = frameworkClass.getClassLoader();
        ClassLoader pluginLoader = pluginClass.getClassLoader();
        return frameworkLoader != null && pluginLoader != null && frameworkLoader != pluginLoader;
    }

    /**
     * 共享框架支撑统一入口（平台入口构造函数调用）。
     * <p>
     * 仅当插件运行在别人提供的共享框架上时执行：
     * <ol>
     *     <li>模块补全：按消费者自己 jar 的 env.properties 声明补齐缺失模块。</li>
     * </ol>
     * <b>不做版本校验</b>（见类注释：向前兼容、直接放行）。
     * <p>
     * 模块补全必须经由「权威副本」的 PrimitiveLoader 执行——它由首个插件引导期的
     * IsolatedClassLoader 定义，持有协商后的重定向规则等一次性静态状态；
     * 从插件类加载器空间直接引用会触发第二次类定义（静态状态分裂），因此走反射。
     */
    public static void runSharedFrameworkSupport(Class<?> frameworkClass, Class<?> pluginClass, File pluginFile) {
        if (!isForeignFramework(frameworkClass, pluginClass)) {
            return;
        }
        ClassLoader isolated = taboolib.common.classloader.IsolatedClassLoader.INSTANCE;
        if (isolated == null) {
            // 理论上不可能：框架类来自他人即说明其 clinit 已执行、INSTANCE 已赋值。
            // 防御性处理：无法触达权威副本时跳过补全并留调试日志，不阻断插件加载。
            PrimitiveIO.debug("共享框架模块补全跳过：IsolatedClassLoader.INSTANCE 尚未初始化（{0}）。", pluginClass.getName());
            return;
        }
        try {
            Class<?> loaderClass = Class.forName("taboolib.common.PrimitiveLoader", false, isolated);
            loaderClass.getMethod("ensurePluginModules", File.class, ClassLoader.class).invoke(null, pluginFile, pluginClass.getClassLoader());
        } catch (Throwable ex) {
            Throwable cause = ex instanceof java.lang.reflect.InvocationTargetException && ex.getCause() != null ? ex.getCause() : ex;
            throw new RuntimeException(t(
                    "共享框架模块补全失败，插件 \"" + (pluginFile != null ? pluginFile.getName() : pluginClass.getName()) + "\" 无法加载。",
                    "Shared framework module completion failed, plugin \"" + (pluginFile != null ? pluginFile.getName() : pluginClass.getName()) + "\" cannot be loaded."
            ), cause);
        }
    }

    /**
     * 读取插件自己 jar 内的 env.properties；不存在时返回空 Properties。
     * <p>
     * 必须直接从插件 jar 文件读取（而非经插件类加载器资源解析）：
     * Paper 的资源解析严格按插件隔离，但 BungeeCord/Velocity 的插件类加载器
     * 是跨插件聚合的——共享框架成立的同一前提会让 getResource 返回
     * 提供者（或任意先加载插件）jar 里的同名资源，模块补全被静默旁路。
     * 直读 jar 条目是在所有平台上都无条件正确的唯一方式。
     */
    public static Properties readOwnEnvProperties(File pluginFile) {
        Properties props = readJarEntry(pluginFile, "META-INF/taboolib/env.properties");
        return props != null ? props : new Properties();
    }

    /**
     * 直读插件 jar 内的指定条目；不存在或读取失败返回 null。
     */
    private static Properties readJarEntry(File pluginFile, String entryName) {
        if (pluginFile == null || !pluginFile.isFile()) {
            return null;
        }
        try (java.util.jar.JarFile jar = new java.util.jar.JarFile(pluginFile)) {
            java.util.jar.JarEntry entry = jar.getJarEntry(entryName);
            if (entry == null) {
                return null;
            }
            Properties props = new Properties();
            try (InputStream in = jar.getInputStream(entry)) {
                props.load(in);
            }
            return props;
        } catch (Throwable ex) {
            PrimitiveIO.debug("读取插件 jar 条目 {0} 失败（{1}）：{2}", entryName, pluginFile.getName(), ex.toString());
            return null;
        }
    }
}

