package taboolib.common;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

import static java.lang.System.getProperty;

/**
 * TabooLib
 * taboolib.common.TabooLibSettings
 *
 * @author 坏黑
 * @since 2024/1/25 15:07
 */
public class PrimitiveSettings {

    public static final String ID = "!taboolib".substring(1);

    /**
     * 运行参数
     */
    public static final Properties RUNTIME_PROPERTIES = getProperties("env", true);

    /**
     * 版本信息
     */
    public static final Properties VERSION_PROPERTIES = getProperties("version", false);

    /**
     * Kotlin 版本
     */
    public static final String KOTLIN_VERSION = VERSION_PROPERTIES.getProperty("!kotlin".substring(1), getProperty("taboolib.kotlin.stdlib", "1.8.22"));

    /**
     * Kotlinx 版本
     */
    public static final String KOTLIN_COROUTINES_VERSION = VERSION_PROPERTIES.getProperty("!kotlin-coroutines".substring(1), getProperty("taboolib.kotlin.coroutines", "1.7.3"));

    /**
     * TabooLib 版本
     */
    public static final String TABOOLIB_VERSION = VERSION_PROPERTIES.getProperty(ID, getProperty("taboolib.version", "skip"));

    /**
     * 跳过 Kotlin 重定向
     */
    /**
     * 是否跳过 Kotlin 环境下载（Kotlin 运行时已内嵌进插件 Jar 时使用）。
     * 与 Kotlin 版本解耦：版本号始终如实书写以驱动运行时重定向命名空间，
     * 本开关仅控制是否联网下载。
     */
    // JVM 启动参数优先于打包值，运维可不重新打包临时切换下载行为
    public static final boolean SKIP_KOTLIN_DOWNLOAD = getProperty("taboolib.skip-kotlin-download", VERSION_PROPERTIES.getProperty("skip-kotlin-download", "false")).equals("true");

    public static final boolean SKIP_KOTLIN_RELOCATE = VERSION_PROPERTIES.getProperty("skip-kotlin-relocate", getProperty("taboolib.skip-relocate.kotlin", "false")).equals("true");

    // 只有共享运行库显式声明固定包名。旧引导、独立包和回退包继续按版本重定位。
    private static final boolean SHARED_KOTLIN = "shared".equals(VERSION_PROPERTIES.getProperty("kotlin-relocation"));

    /**
     * 跳过 TabooLib 重定向
     */
    public static final boolean SKIP_TABOOLIB_RELOCATE = VERSION_PROPERTIES.getProperty("skip-taboolib-relocate", getProperty("taboolib.skip-relocate.self", "false")).equals("true");

    /**
     * 开发模式
     * 开发模式会强制下载依赖
     */
    // -local 是 fork 本地开发版本的既定后缀（publishToMavenLocal -Pdev），与 -dev 同等对待：
    // 否则 mavenLocal 构件无 .sha1 时下载硬失败，本地开发闭环根本跑不通
    public static final boolean IS_DEV_MODE = TABOOLIB_VERSION.endsWith("-dev") || TABOOLIB_VERSION.endsWith("-local") || getProperty("taboolib.dev", "false").equals("true");

    /**
     * 调试模式
     * 开发模式下默认开启调试模式
     */
    public static final boolean IS_DEBUG_MODE = IS_DEV_MODE || RUNTIME_PROPERTIES.getProperty("debug", getProperty("taboolib.debug", "false")).equals("true");

    /**
     * 是否在开发模式强制下载依赖
     */
    public static final boolean IS_FORCE_DOWNLOAD_IN_DEV_MODE = RUNTIME_PROPERTIES.getProperty("force-download-in-dev", "true").equals("true");

    /**
     * 是否在被跳过的 Minecraft 版本上关闭插件
     * 该选项仅适用于 Bukkit
     */
    public static final boolean IS_DISABLE_ON_SKIPPED_VERSION = RUNTIME_PROPERTIES.getProperty("disable-on-skipped-version", "true").equals("true");

    /**
     * 是否在不支持的 Minecraft 版本上关闭插件
     * 该选项仅适用于 Bukkit
     */
    public static final boolean IS_DISABLE_ON_UNSUPPORTED_VERSION = RUNTIME_PROPERTIES.getProperty("disable-on-unsupported-version", "true").equals("true");

    /**
     * 在原始加载器初始化失败时是否强制关闭服务器
     */
    public static final boolean IS_DISABLE_WHEN_PRIMITIVE_LOADER_ERROR = RUNTIME_PROPERTIES.getProperty("disable-when-primitive-loader-error", "false").equals("true");

    /**
     * 中央仓库
     */
    public static final String REPO_CENTRAL = RUNTIME_PROPERTIES.getProperty("repo-central", getProperty("taboolib.repo.central", "https://maven.aliyun.com/repository/central"));

    /**
     * 解析出的仓库列表末尾追加的兜底仓库，保证上游官方版本始终可达。
     */
    private static final String FALLBACK_REPO = "https://repo.tabooproject.org/repository/releases";

    /**
     * fork 自有仓库：wcpe.x 私有版本的唯一来源，在候选列表中恒居首位。
     */
    private static final String WCPE_REPO = "https://repo.wcpe.top/repository/maven-public";

    /**
     * TabooLib 仓库
     * 支持配置多个仓库，以英文逗号或分号分隔，例如 "https://a,https://b"。
     * 注意：实际下载请使用 {@link #REPO_TABOOLIB_LIST}，它按顺序回退。
     */
    public static final String REPO_TABOOLIB = RUNTIME_PROPERTIES.getProperty("repo-taboolib", getProperty("taboolib.repo.self", "https://repo.wcpe.top/repository/maven-public/"));

    /**
     * Reflex 仓库（一般不会修改）
     * 支持配置多个仓库，写法同 {@link #REPO_TABOOLIB}。
     */
    public static final String REPO_REFLEX = RUNTIME_PROPERTIES.getProperty("repo-reflex", getProperty("taboolib.repo.reflex", "https://repo.wcpe.top/repository/maven-public/"));

    /**
     * TabooLib 仓库列表：按顺序尝试，前一个仓库下载失败则回退到下一个。
     * 默认 wcpe 优先、tabooproject 官方仓库兜底，避免 wcpe 未同步的上游版本无法下载。
     */
    public static final String[] REPO_TABOOLIB_LIST = buildRepoList(REPO_TABOOLIB);

    /**
     * Reflex 仓库列表：按顺序尝试，默认 wcpe 优先、tabooproject 兜底。
     */
    public static final String[] REPO_REFLEX_LIST = buildRepoList(REPO_REFLEX);

    /**
     * 将仓库配置解析为有序的候选仓库列表。
     * 配置值可用英文逗号或分号分隔多个仓库；解析结果会去重并忽略空项，
     * 最后追加官方兜底仓库（若尚未包含），确保「wcpe 优先、上游兜底」始终成立。
     */
    static String[] buildRepoList(String configured) {
        List<String> repos = new ArrayList<>();
        // wcpe 仓库恒居首：上游 gradle 插件构建插件包时会把 repo.tabooproject.org 烧录进 env.properties，
        // 若照单全收则 fork 私有版本（wcpe.x）在上游站永远拉不到——fork 分发正确性优先于烧录顺序。
        addRepo(repos, WCPE_REPO);
        if (configured != null) {
            for (String i : configured.split("[,;]")) {
                addRepo(repos, i);
            }
        }
        // 兜底：无论是否自定义配置，都保证官方仓库可被尝试（已存在则不重复追加）
        addRepo(repos, FALLBACK_REPO);
        return repos.toArray(new String[0]);
    }

    /**
     * 归一化仓库地址后加入列表：去掉首尾空白与结尾斜杠，忽略空项与重复项。
     * 去掉结尾斜杠是必要的，否则 "https://a/" 与 "https://a" 会被当作两个不同仓库重复下载。
     */
    private static void addRepo(List<String> repos, String repo) {
        if (repo == null) {
            return;
        }
        String value = repo.trim();
        while (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        if (!value.isEmpty() && !repos.contains(value)) {
            repos.add(value);
        }
    }

    /**
     * libs 位置
     */
    private static final String INSTANCE_LIBS = RUNTIME_PROPERTIES.getProperty("file-libs", "libraries");
    // 引导器可以由隔离加载器定义，跨加载器访问必须公开。
    public static final File CACHE_ROOT = RuntimeCache.selectRoot(INSTANCE_LIBS);
    public static final String FILE_LIBS = CACHE_ROOT == null ? INSTANCE_LIBS : new File(CACHE_ROOT, "repository").getPath();

    /**
     * assets 位置
     */
    public static final String FILE_ASSETS = RUNTIME_PROPERTIES.getProperty("file-assets", "assets");

    /**
     * 是否强制使用旧版依赖处理工具
     */
    public static boolean ENABLE_LEGACY_DEPENDENCY_RESOLVER = RUNTIME_PROPERTIES.getProperty("enable-legacy-dependency-resolver", "false").equals("true");

    /**
     * 是否启用完全隔离模式
     */
    public static boolean IS_ISOLATED_MODE = RUNTIME_PROPERTIES.getProperty("enable-isolated-classloader", "false").equals("true");

    /**
     * 是否启用叶子库跨插件共享空间。
     * <p>
     * 叶子库（reflex/analyser、ASM、jar-relocator 等）没有插件状态，可以跨插件共享一份；
     * 框架类（common/platform/module/expansion/type）仍保持每插件隔离。
     * 默认开启，可用服务端根目录 env.properties 或 -Dtaboolib.shared-space=false 全局关闭。
     */
    public static boolean IS_SHARED_SPACE = RUNTIME_PROPERTIES.getProperty("shared-space", getProperty(ID + ".shared-space", "true")).equals("true");

    /**
     * 共享空间的版本协商策略：merge-by-abi | same-version-only | off
     */
    public static final String SHARED_SPACE_VERSION_NEGOTIATION = RUNTIME_PROPERTIES.getProperty(
            "shared-space-version-negotiation",
            getProperty(ID + ".shared-space.negotiation", "merge-by-abi")
    );

    /**
     * 共享空间的父加载器策略：auto=最近的非插件祖先；system=强制系统加载器
     */
    public static final String SHARED_SPACE_PARENT = RUNTIME_PROPERTIES.getProperty(
            "shared-space-parent",
            getProperty(ID + ".shared-space.parent", "auto")
    );

    /**
     * 叶子库统一命名空间（不带插件前缀）。
     * <p>
     * 用 {@link #ID} 拼接而不是字面量：构建期 Gradle 插件会把字面量 "taboolib" 重写成
     * "&lt;插件包名&gt;.taboolib"，而 {@code "!taboolib".substring(1)} 形式的 ID 不会被重写，
     * 因此在本值在发行版中仍是统一的 {@code taboolib}。
     */
    public static final String SHARED_LEAF_PACKAGE = ID;

    /**
     * 使用模块
     */
    public static final String[] INSTALL_MODULES = RUNTIME_PROPERTIES.getProperty("module", getProperty("taboolib.module", "")).split(",");

    /**
     * 自打包提供者内嵌的模块清单（仅提供者 jar 的 env.properties 携带）。
     */
    public static final String[] BUNDLED_MODULES = RUNTIME_PROPERTIES.getProperty("bundled-modules", "").split(",");

    /**
     * 格式化版本号
     */
    public static String formatVersion(String str) {
        return str.replaceAll("[._-]", "");
    }

    /**
     * 获取重定位后的 Kotlin 包名。共享包名与实际下载版本相互独立。
     */
    public static String getRelocatedKotlinVersion() {
        if (SHARED_KOTLIN) {
            return ID + ".kotlin";
        }
        String kt = "!kotlin".substring(1);
        String kv = formatVersion(KOTLIN_VERSION);
        return kt + kv;
    }

    /**
     * 获取重定位后的协程包名。
     */
    public static String getRelocatedKotlinCoroutinesVersion() {
        if (SHARED_KOTLIN) {
            return ID + ".kotlinx.coroutines";
        }
        String kt = "!kotlin".substring(1);
        String kv = formatVersion(KOTLIN_VERSION);
        String kvc = formatVersion(KOTLIN_COROUTINES_VERSION);
        return kt + kv + "x.coroutines" + kvc;
    }

    /**
     * 获取配置文件
     */
    private static Properties getProperties(String name, boolean allowGlobal) {
        Properties prop = new Properties();
        // 从插件内部提取配置文件
        URL url = PrimitiveSettings.class.getClassLoader().getResource("META-INF/taboolib/" + name + ".properties");
        if (url != null) {
            try (InputStream input = url.openStream()) {
                prop.load(input);
            } catch (IOException ignored) {
            }
        }
        // 全局覆盖
        if (allowGlobal) {
            // 从服务端根目录中提取配置文件
            File globalFile = new File(name + ".properties");
            if (globalFile.exists()) {
                try (FileInputStream fis = new FileInputStream(globalFile)) {
                    prop.load(fis);
                } catch (IOException ignored) {
                }
            }
        }
        return prop;
    }
}
