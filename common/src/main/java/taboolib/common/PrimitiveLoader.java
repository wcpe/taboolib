package taboolib.common;

import me.lucko.jarrelocator.JarRelocator;
import me.lucko.jarrelocator.Relocation;
import taboolib.common.classloader.IsolatedClassLoader;
import taboolib.common.classloader.SharedLibrarySpace;
import taboolib.common.platform.Platform;
import taboolib.common.shares.ReflexVersionNegotiator;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

import static taboolib.common.PrimitiveIO.t;
import static taboolib.common.PrimitiveSettings.*;

/**
 * 原始加载器，必须在 IsolatedClassLoader 中加载
 *
 * @author 坏黑
 * @since 2024/1/24 20:29
 */
@SuppressWarnings({"DataFlowIssue"})
public class PrimitiveLoader {

    public static final String TABOOLIB_GROUP = "!top.wcpe.taboolib".substring(1);

    public static final String TABOOLIB_PACKAGE_NAME = "taboolib";

    public static final String TABOOPROJECT_GROUP = "!org.tabooproject".substring(1);

    public static final String ASM_GROUP = "!org.objectweb.asm".substring(1);

    public static final String JR_GROUP = "!me.lucko.jarrelocator".substring(1);

    static String projectPackageName;

    static {
        try {
            projectPackageName = "taboolib".substring(0, "taboolib".length() - 9);
        } catch (Throwable ex) {
            projectPackageName = "taboolib";
        }
    }

    /**
     * 基础依赖（隔离加载）
     */
    static List<String[]> deps() {
        List<String[]> deps = new ArrayList<>();
        deps.add(new String[]{"!me.lucko".substring(1), "jar-relocator", "1.7"});
        deps.add(new String[]{"!org.ow2.asm".substring(1), "asm", "9.8"});
        deps.add(new String[]{"!org.ow2.asm".substring(1), "asm-util", "9.8"});
        deps.add(new String[]{"!org.ow2.asm".substring(1), "asm-commons", "9.8"});
        // 都是必要的 incision 强制依赖
        deps.add(new String[]{"!org.ow2.asm".substring(1), "asm-tree", "9.8"});
        deps.add(new String[]{"!org.ow2.asm".substring(1), "asm-analysis", "9.8"});
        return deps;
    }

    /**
     * 框架根包：这些包下的类保持每插件隔离（生命周期、事件、唤醒等静态状态按插件设计）。
     * <p>
     * 新增框架模块时必须在此登记，否则该模块不会被打上插件前缀，会与其它插件冲突。
     */
    public static final String[] FRAMEWORK_ROOTS = {"common", "expansion", "module", "platform", "type"};

    /**
     * 默认的重定向规则（保持旧行为：叶子库与框架类都带插件前缀）
     */
    static List<String[]> rule() {
        return rule(null, null);
    }

    /**
     * 重定向规则。
     *
     * @param leafNamespace   叶子库统一命名空间（如 {@code taboolib}）；null 表示保持旧行为
     *                        （叶子库也使用插件前缀命名空间）
     * @param reflexNamespace reflex/analyser 的版本键命名空间（如
     *                        {@code taboolib.library.reflex.v1_2_5_wcpe_1}）；null 表示不单独指定
     */
    static List<String[]> rule(String leafNamespace, String reflexNamespace) {
        ArrayList<String[]> rule = new ArrayList<>();
        // reflex 专用规则必须先于通用 tabooproject 规则（jar-relocator 取首个匹配项）
        if (reflexNamespace != null) {
            rule.add(new String[]{TABOOPROJECT_GROUP + ".reflex", reflexNamespace});
        }
        // 叶子库规则：共享时为统一命名空间（不带插件前缀），否则沿用插件前缀
        rule.add(new String[]{TABOOPROJECT_GROUP, leafNamespace != null ? leafNamespace + ".library" : TABOOLIB_PACKAGE_NAME + ".library"});
        rule.add(new String[]{JR_GROUP + ".", JR_GROUP + "15."});
        rule.add(new String[]{ASM_GROUP + ".", ASM_GROUP + "9."});
        // 共享模式下，框架 jar 对 reflex 的引用必须指向版本键命名空间（与 reflex jar 自身的落点一致）。
        // 注意：发布的模块构件在构建期已经把 org.tabooproject.reflex 重写成 taboolib.library.reflex，
        // 因此这条规则与「是否跳过 TabooLib 重定向」无关——即便 skip-taboolib-relocate=true
        // （共享框架模式的前提），已重定位的引用也必须继续改指版本键命名空间，
        // 否则模块按裸命名空间查找 reflex 必然 NoClassDefFoundError。
        if (reflexNamespace != null) {
            rule.add(new String[]{PrimitiveSettings.ID + ".library.reflex", reflexNamespace});
        }
        // 不跳过 TabooLib 重定向
        if (!SKIP_TABOOLIB_RELOCATE) {
            if (leafNamespace != null) {
                // 共享模式：框架根包逐个加插件前缀，taboolib.library.* 不再被前缀
                for (String root : FRAMEWORK_ROOTS) {
                    rule.add(new String[]{PrimitiveSettings.ID + "." + root, TABOOLIB_PACKAGE_NAME + "." + root});
                }
                // 兜底：裸 "taboolib" 字面量（如 ProjectInfo.groupId 依赖的字符串常量）以及未被根包覆盖的
                // taboolib.* 引用也要重写，否则 groupId 仍为 "taboolib"、项目类识别全失败（@Awake 扫描为空）。
                // 必须排在 reflex 专用规则之后（jar-relocator 取首个匹配项）。
                rule.add(new String[]{PrimitiveSettings.ID, TABOOLIB_PACKAGE_NAME});
            } else {
                rule.add(new String[]{PrimitiveSettings.ID, TABOOLIB_PACKAGE_NAME});
            }
        }
        return rule;
    }

    /**
     * 初始化各模块
     * 该方法必须在 IsolatedClassLoader 中运行，才能确保从 ClassAppender 初始化的 TabooLib 类为隔离状态
     * <p>
     * ClassLoader loader = TabooLib.class.getClassLoader();
     * if (loader instanceof IsolatedClassLoader) { ... }
     */
    public static void init() throws Throwable {
        // 开发版本
        PrimitiveIO.debug("当前以调试模式运行。", PrimitiveIO.getRunningFileName());
        long time = TabooLib.execution(() -> {
            // 基础依赖是否隔离加载
            ClassLoader loader = PrimitiveLoader.class.getClassLoader();
            boolean isIsolated = loader instanceof IsolatedClassLoader;
            // 通用提供者在旧版 Velocity 上先隔离引导库，避免混用宿主自带的旧 ASM。
            boolean legacyAsm = !isIsolated && RUNTIME_PROPERTIES.containsKey("bundled-modules.VELOCITY")
                    && Platform.CURRENT == Platform.VELOCITY && LegacyAsmBootstrap.required(loader);
            List<String[]> dependencies = deps();
            for (String[] i : dependencies) {
                boolean loaded = load(REPO_CENTRAL, i[0], i[1], i[2], isIsolated || legacyAsm, true, Collections.emptyList());
                if (legacyAsm && !loaded) {
                    throw new IllegalStateException("缺少旧版 Velocity 引导依赖：" + i[1]);
                }
            }
            if (legacyAsm) {
                LegacyAsmBootstrap.install(dependencies);
            }
            // 重新加载基础依赖用于正式使用。旧版 Velocity 已在引导时装入重定位后的 ASM。
            for (String[] i : dependencies) {
                if (!legacyAsm || !i[0].equals("org.ow2.asm")) {
                    load(REPO_CENTRAL, i[0], i[1], i[2], IS_ISOLATED_MODE, true, rule());
                }
            }
            // 隔离 + 共享空间：共享加载器与隔离加载器是兄弟，reflex 在共享加载器里访问不到
            // 隔离加载器中的基础依赖（org.objectweb.asm9.* 等）。把基础依赖的重定位产物也注入共享加载器。
            if (IS_ISOLATED_MODE && IS_SHARED_SPACE) {
                shareBaseDeps();
            }
            // 通用提供者已把 Reflex 和分析器打进原包名框架。再协商一份带版本号的
            // 副本会让补全模块看不到内嵌 NMS 模块登记的映射器。
            if (SKIP_TABOOLIB_RELOCATE && isBundledModule("common-reflex")) {
                activeRelocate = rule();
                registerReflexNamespace(TABOOLIB_PACKAGE_NAME + ".library.reflex");
                return;
            }
            // 反射模块（reflex/analyser）进入共享空间
            SharedReflexContext ctx = negotiateReflexNamespace();
            if (ctx != null) {
                loadSharedReflexPair(ctx);
                // 把协商出的命名空间登记到系统属性，供 PluginLifecycle 关闭阶段动态查找
                // （不能写 PluginLifecycle 的静态字段：common 模块的类可能存在两份副本——
                // IsolatedClassLoader 与插件加载器各一份，静态字段互不可见）
                registerReflexNamespace(ctx.fullNamespace);
                // reflex 命名空间已最终确定（含合并/回退结果），据此计算模块加载规则
                activeRelocate = rule(SHARED_LEAF_PACKAGE, ctx.fullNamespace);
            } else {
                // 共享关闭或协商失败：沿用旧行为
                activeRelocate = null;
                load(REPO_REFLEX_LIST, TABOOPROJECT_GROUP + ".reflex", "reflex", ReflexVersion.VERSION, IS_ISOLATED_MODE, true, rule());
                load(REPO_REFLEX_LIST, TABOOPROJECT_GROUP + ".reflex", "analyser", ReflexVersion.VERSION, IS_ISOLATED_MODE, true, rule());
            }
        });
        PrimitiveIO.debug("基础依赖加载完成，用时 {0} 毫秒。", time);
        // 加载完整模块
        loadAll();
    }

    /**
     * 隔离 + 共享空间模式下，把基础依赖（ASM、jar-relocator 等）的重定位产物注入共享加载器。
     * <p>
     * 反射库运行在共享加载器中，其引用的 org.objectweb.asm9.* 必须在该加载器中可解析，
     * 否则 ProjectScanner / reflex 解析类时会 ClassNotFoundException。
     */
    private static void shareBaseDeps() {
        try {
            ClassLoader parent = SharedLibrarySpace.findSharedParent(
                    PrimitiveLoader.class.getClassLoader(), "system".equalsIgnoreCase(SHARED_SPACE_PARENT));
            java.net.URLClassLoader shared = SharedLibrarySpace.join(parent);
            List<String[]> rules = rule();
            for (String[] i : deps()) {
                File envFile = locateLibraryJar(i[0], i[1], i[2]);
                if (envFile == null) {
                    continue;
                }
                String baseName = envFile.getName().substring(0, envFile.getName().lastIndexOf('.'));
                String hash = relocateCacheHash(envFile, rules);
                File relocated = relocationFile(baseName + "-", hash);
                if (relocated.isFile()) {
                    ClassAppender.addPath(relocated.toPath(), shared);
                }
            }
        } catch (Throwable ex) {
            PrimitiveIO.debug("共享基础依赖注入失败：{0}", ex.getClass().getSimpleName());
        }
    }

    /**
     * 把协商出的 reflex 命名空间登记到系统属性（键带插件前缀，避免不同插件互相覆盖）。
     */
    static void registerReflexNamespace(String fullNamespace) {
        System.getProperties().put(SharedLibrarySpace.REGISTRY_PREFIX + "reflex-ns." + TABOOLIB_PACKAGE_NAME, fullNamespace);
    }

    /**
     * 共享叶子库的协商结果。
     */
    static class SharedReflexContext {
        String namespaceKey;         // 版本键（如 v1_2_5_wcpe_1）
        String fullNamespace;        // 完整命名空间（如 taboolib.library.reflex.v1_2_5_wcpe_1）
        String targetVersion;        // 目标版本（组内最高版本）
        boolean merged;              // 是否发生了跨版本合并
    }

    /**
     * init() 期间最终采用的重定向规则，供 loadAll() 使用。
     * 必须在 reflex 命名空间确定（含合并/回退结果）之后再计算。
     */
    static List<String[]> activeRelocate;

    /**
     * 由版本键构造 reflex 完整命名空间。
     */
    static String reflexNamespaceOf(String namespaceKey) {
        return SHARED_LEAF_PACKAGE + ".library.reflex." + namespaceKey;
    }

    /**
     * 协商 reflex 的共享命名空间。
     *
     * @return 共享上下文；shared-space 关闭或不共享时为 null
     */
    static SharedReflexContext negotiateReflexNamespace() {
        if (!IS_SHARED_SPACE) {
            return null;
        }
        ReflexVersionNegotiator.Mode mode = ReflexVersionNegotiator.Mode.parse(SHARED_SPACE_VERSION_NEGOTIATION);
        if (mode == ReflexVersionNegotiator.Mode.OFF) {
            return null;
        }
        SharedReflexContext ctx = new SharedReflexContext();
        try {
            // 先确保本插件请求版本的 jar 已下载（否则无法计算指纹，且首启无法收敛）
            File requestedJar = locateLibraryJar(TABOOPROJECT_GROUP + ".reflex", "reflex", ReflexVersion.VERSION);
            if (requestedJar == null) {
                requestedJar = downloadJar(REPO_REFLEX_LIST, TABOOPROJECT_GROUP + ".reflex", "reflex", ReflexVersion.VERSION);
            }
            if (requestedJar == null) {
                // 仍拿不到 jar（离线首启）：保守地按自身版本命名空间，不做合并
                applyNamespace(ctx, ReflexVersionNegotiator.sanitizeVersionKey(ReflexVersion.VERSION), ReflexVersion.VERSION, false);
                return ctx;
            }
            // 收集本地已下载的同族候选（libraries/org/tabooproject/reflex/reflex/*/*.jar）
            List<ReflexVersionNegotiator.Candidate> candidates = collectReflexCandidates();
            if (candidates.isEmpty()) {
                candidates.add(new ReflexVersionNegotiator.Candidate(ReflexVersion.VERSION, requestedJar));
            }
            ReflexVersionNegotiator.Result result = ReflexVersionNegotiator.negotiate(
                    ReflexVersion.VERSION, requestedJar, candidates, mode, "org/tabooproject/reflex");
            if (result == null) {
                return null;
            }
            applyNamespace(ctx, result.getNamespaceKey(), result.getTargetVersion(), result.isMerged());
            if (ctx.merged) {
                PrimitiveIO.println(t(
                        "叶子库共享空间：反射库 {0} 并入共享版本 {1}（ABI 兼容组）",
                        "Leaf library shared space: reflex {0} merged into shared version {1} (ABI-compatible group)"
                ), ReflexVersion.VERSION, ctx.targetVersion);
            }
            return ctx;
        } catch (Throwable ex) {
            PrimitiveIO.debug("反射库版本协商失败，回退每插件隔离：{0}", ex.getClass().getSimpleName());
            return null;
        }
    }

    private static void applyNamespace(SharedReflexContext ctx, String namespaceKey, String targetVersion, boolean merged) {
        ctx.namespaceKey = namespaceKey;
        ctx.fullNamespace = reflexNamespaceOf(namespaceKey);
        ctx.targetVersion = targetVersion;
        ctx.merged = merged;
    }

    /** 自举下载、共享补全和本地缓存使用相同的 Maven 相对路径。 */
    static String libraryPath(String group, String name, String version, String resolvedFileName) {
        String fileName = resolvedFileName != null ? resolvedFileName : name + "-" + version + ".jar";
        return group.replace('.', '/') + "/" + name + "/" + version + "/" + fileName;
    }

    /**
     * 在本地库目录中定位指定构件的 jar。
     */
    static File locateLibraryJar(String group, String name, String version) {
        String path = libraryPath(group, name, version, null);
        if (!RuntimeCache.isShared()) {
            if (DependencySource.offline()) return LocalArtifactCache.findIn(new File(FILE_LIBS), path);
            File jar = new File(getLibraryFile(), path);
            return jar.isFile() ? jar : null;
        }
        String[] repos = group.equals(TABOOLIB_GROUP) ? REPO_TABOOLIB_LIST
                : group.equals(TABOOPROJECT_GROUP + ".reflex") ? REPO_REFLEX_LIST : new String[]{REPO_CENTRAL};
        return cachedJar(repos, path);
    }

    private static File cachedJar(String[] repos, String path) {
        File external = LocalArtifactCache.find(path);
        if (external != null) {
            return external;
        }
        for (String repo : repos) {
            File jar = RuntimeCache.resolve(RuntimeCache.repository(repo), path);
            if (DependencySource.offline()) {
                if (new File(jar.getPath() + ".sha1").isFile() && LocalArtifactCache.findIn(RuntimeCache.repository(repo), path) != null) return jar;
            } else if (PrimitiveIO.validation(jar, new File(jar.getPath() + ".sha1"))) {
                return jar;
            }
        }
        return null;
    }

    /**
     * 收集本地已下载的同族 reflex 候选版本（扫描 libraries/org/tabooproject/reflex/reflex）。
     */
    static List<ReflexVersionNegotiator.Candidate> collectReflexCandidates() {
        List<ReflexVersionNegotiator.Candidate> out = new ArrayList<>();
        // 其他服务端预热过的版本不能改变当前服的版本协商。只从实例目录收集额外候选。
        File base = new File(RuntimeCache.isShared() ? new File("libraries") : getLibraryFile(), "org/tabooproject/reflex/reflex");
        File[] versions = base.listFiles();
        if (versions == null) {
            return out;
        }
        for (File dir : versions) {
            if (!dir.isDirectory()) continue;
            String version = dir.getName();
            File jar = locateLibraryJar(TABOOPROJECT_GROUP + ".reflex", "reflex", version);
            if (jar != null && jar.length() > 0) {
                out.add(new ReflexVersionNegotiator.Candidate(version, jar));
            }
        }
        return out;
    }

    /**
     * 加载共享叶子库（reflex + analyser，同一命名空间成对处理）。
     *
     * 共享语义：
     * - 若该命名空间已由其它插件注入（登记命中）且当前插件可以经类查找解析到它
     *   （服务端跨插件查找 / 共享加载器兜底），则跳过重复注入——这是跨插件共享成立的唯一方式：
     *   第二个插件的加载器本地没有该 jar，查找时会落到先注入者的共享类上；
     * - 登记命中但解析失败（服务器不支持跨插件查找）时回退为每插件注入（不共享但正确）；
     * - 目标版本 jar 拉不到时回退自身版本命名空间（不做跨版本合并，但同版本插件仍可共享）。
     *
     * 失败语义与旧行为一致：彻底无法加载时抛异常中断插件初始化。
     * （经 Runnable 执行无法声明受检异常，统一包装为 RuntimeException）
     */
    static void loadSharedReflexPair(SharedReflexContext ctx) {
        String registryKey = "reflex:" + ctx.namespaceKey;
        List<String[]> relocate = rule(SHARED_LEAF_PACKAGE, ctx.fullNamespace);
        boolean isolated = IS_ISOLATED_MODE;
        ClassLoader resolveLoader = ClassAppender.getClassLoader();
        // 1. 登记命中：尝试跳过重复注入（命中跨插件共享）
        if (SharedLibrarySpace.isInjected(registryKey)) {
            if (canResolve(ctx.fullNamespace + ".Reflex", resolveLoader)) {
                PrimitiveIO.debug("叶子库 reflex 已存在于共享空间（{0}），跳过重复注入。", ctx.fullNamespace);
                return;
            }
            // 登记存在但当前插件解析不到：服务器不支持跨插件查找，回退每插件注入
            PrimitiveIO.debug("共享空间已登记 {0} 但当前插件无法解析，回退为本插件注入。", ctx.fullNamespace);
        }
        // 2. 注入目标版本（可能为合并后的高版本）
        // 离线时先核对协商版本的整对构件，避免只注入其中一个就被缺包异常打断回退。
        boolean available = !DependencySource.offline() || ctx.targetVersion.equals(ReflexVersion.VERSION)
                || (locateLibraryJar(TABOOPROJECT_GROUP + ".reflex", "reflex", ctx.targetVersion) != null
                && locateLibraryJar(TABOOPROJECT_GROUP + ".reflex", "analyser", ctx.targetVersion) != null);
        boolean okReflex = available && injectLeaf(relocate, "reflex", ctx.targetVersion, isolated);
        boolean okAnalyser = okReflex && injectLeaf(relocate, "analyser", ctx.targetVersion, isolated);
        if (okReflex && okAnalyser) {
            SharedLibrarySpace.markInjected(registryKey);
            return;
        }
        // 3. 目标版本失败：回退自身版本（命名空间随之改变）
        if (!ctx.targetVersion.equals(ReflexVersion.VERSION)) {
            PrimitiveIO.println(t(
                    "无法加载共享版本 {0} 的反射库，回退到插件自身版本 {1}（不参与跨版本合并）",
                    "Failed to load shared reflex version {0}, falling back to own version {1} (no cross-version merge)"
            ), ctx.targetVersion, ReflexVersion.VERSION);
            applyNamespace(ctx, ReflexVersionNegotiator.sanitizeVersionKey(ReflexVersion.VERSION), ReflexVersion.VERSION, false);
            List<String[]> fallbackRelocate = rule(SHARED_LEAF_PACKAGE, ctx.fullNamespace);
            boolean fb1 = injectLeaf(fallbackRelocate, "reflex", ReflexVersion.VERSION, isolated);
            boolean fb2 = fb1 && injectLeaf(fallbackRelocate, "analyser", ReflexVersion.VERSION, isolated);
            if (fb1 && fb2) {
                SharedLibrarySpace.markInjected("reflex:" + ctx.namespaceKey);
                return;
            }
        }
        throw new IllegalStateException(t(
                "无法加载反射库 " + ctx.targetVersion + "，插件初始化中断。",
                "Failed to load reflex " + ctx.targetVersion + ", plugin initialization aborted."
        ));
    }

    /**
     * 注入单个共享叶子库构件。
     *
     * @return 是否成功
     */
    static boolean injectLeaf(List<String[]> relocate, String name, String version, boolean isolated) {
        String group = TABOOPROJECT_GROUP + ".reflex";
        if (!isolated) {
            // 非隔离模式：注入插件自己的类加载器，跨插件共享由服务端插件加载器组完成
            return load(REPO_REFLEX_LIST, group, name, version, false, true, relocate);
        }
        // 离线缺包的提示需要传到调用方，不能在隔离加载失败时被吞掉。
        File offlineJar = DependencySource.offline() ? downloadJar(REPO_REFLEX_LIST, group, name, version) : null;
        // 隔离模式：注入进程级共享加载器，IsolatedClassLoader 经共享查找兜底解析
        try {
            File jarFile = offlineJar != null ? offlineJar : downloadJar(REPO_REFLEX_LIST, group, name, version);
            if (jarFile == null) {
                return false;
            }
            ClassLoader parent = SharedLibrarySpace.findSharedParent(
                    PrimitiveLoader.class.getClassLoader(), "system".equalsIgnoreCase(SHARED_SPACE_PARENT));
            java.net.URLClassLoader shared = SharedLibrarySpace.join(parent);
            File relocated = relocateJar(jarFile, relocate);
            if (relocated == null) {
                return false;
            }
            ClassAppender.addPath(relocated.toPath(), shared);
            CacheStatistics.used(jarFile);
            return true;
        } catch (Throwable ex) {
            PrimitiveIO.debug("共享空间注入失败（{0}）：{1}", name, ex.getClass().getSimpleName());
            return false;
        }
    }

    /**
     * 判断类能否经指定加载器解析（不触发初始化）。
     */
    static boolean canResolve(String className, ClassLoader loader) {
        try {
            Class.forName(className, false, loader);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 只下载 jar（不加载）。返回下载后的本地文件，失败返回 null。
     */
    static File downloadJar(String[] repos, String group, String name, String version) {
        return resolveJar(repos, group, name, version, false);
    }

    private static File resolveJar(String[] repos, String group, String name, String version, boolean force) {
        String path = libraryPath(group, name, version, null);
        if (DependencySource.offline()) {
            File local = RuntimeCache.isShared() ? cachedJar(repos, path) : LocalArtifactCache.findIn(new File(FILE_LIBS), path);
            if (local == null) throw DependencySource.missing(group + ":" + name + ":" + version);
            return local;
        }
        boolean snapshot = version.endsWith("-SNAPSHOT");
        if (RuntimeCache.isShared() && !snapshot) {
            // 本地发布的开发包也直接读取，重定位缓存键包含实时的源内容指纹。
            File cached = force ? LocalArtifactCache.find(path) : cachedJar(repos, path);
            if (cached != null) return cached;
        }
        for (String repo : repos) {
            // 每个仓库的快照时间戳可能不同，不能把首个仓库的文件名用于后续仓库。
            String resolved = snapshot ? resolveSnapshotFileName(repo, group, name, version) : null;
            File directory = RuntimeCache.isShared() ? RuntimeCache.repository(repo) : getLibraryFile();
            File jar = RuntimeCache.resolve(directory, libraryPath(group, name, version, resolved));
            File checksum = new File(jar.getPath() + ".sha1");
            try {
                boolean ready = RuntimeCache.withLock(jar, () -> {
                    if (!force && PrimitiveIO.validation(jar, checksum)) return true;
                    PrimitiveIO.println(t("正在下载依赖 {0}:{1}:{2}", "Downloading library {0}:{1}:{2}"), group, name, version);
                    Files.createDirectories(jar.getParentFile().toPath());
                    try (RelocationOutput data = new RelocationOutput(jar); RelocationOutput hash = new RelocationOutput(checksum)) {
                        if (!tryDownload(repo, group, name, version, resolved, data.file(), hash.file())) return false;
                        data.commit();
                        hash.commit();
                        CacheStatistics.remote(repo, libraryPath(group, name, version, resolved));
                        return true;
                    }
                });
                if (ready) return jar;
            } catch (IOException ex) {
                throw new IllegalStateException(PrimitiveIO.sanitizedFailure("无法写入框架依赖缓存 " + jar.getName(), ex));
            }
        }
        return null;
    }

    static File relocationFile(String prefix, String hash) {
        return new File(getCacheFile(), prefix + (RuntimeCache.isShared() ? hash : hash.substring(0, 8)) + ".jar");
    }

    /**
     * 把 jar 重定位到缓存目录（共享空间注入用；规则指纹参与缓存键，规则变化自动重建）。
     */
    static File relocateJar(File file, List<String[]> relocate) {
        if (relocate.isEmpty()) {
            return file;
        }
        try {
            // 与 loadFile 保持一致：叶子库中引用 kotlin.* / kotlinx.coroutines.* 的类也要随 Kotlin 重定位改包，
            // 否则 Kotlin 重定位（kotlin.* → kotlin{ver}.*）后引用方仍指向旧包名会 ClassNotFoundException。
            List<String[]> rules = new ArrayList<>(relocate);
            if (!SKIP_KOTLIN_RELOCATE) {
                String kt = "!kotlin".substring(1);
                String ktc = "!kotlinx.coroutines".substring(1);
                rules.add(new String[]{kt + ".", PrimitiveSettings.getRelocatedKotlinVersion() + "."});
                rules.add(new String[]{ktc + ".", PrimitiveSettings.getRelocatedKotlinCoroutinesVersion() + "."});
            }
            List<Relocation> rel = new ArrayList<>();
            for (String[] r : rules) {
                rel.add(new Relocation(r[0], r[1]));
            }
            String baseName = file.getName().substring(0, file.getName().lastIndexOf('.'));
            return RuntimeCache.relocate(baseName + "-shared-", () -> relocateCacheHash(file, rules), false,
                    out -> new JarRelocator(file, out, rel).run());
        } catch (Throwable ex) {
            PrimitiveIO.debug("共享重定向失败（{0}）：{1}", file.getName(), ex.getClass().getSimpleName());
            return null;
        }
    }

    /**
     * 从仓库下载模块并加载
     *
     * @param repo       仓库地址
     * @param group      组
     * @param name       构件名
     * @param version    版本
     * @param isIsolated 是否进入沙盒
     * @param isExternal 是否属于外部库（不会扫描类）
     */
    static boolean load(String repo, String group, String name, String version, boolean isIsolated, boolean isExternal, List<String[]> relocate) {
        return load(new String[]{repo}, group, name, version, isIsolated, isExternal, relocate);
    }

    /**
     * 从多个仓库下载模块并加载，按顺序尝试，前一个仓库下载失败则回退到下一个。
     *
     * @param repos      候选仓库地址（按优先级排列）
     * @param group      组
     * @param name       构件名
     * @param version    版本
     * @param isIsolated 是否进入沙盒
     * @param isExternal 是否属于外部库（不会扫描类）
     */
    static boolean load(String[] repos, String group, String name, String version, boolean isIsolated, boolean isExternal, List<String[]> relocate) {
        if (name.isEmpty()) return false;
        boolean force = IS_FORCE_DOWNLOAD_IN_DEV_MODE && IS_DEV_MODE && group.equals(TABOOLIB_GROUP);
        File envFile = resolveJar(repos, group, name, version, force);
        if (envFile == null) {
            PrimitiveIO.println(t("无法下载 {0}-{1}.jar", "Failed to download {0}-{1}.jar"), name, version);
            return false;
        }
        try {
            loadFile(envFile, isIsolated, isExternal, relocate, false);
        } catch (Throwable ex) {
            throw new RuntimeException("无法加载 " + envFile.getName(),
                    ex instanceof IOException ? PrimitiveIO.sanitizedFailure("无法读取依赖", ex) : ex);
        }
        return true;
    }

    /**
     * 尝试从单个仓库下载 jar 与 sha1 文件。
     * 下载失败时会清理残留文件，避免下一个仓库或后续校验读到半成品。
     *
     * @return 是否下载成功
     */
    static boolean tryDownload(String repo, String group, String name, String version, String resolvedFileName, File envFile, File shaFile) {
        // 获取远程下载地址
        String url = repo + "/" + libraryPath(group, name, version, resolvedFileName);
        try {
            // 下载 jar
            PrimitiveIO.downloadFile(new URL(url), envFile);
            // 尝试下载 sha1 文件；本地 file:// 仓库可能没有 sha1，则用 jar 自行生成
            try {
                PrimitiveIO.downloadFile(new URL(url + ".sha1"), shaFile);
            } catch (IOException ignored) {
                if (IS_DEV_MODE) {
                    PrimitiveIO.debug("无法下载 {0}-{1}.jar.sha1，将用 jar 自行生成。", name, version);
                    if (envFile.exists()) {
                        generateSha1File(envFile, shaFile);
                    }
                } else {
                    throw new IOException("无法下载构件校验文件");
                }
            }
            // 立即校验：部分仓库（如 repo.tabooproject.org）对缺失构件返回 HTML 200 而非 404，
            // 不抛异常的「成功下载」实际是污染页——必须在校验失败时按下载失败处理，否则会跳过后续可用仓库。
            if (!PrimitiveIO.validation(envFile, shaFile)) {
                throw new IOException("下载内容校验失败");
            }
            return true;
        } catch (IOException e) {
            // 该仓库不可用时不再抛出，交由调用方回退到下一个仓库
            PrimitiveIO.debug("下载 {0}:{1}:{2} 失败（{3}），尝试下一个仓库。", group, name, version, e.getClass().getSimpleName());
            // 清理可能已写入的半成品，避免污染校验与后续加载
            if (envFile.exists() && !envFile.delete()) {
                PrimitiveIO.debug("无法删除残留文件 {0}", envFile.getName());
            }
            if (shaFile.exists() && !shaFile.delete()) {
                PrimitiveIO.debug("无法删除残留文件 {0}", shaFile.getName());
            }
            return false;
        }
    }

    /**
     * 自打包模式：读取插件 jar 内 `META-INF/taboolib/bundled.properties`（打包时生成，每行 `mainClass=mainMethod`），
     * 按顺序调用各内嵌模块的初始化入口（语义与 loadFile 读取 extra.properties 时一致）。
     *
     * @return true 表示当前为自打包模式（模块已内嵌），调用方应跳过后面的模块下载/加载流程
     */
    static boolean loadBundledModules() {
        InputStream stream = PrimitiveLoader.class.getClassLoader().getResourceAsStream("META-INF/taboolib/bundled.properties");
        if (stream == null) {
            return false;
        }
        List<String[]> entries = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                int index = line.indexOf('=');
                if (index <= 0) {
                    continue;
                }
                entries.add(new String[]{line.substring(0, index).trim(), line.substring(index + 1).trim()});
            }
        } catch (IOException ex) {
            throw new RuntimeException(t("无法读取内嵌模块清单", "Failed to read bundled module manifest"), ex);
        }
        ClassLoader loader = PrimitiveLoader.class.getClassLoader();
        for (String[] entry : entries) {
            try {
                Class<?> mainClass = Class.forName(TABOOLIB_PACKAGE_NAME + "." + entry[0], true, loader);
                Method declaredMethod = mainClass.getDeclaredMethod(entry[1]);
                declaredMethod.setAccessible(true);
                declaredMethod.invoke(null);
                PrimitiveIO.debug(" = 调用内嵌模块 {0}.{1}()", mainClass.getName(), entry[1]);
            } catch (Throwable ex) {
                throw new RuntimeException(t("无法初始化内嵌模块 " + entry[0], "Failed to initialize bundled module " + entry[0]), ex);
            }
        }
        return true;
    }

    /** 消费者共用提供者的加载器。同一进程重载提供者时，旧加载器的登记不能继承。 */
    private static final Set<String> supplementedModules = new HashSet<>();
    // 探针命中仅表示消费者已经能找到该类，不代表由提供者加载。
    private static final Set<String> loadedSupplements = new java.util.concurrent.CopyOnWriteArraySet<>();

    /**
     * 共享框架下的模块补全（由平台入口构造函数经反射调用）。
     * <p>
     * 背景：共享框架模式（skip-taboolib-relocate）下 PrimitiveSettings 全局只读首个加载者
     * （提供者）jar 的配置，瘦消费者自己 jar 里 env.properties 声明的模块清单一向被静默忽略——
     * 消费者声明了提供者没有的模块时，这些模块永远不会加载，类引用在运行期才以
     * NoClassDefFoundError 爆发。本方法在每个插件构造期按【消费者自己 jar】的声明补齐模块：
     * 已在进程内可用的跳过（注册表登记或可解析性探针命中），缺失的下载并加载一次。
     * <p>
     * 去重的两层防护：
     * <ul>
     *     <li>提供者加载器内登记成功补全的模块，同一加载器只使用一个框架版本；</li>
     *     <li>可解析性探针：模块 jar 内取一个代表类（优先 extra.properties 的 main 类，
     *     否则 jar 内第一个 taboolib/ 顶层类），经消费者自己的插件类加载器试解析——
     *     命中则说明该模块已存在（提供者内嵌/其他消费者已补/非隔离模式类共享），直接跳过。
     *     探针覆盖了 bundled 提供者（模块类内嵌于提供者 jar）这一注册表覆盖不到的场景。</li>
     * </ul>
     * <p>
     * 模块版本统一取运行中框架的版本：strict 校验已保证消费者声明版本与运行版本一致；
     * warn/off 下即便不一致，同名类进程内也只可能存在一份，装第二个版本纯增类型分裂风险。
     *
     * @param pluginJar    消费者插件 jar（用于错误信息）
     * @param pluginLoader 消费者插件类加载器（资源读取与探针解析都必须走它）
     */
    public static void ensurePluginModules(File pluginJar, ClassLoader pluginLoader) {
        // 隔离模式与共享框架不是受支持的组合（共享框架下 PrimitiveLoader 由首个插件的
        // 隔离加载器定义，模块注入与探针解析语义均不成立），跳过并留调试日志。
        if (IS_ISOLATED_MODE) {
            PrimitiveIO.debug("隔离模式下不支持共享框架模块补全（{0}），跳过。", pluginJar != null ? pluginJar.getName() : "unknown");
            return;
        }
        if (TABOOLIB_VERSION.equals("skip")) {
            return;
        }
        Properties env = SharedFrameworkCheck.readOwnEnvProperties(pluginJar);
        String moduleList = env.getProperty("module", "");
        if (moduleList.trim().isEmpty()) {
            return;
        }
        String pluginName = pluginJar != null ? pluginJar.getName() : "unknown";
        for (String raw : moduleList.split(",")) {
            String module = raw.trim();
            if (module.isEmpty()) {
                continue;
            }
            // 核心模块已由 PrimitiveLoader.init 加载且不属于自选清单语义，跳过
            if (module.equals("common-env") || module.equals("common-util") || module.equals("common-legacy-api") || module.equals("common-platform-api")) {
                continue;
            }
            // 自打包提供者已内嵌并初始化该模块：直接跳过，避免为探测它下载模块 jar。
            if (isBundledModule(module)) {
                PrimitiveIO.debug("模块 {0} 已内嵌于提供者，插件 \"{1}\" 跳过补全。", module, pluginName);
                continue;
            }
            try {
                ensureSingleModule(module, pluginName, pluginLoader);
            } catch (Throwable ex) {
                throw new RuntimeException(t(
                        "共享框架模块补全失败：插件 \"" + pluginName + "\" 声明的模块 " + module + " 无法加载。",
                        "Shared framework module completion failed: module " + module + " declared by plugin \"" + pluginName + "\" cannot be loaded."
                ), ex);
            }
        }
    }

    // 补充包的登记随提供者类加载器释放，不能跨重载继承。
    private static volatile Set<String> platformModules = Collections.emptySet();

    /** 平台补充包已经随提供者完成重定位，加载并执行其初始化入口后才登记模块。 */
    static void loadBundledPlatform(File jar, String modules) throws Throwable {
        loadFile(jar, false, false, Collections.emptyList(), false);
        Set<String> loaded = new HashSet<>();
        for (String module : modules.split(",")) {
            loaded.add(module.trim());
        }
        platformModules = loaded;
    }

    /** 查询只复制已登记的模块，不等待可能正在下载依赖的补全操作。 */
    static Set<String> supplementedSnapshot() {
        return new HashSet<>(loadedSupplements);
    }

    static Set<String> bundledSnapshot() {
        Set<String> modules = new HashSet<>(platformModules);
        Collections.addAll(modules, PrimitiveSettings.BUNDLED_MODULES);
        return modules;
    }

    static boolean isBundledModule(String module) {
        for (String bundled : PrimitiveSettings.BUNDLED_MODULES) {
            if (module.equals(bundled.trim())) {
                return true;
            }
        }
        return platformModules.contains(module);
    }

    /**
     * 确保单个模块在进程内可用；返回是否本次新加载。
     */
    static void ensureSingleModule(String module, String pluginName, ClassLoader pluginLoader) throws Throwable {
        synchronized (supplementedModules) {
            if (supplementedModules.contains(module)) {
                PrimitiveIO.debug("模块 {0} 已在当前提供者加载，插件 {1} 跳过补全。", module, pluginName);
                return;
            }
            ensureSingleModuleLocked(module, pluginName, pluginLoader);
            supplementedModules.add(module);
        }
    }

    private static void ensureSingleModuleLocked(String module, String pluginName, ClassLoader pluginLoader) throws Throwable {
        // 定位或下载模块 jar（本地缓存命中时无网络开销）
        File jarFile = locateLibraryJar(TABOOLIB_GROUP, module, TABOOLIB_VERSION);
        if (jarFile == null) {
            jarFile = downloadJar(REPO_TABOOLIB_LIST, TABOOLIB_GROUP, module, TABOOLIB_VERSION);
        }
        if (jarFile == null) {
            throw new IllegalStateException(t(
                    "无法获取模块 " + module + "-" + TABOOLIB_VERSION + " 的构件（本地缓存与远程仓库均不可用）",
                    "Cannot obtain artifact " + module + "-" + TABOOLIB_VERSION + " (neither local cache nor remote repository available)"
            ));
        }
        // 可解析性探针：模块已在进程内可用（提供者内嵌/他人已加载）则跳过
        List<String> probeClasses = collectProbeClasses(jarFile);
        for (String probe : probeClasses) {
            try {
                Class.forName(probe, false, pluginLoader);
                PrimitiveIO.debug("模块 {0} 已可解析（{1}），插件 \"{2}\" 跳过补全加载。", module, probe, pluginName);
                return;
            } catch (Throwable ignored) {
            }
        }
        // 加载：模块 init 注册的生命周期任务属于模块机制而非当前消费者业务，
        // 必须落在首个上下文才能经模板机制传播给所有插件。模块加载发生在消费者
        // 构造函数的调用栈内，即便解除线程绑定也会被调用栈归属推断重新归因，
        // 因此这里直接抑制推断（回落到首个上下文），加载完成后恢复。
        List<String[]> rule = activeRelocate != null ? activeRelocate : rule();
        boolean suppressed = TabooLibContext.suppressInference(true);
        try {
            loadFile(jarFile, false, false, rule, false);
            loadedSupplements.add(module);
        } finally {
            TabooLibContext.suppressInference(suppressed);
        }
        PrimitiveIO.println(t(
                "共享框架模块补全：已为插件 \"" + pluginName + "\" 加载模块 " + module + "（当前提供者内首次声明）",
                "Shared framework module completion: loaded module " + module + " for plugin \"" + pluginName + "\" (first declarer in process)"
        ));
    }

    /**
     * 收集模块 jar 的可解析性探针类名（运行期包名）。
     * 优先 extra.properties 的 main 类（模块的初始化入口，最具代表性）；
     * 纯类库模块没有入口类时，退而取 jar 内第一个 taboolib/ 顶层类。
     */
    static List<String> collectProbeClasses(File jarFile) {
        List<String> probes = new ArrayList<>();
        try (JarFile jar = new JarFile(jarFile)) {
            JarEntry extra = jar.getJarEntry("META-INF/taboolib/extra.properties");
            if (extra != null) {
                Properties extraProps = new Properties();
                try (InputStream in = jar.getInputStream(extra)) {
                    extraProps.load(in);
                }
                String main = extraProps.getProperty("main");
                if (main != null) {
                    for (String cls : main.split(",")) {
                        String trimmed = cls.trim();
                        if (!trimmed.isEmpty()) {
                            probes.add(TABOOLIB_PACKAGE_NAME + "." + trimmed);
                        }
                    }
                }
            }
            if (probes.isEmpty()) {
                java.util.Enumeration<JarEntry> entries = jar.entries();
                String prefix = "taboolib/";
                while (entries.hasMoreElements()) {
                    JarEntry entry = entries.nextElement();
                    String name = entry.getName();
                    // 跳过内部类与包级以下的深层类（取代表性强的顶层类即可）
                    if (name.startsWith(prefix) && name.endsWith(".class") && !name.contains("$")) {
                        String artifactClass = name.substring(0, name.length() - ".class".length()).replace('/', '.');
                        probes.add(TABOOLIB_PACKAGE_NAME + artifactClass.substring("taboolib".length()));
                        break;
                    }
                }
            }
        } catch (Throwable ex) {
            PrimitiveIO.debug("读取模块探针类失败（{0}）：{1}", jarFile.getName(), ex.getClass().getSimpleName());
        }
        return probes;
    }

    /**
     * 加载完整模块
     */
    static void loadAll() throws Throwable {
        // 若未指定 TabooLib 版本，则跳过加载
        if (TABOOLIB_VERSION.equals("skip")) {
            PrimitiveIO.println(t("TabooLib 版本没有定义，将跳过加载。", "TabooLib version is not specified, skip loading."));
            return;
        }
        long time = TabooLib.execution(() -> {
            // 自打包模式：TabooLib 模块已内嵌在插件 jar 中（打包时随插件一并重定位），
            // 不再从仓库下载模块 jar，直接调用内嵌的初始化入口。
            if (loadBundledModules()) {
                // 仍需确认 Kotlin 环境已就绪（RuntimeEnv.init 在 bundled 初始化中执行）
                if (!TabooLib.isKotlinEnvironment()) {
                    String kotlinClass = "kotlin.Lazy";
                    throw new IllegalStateException(t(
                            "无法启动 Kotlin 环境。(未能找到 " + kotlinClass + ")",
                            "Failed to setup Kotlin environment. (" + kotlinClass + " not found)"
                    ));
                }
                return;
            }
            // reflex 命名空间确定后计算的共享规则；共享关闭时回退旧规则
            List<String[]> rule = activeRelocate != null ? activeRelocate : rule();
            // 加载 env 启动 Kotlin 环境
            load(REPO_TABOOLIB_LIST, TABOOLIB_GROUP, "common-env", TABOOLIB_VERSION, IS_ISOLATED_MODE, true, rule);
            // 如果 Kotlin 环境启动失败
            if (!TabooLib.isKotlinEnvironment()) {
                String kotlinClass = "kotlin.Lazy";
                throw new IllegalStateException(t(
                        "无法启动 Kotlin 环境。(未能找到 " + kotlinClass + ")",
                        "Failed to setup Kotlin environment. (" + kotlinClass + " not found)"
                ));
            }
            // 加载 util 注册 ClassAppender Callback 回调函数
            load(REPO_TABOOLIB_LIST, TABOOLIB_GROUP, "common-util", TABOOLIB_VERSION, IS_ISOLATED_MODE, true, rule);
            // 加载剩余模块 >> 此时 isExternal 参数才有实际作用
            load(REPO_TABOOLIB_LIST, TABOOLIB_GROUP, "common-legacy-api", TABOOLIB_VERSION, IS_ISOLATED_MODE, false, rule);
            load(REPO_TABOOLIB_LIST, TABOOLIB_GROUP, "common-platform-api", TABOOLIB_VERSION, IS_ISOLATED_MODE, false, rule);
            // 加载自选模块
            for (String i : INSTALL_MODULES) {
                load(REPO_TABOOLIB_LIST, TABOOLIB_GROUP, i, TABOOLIB_VERSION, IS_ISOLATED_MODE, false, rule);
            }
        });
        PrimitiveIO.debug("所有依赖加载完成，用时 {0} 毫秒。", time);
    }

    /**
     * 加载文件
     *
     * @param file          文件
     * @param isIsolated    是否进入沙盒
     * @param isExternal    是否属于外部库（不会扫描类）
     * @param relocate      重定向规则
     * @param forceRelocate 是否强制重定向
     */
    static void loadFile(File file, boolean isIsolated, boolean isExternal, List<String[]> relocate, boolean forceRelocate) throws Throwable {
        File jar = file;
        // 确保在 jar-relocator 加载后运行 >> java.lang.NoClassDefFoundError
        if (!relocate.isEmpty()) {
            List<Relocation> rel = new ArrayList<>();
            for (String[] r : relocate) {
                rel.add(new Relocation(r[0], r[1]));
            }
            // 启用 Kotlin 重定向
            if (!SKIP_KOTLIN_RELOCATE) {
                String kt = "!kotlin".substring(1);
                String ktc = "!kotlinx.coroutines".substring(1);
                rel.add(new Relocation(kt + ".", PrimitiveSettings.getRelocatedKotlinVersion() + "."));
                rel.add(new Relocation(ktc + ".", PrimitiveSettings.getRelocatedKotlinCoroutinesVersion() + "."));
            }
            // 计算缓存文件
            String name = file.getName().substring(0, file.getName().lastIndexOf('.'));
            try {
                boolean force = forceRelocate || (!RuntimeCache.isShared() && IS_FORCE_DOWNLOAD_IN_DEV_MODE && IS_DEV_MODE);
                jar = RuntimeCache.relocate(name + "-", () -> relocateCacheHash(file, relocate), force,
                        out -> new JarRelocator(file, out, rel).run());
            } catch (IOException e) {
                throw new RuntimeException(PrimitiveIO.sanitizedFailure("无法重定位 " + file.getName(), e));
            }
        }
        ClassLoader loader = ClassAppender.addPath(jar.toPath(), isIsolated, isExternal);
        CacheStatistics.used(file);
        // 读取 "META-INF/taboolib/extra.properties"
        try (JarFile jarFile = new JarFile(jar)) {
            JarEntry extra = jarFile.getJarEntry("META-INF/taboolib/extra.properties");
            if (extra != null) {
                PrimitiveIO.debug("从 {0} 中加载 extra.properties 配置", jar.getName());
                Properties extraProps = new Properties();
                extraProps.load(jarFile.getInputStream(extra));
                // 获取主类
                String main = extraProps.getProperty("main");
                String mainMethod = extraProps.getProperty("main-method");
                if (main != null && mainMethod != null) {
                    for (String cls : main.split(",")) {
                        Class<?> mainClass = Class.forName(TABOOLIB_PACKAGE_NAME + "." + cls, true, loader);
                        // 反射调用初始化函数
                        Method declaredMethod = mainClass.getDeclaredMethod(mainMethod);
                        declaredMethod.setAccessible(true);
                        declaredMethod.invoke(null);
                        PrimitiveIO.debug(" = 调用 {0}.{1}()", mainClass.getName(), mainMethod);
                    }
                }
            }
        }
    }

    /**
     * 获取缓存路径
     */
    public static File getCacheFile() {
        File file = RuntimeCache.isShared()
                ? new File(CACHE_ROOT, "relocated/v1/" + projectPackageName)
                : new File("cache/taboolib/" + projectPackageName);
        if (!file.exists()) {
            file.mkdirs();
        }
        return file;
    }

    /**
     * 获取文件保存路径
     */
    public static File getLibraryFile() {
        File file = new File(FILE_LIBS);
        if (!file.exists()) {
            file.mkdirs();
        }
        return file;
    }

    /**
     * 解析 SNAPSHOT 版本的实际文件名
     * 从快照仓库的 maven-metadata.xml 中获取带时间戳的实际文件名
     * 例如：common-env-6.2.4-20240301.123456-1.jar
     * 若解析失败则返回 null，回退到标准文件名格式
     */
    static String resolveSnapshotFileName(String repo, String group, String name, String version) {
        try {
            String metadataUrl = String.format("%s/%s/%s/%s/maven-metadata.xml",
                    repo, group.replace(".", "/"), name, version);
            javax.xml.parsers.DocumentBuilderFactory factory = javax.xml.parsers.DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            org.w3c.dom.Document doc;
            try (InputStream ins = new URL(metadataUrl).openStream()) {
                doc = factory.newDocumentBuilder().parse(ins);
            }
            org.w3c.dom.NodeList timestampNodes = doc.getElementsByTagName("timestamp");
            org.w3c.dom.NodeList buildNumberNodes = doc.getElementsByTagName("buildNumber");
            if (timestampNodes.getLength() > 0 && buildNumberNodes.getLength() > 0) {
                String timestamp = timestampNodes.item(0).getTextContent();
                String buildNumber = buildNumberNodes.item(0).getTextContent();
                // 将版本中的 -SNAPSHOT 替换为 -时间戳-构建号
                String baseVersion = version.substring(0, version.length() - "-SNAPSHOT".length());
                return String.format("%s-%s-%s-%s.jar", name, baseVersion, timestamp, buildNumber);
            }
        } catch (Throwable ignored) {
            PrimitiveIO.debug("无法解析快照版本的实际文件名，回退到标准格式：{0}", name + "-" + version + ".jar");
        }
        return null;
    }

    /**
     * 根据 jar 文件内容计算 sha1 并写入 sha1 文件
     * 用于本地 file:// 仓库不提供 sha1 文件的场景
     */
    static void generateSha1File(File jarFile, File shaFile) {
        try {
            String hash = PrimitiveIO.getHash(jarFile);
            shaFile.getParentFile().mkdirs();
            try (java.io.FileOutputStream fos = new java.io.FileOutputStream(shaFile)) {
                fos.write(hash.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
        } catch (IOException | IllegalStateException e) {
            // getHash 快速失败化后抛 IllegalStateException（非受检），与 IO 失败同等降级处理
            PrimitiveIO.debug("无法生成 {0}，将用 jar 自行生成。", shaFile.getName());
        }
    }

    /**
     * 计算重定位缓存的指纹。
     *
     * <p>指纹必须覆盖<b>所有会改变产物内容的输入</b>：源文件内容、重定向规则、以及
     * Kotlin 相关的重定位开关与目标包名。历史上这里只用了源文件名、规则列表和 Kotlin
     * 版本号，而真正参与重定位的规则还额外包含两条 Kotlin 规则（见 {@link #loadFile}），
     * 两者不完全重合，因此当"规则变了但版本号没变"时会产生同名不同内容的缓存。</p>
     *
     * <p>指纹还必须覆盖<b>源文件内容本身</b>：本地缓存（libraries/）被同名覆盖更新
     * （本地开发迭代、手动替换）时，源文件已经不同但缓存指纹不变，陈旧产物会被无限期
     * 复用——曾实测导致注入扫描新逻辑反复"修了不生效"。sha1 一个几 MB 的 jar 只需数毫秒，
     * 相对每模块一次的磁盘重定位可以忽略，不值得为它引入 mtime 之类的不可靠捷径。</p>
     *
     * @param file     源文件
     * @param relocate 重定向规则
     * @return 十六进制指纹
     */
    static String relocateCacheHash(File file, List<String[]> relocate) {
        StringBuilder sb = new StringBuilder();
        // 源文件内容指纹：源变化（同名覆盖更新）必须产生新缓存。
        // 指纹不降级：getHash 失败时直接穿透（缓存键语义不允许静默降级——
        // 曾经用 length+mtime 兜底，两条路径产出不同指纹导致缓存反复重建，
        // 且 mtime 本身就是不可靠捷径；读不了的文件后续的加载/校验同样会失败，
        // 不如当场暴露）。
        sb.append(file.getName()).append('#');
        try {
            sb.append(PrimitiveIO.getHash(file));
        } catch (IllegalStateException ex) {
            throw new IllegalStateException(t(
                    "无法计算源文件内容指纹（重定位缓存键需要）: " + file.getName(),
                    "Cannot compute source file fingerprint (required for relocation cache key): " + file.getName()
            ), ex);
        }
        sb.append('|');
        // 规则顺序会影响产物，按原顺序拼接
        for (String[] r : relocate) {
            sb.append(r[0]).append('>').append(r[1]).append(';');
        }
        sb.append('|');
        // Kotlin 重定位的实际参数
        sb.append(SKIP_KOTLIN_RELOCATE).append(';');
        sb.append(KOTLIN_VERSION).append(';');
        sb.append(KOTLIN_COROUTINES_VERSION).append(';');
        if (!SKIP_KOTLIN_RELOCATE) {
            sb.append(PrimitiveSettings.getRelocatedKotlinVersion()).append(';');
            sb.append(PrimitiveSettings.getRelocatedKotlinCoroutinesVersion()).append(';');
        }
        return PrimitiveIO.getHash(sb.toString());
    }

    /**
     * 判断重定位缓存是否可复用。
     *
     * <p>除"文件存在且非空"外，还校验伴随标记文件里写下的规则指纹与产物内容指纹，
     * 避免复用到由不同规则生成、或内容已被破坏的旧产物。缺标记的旧缓存一律视为不可用，
     * 会被重建一次（这正是历史缺陷的兜底：旧版本生成的缓存没有标记，升级后自动重建）。</p>
     *
     * @param jar      缓存文件
     * @param ruleHash 当前预期的规则指纹
     * @return 是否可复用
     */
    static boolean isCacheUsable(File jar, String ruleHash) {
        if (!jar.isFile() || jar.length() == 0) {
            return false;
        }
        File marker = cacheMarkerFile(jar);
        if (!marker.isFile()) {
            return false;
        }
        try {
            String expected = PrimitiveIO.readFile(marker).trim();
            return !expected.isEmpty() && expected.equals(cacheMarkerContent(jar, ruleHash));
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 写入缓存标记，记录重定向规则指纹。
     */
    static void writeCacheMarker(File jar, String ruleHash) {
        try {
            File marker = cacheMarkerFile(jar);
            marker.getParentFile().mkdirs();
            try (RelocationOutput output = new RelocationOutput(marker)) {
                Files.write(output.file().toPath(), cacheMarkerContent(jar, ruleHash).getBytes(StandardCharsets.UTF_8));
                output.commit();
            }
        } catch (IOException e) {
            PrimitiveIO.debug("无法写入重定位缓存标记 {0}，下次启动将重建该缓存。", jar.getName());
        }
    }

    /**
     * 缓存标记文件路径。
     */
    static File cacheMarkerFile(File jar) {
        return new File(jar.getParentFile(), jar.getName() + ".marker");
    }

    /**
     * 标记内容：规则指纹 + 产物自身内容指纹。
     *
     * <p>产物内容指纹用于发现"文件被替换或被截断"这类与规则无关的损坏。</p>
     */
    private static String cacheMarkerContent(File jar, String ruleHash) {
        return jar.getName() + ':' + (ruleHash == null ? "" : ruleHash) + ':' + PrimitiveIO.getHash(jar);
    }
}
