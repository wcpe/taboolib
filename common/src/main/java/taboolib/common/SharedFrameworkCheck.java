package taboolib.common;

import java.io.File;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

import static taboolib.common.PrimitiveIO.t;

/**
 * 共享框架兼容校验。
 * <p>
 * 共享部署拓扑（胖提供者 + 瘦消费者）下，瘦消费者插件自身 jar 不含 {@code taboolib.*} 字节，
 * 其框架类经服务端跨插件类查找解析到先加载的提供者插件所定义的同名类。
 * 这带来一个硬性约束：消费者 jar 内 {@code META-INF/taboolib/version.properties} 声明的
 * taboolib / kotlin / kotlin-coroutines 版本必须与运行中的框架完全一致——
 * Kotlin 重定位命名空间按版本号区分（{@code kotlin{版本}.*}），模块类引用、框架内部引用
 * 都以构建期版本为准，任何不一致都会在运行期以 {@link NoClassDefFoundError} 形式爆发。
 * <p>
 * 检测方式（无配置、无加载顺序依赖）：比较框架主类与插件 main 类的定义加载器。
 * 两者相同 ⇒ 插件自我托管（内嵌字节永远优先于跨插件查找），无需校验；
 * 两者不同 ⇒ 框架来自他人，必须校验。
 * <p>
 * 注意：本类必须与 {@link PrimitiveSettings} 一样经由插件类加载器（而非隔离加载器）可见，
 * 因此它被登记在 IsolatedClassLoader 的排除清单中。
 */
public final class SharedFrameworkCheck {

    private SharedFrameworkCheck() {
    }

    /**
     * 版本兼容级别。
     */
    public enum CompatMode {
        STRICT, WARN, OFF;

        static CompatMode parse(String value) {
            if ("warn".equals(value)) {
                return WARN;
            }
            if ("off".equals(value)) {
                return OFF;
            }
            return STRICT;
        }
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
     *     <li>版本兼容校验（{@link #check}，strict 失配直接抛异常拒载）；</li>
     *     <li>模块补全：按消费者自己 jar 的 env.properties 声明补齐缺失模块。</li>
     * </ol>
     * 模块补全必须经由「权威副本」的 PrimitiveLoader 执行——它由首个插件引导期的
     * IsolatedClassLoader 定义，持有协商后的重定向规则等一次性静态状态；
     * 从插件类加载器空间直接引用会触发第二次类定义（静态状态分裂），因此走反射。
     */
    public static void runSharedFrameworkSupport(Class<?> frameworkClass, Class<?> pluginClass, File pluginFile) {
        if (!isForeignFramework(frameworkClass, pluginClass)) {
            return;
        }
        check(frameworkClass, pluginClass, pluginFile);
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
     * 对瘦消费者执行版本兼容校验。
     * <p>
     * 校验输入是消费者自己 jar 里的 version.properties——直接经 JarFile 直读插件 jar
     * 条目，不依赖平台资源解析的隔离语义（Bungee/Velocity 上类加载器资源解析跨插件聚合，
     * 经类加载器读取会拿到提供者的那份，校验形同虚设）。
     *
     * @param frameworkClass 平台入口框架类
     * @param pluginClass    当前插件 main 类
     * @param pluginFile     当前插件 jar 文件
     */
    public static void check(Class<?> frameworkClass, Class<?> pluginClass, File pluginFile) {
        if (!isForeignFramework(frameworkClass, pluginClass)) {
            return;
        }
        CompatMode mode = CompatMode.parse(PrimitiveSettings.SHARED_COMPAT);
        if (mode == CompatMode.OFF) {
            return;
        }
        Properties own = readOwnVersionProperties(pluginFile);
        String pluginName = pluginFile != null ? pluginFile.getName() : pluginClass.getName();
        if (own == null) {
            report(mode, pluginName, t(
                    "未在插件 jar 内找到 META-INF/taboolib/version.properties，无法校验与共享框架的版本兼容性。",
                    "META-INF/taboolib/version.properties not found in the plugin jar, version compatibility with the shared framework cannot be verified."
            ));
            return;
        }
        List<String> mismatches = new ArrayList<>();
        // 键名字面量必须用 "!x".substring(1) 形式书写：jar-relocator 会改写以 kotlin/taboolib
        // 开头的字符串字面量（非共享重定位插件内嵌本类时），直接写字面量会导致键查找失配。
        compareTaboolib(mismatches, own.getProperty(PrimitiveSettings.ID), PrimitiveSettings.TABOOLIB_VERSION);
        String kotlinKey = "!kotlin".substring(1);
        compare(mismatches, kotlinKey, own.getProperty(kotlinKey), PrimitiveSettings.KOTLIN_VERSION);
        String coroutinesKey = "!kotlin-coroutines".substring(1);
        compare(mismatches, coroutinesKey, own.getProperty(coroutinesKey), PrimitiveSettings.KOTLIN_COROUTINES_VERSION);
        if (!mismatches.isEmpty()) {
            StringBuilder detail = new StringBuilder();
            for (String line : mismatches) {
                detail.append("\n  - ").append(line);
            }
            String message = t(
                    "插件 \"" + pluginName + "\" 与运行中的共享 TabooLib 框架版本不兼容：" + detail + "\n" +
                            "TabooLib 主版允许向前兼容（运行版本不低于插件声明且主版相同即放行），" +
                            "但 Kotlin 重定位命名空间（kotlin{版本}.*）必须与运行框架完全一致，否则运行期会失配。\n" +
                            "修复方式：用与提供者相同的 Kotlin/协程版本重新构建本插件；或升级/降级提供者插件；" +
                            "或在 env.properties 中设置 shared-compat=warn（或 JVM 参数 -Dtaboolib.shared-compat=warn）强行放行（风险自担）。",
                    "Plugin \"" + pluginName + "\" is incompatible with the running shared TabooLib framework:" + detail + "\n" +
                            "The TabooLib major version is forward-compatible (the running version must be at least the declared version, same major), " +
                            "but the relocated Kotlin namespace (kotlin{version}.*) must match the running framework exactly, otherwise it will mismatch at runtime.\n" +
                            "Fix: rebuild this plugin with the same Kotlin/coroutines versions as the provider; or upgrade/downgrade the provider plugin; " +
                            "or set shared-compat=warn in env.properties (or JVM argument -Dtaboolib.shared-compat=warn) to force proceeding at your own risk."
            );
            report(mode, pluginName, message);
        }
    }

    /**
     * TabooLib 版本比对：**向前兼容**，不做字符串严格相等。
     * <p>
     * 规则（「不要那么严格、要向前兼容」的需求）：
     * <ol>
     *     <li>两边都能解析为版本号时：<b>主版（major）相同且运行版本不低于插件声明版本</b>即视为兼容——
     *         提供者比插件新（如插件按 6.3 构建、提供者 6.4）放行；提供者比插件旧则仍然拒绝；</li>
     *     <li>任一无法解析（例如 {@code 6.4.0-SNAPSHOT} 这类非数字段)）时退回字符串相等比较；</li>
     *     <li>插件未声明该键（构建产物不完整）仍然算失配。</li>
     * </ol>
     * <p>
     * 为什么只放宽这一个键：{@code taboolib} 是框架主版，向前兼容的语义成立；而 Kotlin 与协程的
     * 重定位命名空间（{@code kotlin2321.*}）是按版本号逐段拼出来的，Kotlin 版本差一点就会类找不到，
     * 因此那两项仍然保持 {@link #compare} 的严格相等。
     */
    private static void compareTaboolib(List<String> mismatches, String own, String actual) {
        if (own == null) {
            mismatches.add(PrimitiveSettings.ID + t("：插件未声明（构建产物不完整），运行版本 ", ": not declared by the plugin (incomplete build artifact), running version ") + actual);
            return;
        }
        if (isTaboolibVersionCompatible(own, actual)) {
            if (!own.equals(actual)) {
                // 向前兼容放行：提供者更新且主版相同。只打调试日志，不阻载。
                PrimitiveIO.debug(
                        "共享框架版本向前兼容放行：插件声明 taboolib={0}，运行版本 {1}（同主版且运行版本不低于声明版本）。",
                        own, actual
                );
            }
            return;
        }
        mismatches.add(PrimitiveSettings.ID + t("：插件声明 ", ": plugin declares ") + own + t("，运行版本 ", ", running version ") + actual);
    }

    /**
     * 判断「插件声明的 TabooLib 版本」能否在「运行版本」下运行（向前兼容规则）。
     * <p>
     * 规则：
     * <ol>
     *     <li>字符串完全相等 → 兼容；</li>
     *     <li>两边都能解析为版本号且<b>主版（major）相同、运行版本不低于声明版本</b> → 兼容
     *         （例如插件按 6.3 构建、提供者 6.4：放行；提供者比插件旧：不兼容）；</li>
     *     <li>任一无法解析 → 不兼容（退回调用处的严格字符串比较）。</li>
     * </ol>
     * <p>
     * 包内可见（非 private）：供同包单元测试直接验证这条规则。
     */
    static boolean isTaboolibVersionCompatible(String declared, String running) {
        if (declared == null || running == null) {
            return false;
        }
        if (declared.equals(running)) {
            return true;
        }
        try {
            taboolib.common.shares.LeafLibraryVersion a = taboolib.common.shares.LeafLibraryVersion.parse(declared);
            taboolib.common.shares.LeafLibraryVersion b = taboolib.common.shares.LeafLibraryVersion.parse(running);
            // 主版必须相同：6.x 不能跑到 7.x 上（跨主版语义不兼容）
            if (a.getMajor() != b.getMajor()) {
                return false;
            }
            // 运行版本不低于声明版本：提供者更新或相等都放行
            return b.compareTo(a) >= 0;
        } catch (Throwable ex) {
            return false;
        }
    }

    private static void compare(List<String> mismatches, String key, String own, String actual) {
        if (own == null) {
            // 键缺失无法比对：视为失配（构建产物不完整本身就是问题）
            mismatches.add(key + t("：插件未声明（构建产物不完整），运行版本 ", ": not declared by the plugin (incomplete build artifact), running version ") + actual);
            return;
        }
        if (!own.equals(actual)) {
            mismatches.add(key + t("：插件声明 ", ": plugin declares ") + own + t("，运行版本 ", ", running version ") + actual);
        }
    }

    private static void report(CompatMode mode, String pluginName, String message) {
        if (mode == CompatMode.STRICT) {
            PrimitiveIO.error(message);
            throw new IllegalStateException(t(
                    "共享框架版本校验失败，插件 \"" + pluginName + "\" 已拒绝加载。",
                    "Shared framework version check failed, plugin \"" + pluginName + "\" refuses to load."
            ));
        }
        PrimitiveIO.println(t("[共享框架警告] ", "[Shared Framework Warning] ") + message);
    }

    /**
     * 读取插件自己 jar 内的 version.properties。
     * <p>
     * 必须直接从插件 jar 文件读取（而非经插件类加载器资源解析）：
     * Paper 的资源解析严格按插件隔离，但 BungeeCord/Velocity 的插件类加载器
     * 是跨插件聚合的——共享框架成立的同一前提会让 getResource 返回
     * 提供者（或任意先加载插件）jar 里的同名资源，校验与模块补全被静默旁路。
     * 直读 jar 条目是在所有平台上都无条件正确的唯一方式。
     */
    public static Properties readOwnVersionProperties(File pluginFile) {
        return readJarEntry(pluginFile, "META-INF/taboolib/version.properties");
    }

    /**
     * 读取插件自己 jar 内的 env.properties；不存在时返回空 Properties。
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
