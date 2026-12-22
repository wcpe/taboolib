package taboolib.common.inject;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.tabooproject.reflex.*;
import taboolib.common.*;
import taboolib.common.io.ProjectInfoKt;
import taboolib.common.io.ProjectScanState;
import taboolib.common.io.ProjectScannerKt;
import taboolib.common.platform.Ghost;
import taboolib.common.platform.Platform;
import taboolib.common.platform.PlatformSide;
import taboolib.common.platform.SkipTo;
import taboolib.common.platform.DelayTo;

import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

/**
 * TabooLib
 * taboolib.common.inject.VisitorHandler
 *
 * @author sky
 * @since 2021/8/14 12:18 上午
 */
@SuppressWarnings("CallToPrintStackTrace")
public class ClassVisitorHandler {

    /**
     * 每插件的访问者状态。
     * <p>
     * 共享框架模式（多个插件共用同一份 taboolib.* 类）下，各插件的类图、唤醒接口注册、
     * 延迟注入队列都是独立的，不能再共用一份静态状态。这里把它们收进按插件上下文
     * 存放（extensions["taboolib.visitor"]）的状态对象，所有 public static 入口先取
     * 当前上下文的状态再走原有逻辑，签名保持不变。
     */
    public static final class VisitorState {

        /** 按优先级分组的依赖注入接口 */
        final NavigableMap<Byte, VisitorGroup> propertyMap = Collections.synchronizedNavigableMap(new TreeMap<>());

        /** 延迟注入（@DelayTo）的类 */
        final Map<LifeCycle, Set<ReflexClass>> delayedClasses = Collections.synchronizedMap(new HashMap<>());

        /** 候选类读取失败数量 */
        final AtomicInteger failedCandidateCount = new AtomicInteger();

        /** 能够被 ClassVisitor 访问到的所有类（ACTIVE/DISABLE 后释放，需要时重建） */
        volatile Set<ReflexClass> classes = null;

        /**
         * classes 构建时的扫描代数（见 ProjectScannerKt.scanGeneration）。
         * 运行期类路径在首轮扫描之后新增内部库（共享框架的模块补全等）时代数递增，
         * 本缓存随之失效重建，迟到模块里的注入类才不会被永久漏掉。
         */
        volatile int classesGeneration = -1;
    }

    /**
     * 当前插件上下文的访问者状态。
     */
    @NotNull
    static VisitorState state() {
        TabooLibContext ctx = TabooLibContext.current();
        return (VisitorState) ctx.extensions.computeIfAbsent("taboolib.visitor", k -> new VisitorState());
    }

    /**
     * 初始化函数
     */
    static void init() {
        for (LifeCycle lifeCycle : LifeCycle.values()) {
            if (lifeCycle == LifeCycle.NONE) {
                continue;
            }
            // 只有 CONST 生命周期下优先级为 1，因为要在 PlatformFactory 之后运行
            int priority = lifeCycle == LifeCycle.CONST ? 1 : 0;
            // 注册任务
            TabooLib.registerLifeCycleTask(lifeCycle, priority, () -> ClassVisitorHandler.injectAll(lifeCycle));
        }
        PrimitiveIO.debug("ClassVisitorHandler 初始化完成。");
    }

    /**
     * 获取能够被 ClassVisitor 访问到的所有类
     */
    public static Set<ReflexClass> getClasses() {
        // 进入并行流之前把所需的每插件状态捕获进局部变量：
        // ForkJoinPool worker 线程没有上下文绑定，流内再调 TabooLibContext.current()
        // 或 scanState() 会被错误归因（见 .tmp/p2-design.md D3）
        final VisitorState state = state();
        // 扫描代数比对：运行期类路径在首轮扫描之后并入了新的内部库时缓存失效重建
        if (state.classes != null) {
            int currentGen = ProjectScannerKt.getScanGeneration().get();
            if (state.classesGeneration != currentGen) {
                PrimitiveIO.debug("运行期类路径已变化（扫描代数 {0} -> {1}），重建本插件的注入扫描缓存。", state.classesGeneration, currentGen);
                state.classes = null;
            }
        }
        if (state.classes == null) {
            long time = TabooLib.execution(() -> {
                // 扫描开始时捕获代数（不是结束时）：扫描中途若有新文件并入类路径，
                // 本次产物相对最终类路径已经过时，必须让代数差保留下来触发下次重建；
                // 结束时捕获会把「扫描期间的并入」一并吞掉，产生漏失效。
                final int scanStartGeneration = ProjectScannerKt.getScanGeneration().get();
                // 获取所有类
                // 这里会首次触发 runningClassMapInJar 的初始化
                Map<String, ReflexClass> allClasses = ProjectScannerKt.getRunningClassMap();
                // 扫描完成后、进入并行流之前捕获名单快照（此时首次扫描写入的名单已就位，
                // 首轮扫描也能享受第一阶段预过滤——与改造前读取 live 变量的时机一致）
                // 预过滤名单用进程级并集而非本插件 ScanState 快照：
                // 模块补全期并入的 jar 其注入名单只写进当时归因的首个上下文，
                // 用快照会把迟到模块里带类级 @Inject 的类永久错丢（ProbeB 场景实测）。
                final Set<String> injectClassesSnapshot = ProjectScanState.Companion.injectClassesUnionSnapshot();
                // 第一阶段：基于类名快速过滤（不触发反序列化）
                long phase1Start = System.currentTimeMillis();
                List<Map.Entry<String, ReflexClass>> candidates = allClasses.entrySet().parallelStream()
                        .filter(entry -> {
                            String key = entry.getKey();
                            // 排除非本项目 && 排除第三方库 && 排除匿名内部类
                            return isProjectClass(key) && !isLibraryClass(key) && !isAnonymousInnerClass(key) && isTabooLibInjectCandidate(key, injectClassesSnapshot);
                        })
                        .collect(Collectors.toList());
                long phase1Time = System.currentTimeMillis() - phase1Start;
                PrimitiveIO.debug("ClassVisitor 第一阶段过滤: {0} -> {1} 个候选类，用时 {2} 毫秒。", allClasses.size(), candidates.size(), phase1Time);
                // 第二阶段：并行检查注解和平台条件（会触发反序列化，但只针对候选类）
                long phase2Start = System.currentTimeMillis();
                Set<ReflexClass> result = candidates.parallelStream()
                        .map(entry -> readInjectableCandidate(state, entry))
                        .filter(Objects::nonNull)
                        .collect(Collectors.toCollection(LinkedHashSet::new));
                long phase2Time = System.currentTimeMillis() - phase2Start;
                // 发布的是扫描开始时刻的代数：扫描期间并入的类必然留下代数差触发重建；
                // 先写代数再写结果，保证另一个线程读到 classes 时对应的代数不会偏新
                state.classesGeneration = scanStartGeneration;
                state.classes = result;
                PrimitiveIO.debug("ClassVisitor 第二阶段过滤: {0} -> {1} 个有效类，用时 {2} 毫秒。", candidates.size(), result.size(), phase2Time);
            });
            PrimitiveIO.debug("ClassVisitor 总用时 {0} 毫秒。", time);
        }
        return state.classes;
    }

    /**
     * 获取候选类读取失败数量。
     */
    public static int getFailedCandidateCount() {
        return state().failedCandidateCount.get();
    }

    /**
     * 读取并检查候选类是否可以进入访问者链。
     *
     * 缓存命中时具体类记录会延迟到 getValue 才反序列化，因此取值也必须和结构检查
     * 处于同一个逐类异常边界内；失败只淘汰当前类，不能让 parallelStream 把异常抛成整轮扫描失败。
     */
    @Nullable
    static ReflexClass readInjectableCandidate(Map.Entry<String, ReflexClass> entry) {
        return readInjectableCandidate(state(), entry);
    }

    /**
     * 读取并检查候选类（显式指定状态）。
     * <p>
     * 供并行流内部使用：状态由调用方在进入并行流之前捕获，
     * 流内不得再经 TabooLibContext.current() 解析。
     */
    @Nullable
    static ReflexClass readInjectableCandidate(VisitorState state, Map.Entry<String, ReflexClass> entry) {
        String key = entry.getKey();
        try {
            ReflexClass value = entry.getValue();
            // 排除属于 TabooLib 但没有 Inject 注解的类
            if (isTabooLibClass(key) && !value.getStructure().isAnnotationPresent(Inject.class)) {
                return null;
            }
            // 检测有效平台 & 条件注解
            return checkPlatform(value) && checkRequires(value) ? value : null;
        } catch (Throwable ex) {
            state.failedCandidateCount.incrementAndGet();
            new RuntimeException("类结构读取失败，已跳过: " + key, ex).printStackTrace();
            return null;
        }
    }

    /**
     * 检查指定类是否允许在当前平台运行
     */
    public static boolean checkPlatform(ReflexClass cls) {
        if (cls.getStructure().isAnnotationPresent(PlatformSide.class)) {
            ClassAnnotation annotation = cls.getStructure().getAnnotation(PlatformSide.class);
            List<String> value = annotation.enumNameList("value");
            return value.isEmpty() || value.contains(Platform.CURRENT.name());
        }
        return true;
    }

    /**
     * 检查指定类是否满足 @Requires 条件
     * <p>
     * 单个 @Requires 内的所有条件是 AND 关系（必须全部满足）
     * 多个 @Requires 注解之间是 OR 关系（满足任意一个即可）
     * </p>
     */
    public static boolean checkRequires(ReflexClass cls) {
        if (cls.getStructure().isAnnotationPresent(Requires.class)) {
            ClassAnnotation annotation = cls.getStructure().getAnnotation(Requires.class);
            return checkSingleRequires(annotation);
        }
        return true;
    }

    /**
     * 检查单个 @Requires 注解的所有条件（AND 关系）
     */
    private static boolean checkSingleRequires(ClassAnnotation annotation) {
        // 1. 检查必须存在的类
        List<String> requiredClasses = annotation.list("classes");
        for (String className : requiredClasses) {
            if (className.startsWith("!")) {
                className = className.substring(1);
            }
            if (!isClassPresent(className)) {
                return false;
            }
        }
        // 2. 检查必须不存在的类
        List<String> missingClasses = annotation.list("missingClasses");
        for (String className : missingClasses) {
            if (className.startsWith("!")) {
                className = className.substring(1);
            }
            if (isClassPresent(className)) {
                return false;
            }
        }
        // 3. 检查系统属性
        List<String> systemProperties = annotation.list("systemProperty");
        for (String prop : systemProperties) {
            if (!checkSystemProperty(prop)) {
                return false;
            }
        }
        // 4. 检查环境变量
        List<String> envVars = annotation.list("env");
        for (String env : envVars) {
            if (!checkEnvironmentVariable(env)) {
                return false;
            }
        }
        return true;
    }

    /**
     * 检查类是否存在
     */
    static boolean isClassPresent(String className) {
        try {
            Class.forName(className, false, ClassVisitorHandler.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    /**
     * 检查系统属性条件
     *
     * @param condition 格式: "key=value"、"key!=value" 或 "key"（仅检查存在）
     */
    static boolean checkSystemProperty(String condition) {
        // 先检查不等于操作符（必须在等于之前，因为 != 包含 =）
        int neqIdx = condition.indexOf("!=");
        if (neqIdx != -1) {
            String key = condition.substring(0, neqIdx);
            if (key.isEmpty()) {
                throw new IllegalArgumentException("系统属性条件格式错误: key 不能为空");
            }
            String unexpectedValue = condition.substring(neqIdx + 2);
            String actualValue = System.getProperty(key);
            return !unexpectedValue.equals(actualValue);
        }
        int idx = condition.indexOf('=');
        if (idx == -1) {
            // 仅检查存在
            return System.getProperty(condition) != null;
        } else {
            // 检查键值匹配
            String key = condition.substring(0, idx);
            if (key.isEmpty()) {
                throw new IllegalArgumentException("系统属性条件格式错误: key 不能为空");
            }
            String expectedValue = condition.substring(idx + 1);
            String actualValue = System.getProperty(key);
            return expectedValue.equals(actualValue);
        }
    }

    /**
     * 检查环境变量条件
     *
     * @param condition 格式: "KEY=value"、"KEY!=value" 或 "KEY"（仅检查存在）
     */
    static boolean checkEnvironmentVariable(String condition) {
        // 先检查不等于操作符（必须在等于之前，因为 != 包含 =）
        int neqIdx = condition.indexOf("!=");
        if (neqIdx != -1) {
            String key = condition.substring(0, neqIdx);
            if (key.isEmpty()) {
                throw new IllegalArgumentException("环境变量条件格式错误: key 不能为空");
            }
            String unexpectedValue = condition.substring(neqIdx + 2);
            String actualValue = System.getenv(key);
            return !unexpectedValue.equals(actualValue);
        }
        int idx = condition.indexOf('=');
        if (idx == -1) {
            // 仅检查存在
            return System.getenv(condition) != null;
        } else {
            // 检查键值匹配
            String key = condition.substring(0, idx);
            if (key.isEmpty()) {
                throw new IllegalArgumentException("环境变量条件格式错误: key 不能为空");
            }
            String expectedValue = condition.substring(idx + 1);
            String actualValue = System.getenv(key);
            return expectedValue.equals(actualValue);
        }
    }

    /**
     * 注册依赖注入接口
     *
     * @param classVisitor 接口
     */
    public static void register(@NotNull ClassVisitor classVisitor) {
        VisitorGroup injectors = state().propertyMap.computeIfAbsent(classVisitor.getPriority(), i -> new VisitorGroup(classVisitor.getPriority()));
        injectors.getAll().add(classVisitor);
    }

    /**
     * 对给定类进行依赖注入
     *
     * @param clazz 类
     */
    public static void injectAll(@NotNull ReflexClass clazz) {
        for (Map.Entry<Byte, VisitorGroup> entry : state().propertyMap.entrySet()) {
            inject(clazz, entry.getValue(), null, false);
        }
    }

    /**
     * 根据生命周期对所有类进行依赖注入
     *
     * @param lifeCycle 生命周期
     */
    public static void injectAll(@NotNull LifeCycle lifeCycle) {
        final VisitorState state = state();
        long startTime = System.currentTimeMillis();
        // 处理延迟注入的类
        final Set<ReflexClass> delayedForThisCycle = state.delayedClasses.get(lifeCycle);
        if (delayedForThisCycle != null) {
            final List<LifeCycle> cyclesUtilNow = Arrays.stream(LifeCycle.values()).filter(cycle -> cycle.ordinal() < lifeCycle.ordinal()).collect(Collectors.toList());
            for (final LifeCycle cycle : cyclesUtilNow) {
                for (final ReflexClass clazz : delayedForThisCycle) {
                    for (Map.Entry<Byte, VisitorGroup> entry : state.propertyMap.entrySet()) {
                        inject(clazz, entry.getValue(), cycle, true);
                    }
                }
            }
            state.delayedClasses.remove(lifeCycle);
        }
        // 处理正常的类注入
        Set<ReflexClass> allClasses = getClasses();
        Map<String, Long> visitorTimes = new HashMap<>();
        for (Map.Entry<Byte, VisitorGroup> entry : state.propertyMap.entrySet()) {
            for (ClassVisitor visitor : entry.getValue().get(lifeCycle)) {
                String visitorName = visitor.getClass().getSimpleName();
                long visitorStart = System.currentTimeMillis();
                for (ReflexClass clazz : allClasses) {
                    injectSingleVisitor(clazz, visitor, lifeCycle);
                }
                long visitorTime = System.currentTimeMillis() - visitorStart;
                visitorTimes.merge(visitorName, visitorTime, Long::sum);
            }
        }
        long elapsed = System.currentTimeMillis() - startTime;
        if (elapsed > 50 && PrimitiveSettings.IS_DEBUG_MODE) {
            PrimitiveIO.debug("injectAll({0}): {1} 个类, 用时 {2} 毫秒", lifeCycle.name(), allClasses.size(), elapsed);
            visitorTimes.entrySet().stream()
                .filter(e -> e.getValue() > 10)
                .sorted((a, b) -> Long.compare(b.getValue(), a.getValue()))
                .forEach(e -> PrimitiveIO.debug("  - {0}: {1} 毫秒", e.getKey(), e.getValue()));
        }
        // ACTIVE 之后进入正常运行期、DISABLE 之后插件已停止：整份类结构（数千个 ReflexClass 及其字段/方法/注解对象）
        // 不再需要常驻堆内。释放强引用并清空 reflex 的 LRU 缓存（其强引用槽上限 1024，不清理的话小插件的类结构仍全部驻留）；
        // 之后再需要时会由 getClasses() 从类结构缓存按需重建。
        // （已知风险：共享框架模式下这是进程级清理，会打断其他插件正在进行的扫描重建，但正确性无损，见 .tmp/p2-design.md D5）
        if (lifeCycle == LifeCycle.ACTIVE || lifeCycle == LifeCycle.DISABLE) {
            state.classes = null;
            Reflex.clearCaches();
        }
    }

    /**
     * 对单个类执行单个 visitor
     */
    private static void injectSingleVisitor(ReflexClass clazz, ClassVisitor visitor, LifeCycle lifeCycle) {
        try {
            // 跳过注入
            if (clazz.getStructure().isAnnotationPresent(Ghost.class)) {
                return;
            }
            // 检查 SkipTo
            if (clazz.getStructure().isAnnotationPresent(SkipTo.class)) {
                int skip = clazz.getStructure().getAnnotation(SkipTo.class).getEnum("value", LifeCycle.CONST).ordinal();
                if (skip > lifeCycle.ordinal()) return;
            }
            visitor.visitStart(clazz);
            for (ClassField field : clazz.getStructure().getFields()) {
                visitor.visit(field, clazz);
            }
            for (ClassMethod method : clazz.getStructure().getMethods()) {
                visitor.visit(method, clazz);
            }
            visitor.visitEnd(clazz);
        } catch (Throwable ex) {
            new RuntimeException("类访问失败，已跳过: " + clazz.getName() + " / " + visitor.getClass().getName() + " (" + lifeCycle + ")", ex).printStackTrace();
        }
    }

    /**
     * 对给定类进行依赖注入
     *
     * @param clazz     类
     * @param group     注入组
     * @param lifeCycle 生命周期
     * @param isDelayTo 是否为 @DelayTo 的注入行为
     */
    public static void inject(@NotNull ReflexClass clazz, @NotNull VisitorGroup group, @Nullable LifeCycle lifeCycle, boolean isDelayTo) {
        // 跳过注入
        if (clazz.getStructure().isAnnotationPresent(Ghost.class)) {
            return;
        }
        // 检查 SkipTo
        if (lifeCycle != null && clazz.getStructure().isAnnotationPresent(SkipTo.class)) {
            int skip = clazz.getStructure().getAnnotation(SkipTo.class).getEnum("value", LifeCycle.CONST).ordinal();
            if (skip > lifeCycle.ordinal()) return;
        }
        // 检查 DelayTo
        if (lifeCycle != null && clazz.getStructure().isAnnotationPresent(DelayTo.class) && !isDelayTo) {
            final LifeCycle delayTo = clazz.getStructure().getAnnotation(DelayTo.class).getEnum("value", LifeCycle.CONST);
            if (delayTo.ordinal() > lifeCycle.ordinal()) {
                state().delayedClasses.computeIfAbsent(delayTo, k -> Collections.synchronizedSet(new HashSet<>())).add(clazz);
                return;
            }
        }
        // 依赖注入
        visitStart(clazz, group, lifeCycle);
        visitField(clazz, group, lifeCycle);
        visitMethod(clazz, group, lifeCycle);
        visitEnd(clazz, group, lifeCycle);
    }

    static void visitStart(ReflexClass clazz, VisitorGroup group, LifeCycle lifeCycle) {
        for (ClassVisitor visitor : group.get(lifeCycle)) {
            try {
                visitor.visitStart(clazz);
            } catch (Throwable ex) {
                new ClassVisitException(clazz, group, lifeCycle, ex).printStackTrace();
            }
        }
    }

    static void visitField(ReflexClass clazz, VisitorGroup group, LifeCycle lifeCycle) {
        for (ClassVisitor visitor : group.get(lifeCycle)) {
            for (ClassField field : clazz.getStructure().getFields()) {
                try {
                    visitor.visit(field, clazz);
                } catch (Throwable ex) {
                    new ClassVisitException(clazz, group, lifeCycle, field, ex).printStackTrace();
                }
            }
        }
    }

    static void visitMethod(ReflexClass clazz, VisitorGroup group, LifeCycle lifeCycle) {
        for (ClassVisitor visitor : group.get(lifeCycle)) {
            for (ClassMethod method : clazz.getStructure().getMethods()) {
                try {
                    visitor.visit(method, clazz);
                } catch (Throwable ex) {
                    new ClassVisitException(clazz, group, lifeCycle, method, ex).printStackTrace();
                }
            }
        }
    }

    static void visitEnd(ReflexClass clazz, VisitorGroup group, LifeCycle lifeCycle) {
        for (ClassVisitor visitor : group.get(lifeCycle)) {
            try {
                visitor.visitEnd(clazz);
            } catch (Throwable ex) {
                new ClassVisitException(clazz, group, lifeCycle, ex).printStackTrace();
            }
        }
    }

    /**
     * 是否为匿名内部类
     */
    static boolean isAnonymousInnerClass(String name) {
        int lastSpectator = name.lastIndexOf("$");
        if (lastSpectator == -1) return false;
        String className = name.substring(lastSpectator + 1);
        for (int i = 0; i < className.length(); i++) {
            if (!Character.isDigit(className.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    /**
     * 是否为本项目的类。
     * <p>
     * 未重定位/共享框架模式（groupId 与 taboolibId 同为 "taboolib"）下，插件业务包名与
     * 框架包名没有任何前缀关系，旧的前缀检查会把所有业务类全部漏掉；此时放行全部类，
     * 第三方库由 isLibraryClass 过滤、框架类由 isTabooLibInjectCandidate 二次过滤兜底。
     */
    static boolean isProjectClass(String name) {
        String groupId = ProjectInfoKt.getGroupId();
        if (groupId.equals(ProjectInfoKt.getTaboolibId())) {
            return true;
        }
        return name.startsWith(groupId) || name.startsWith(ProjectInfoKt.getTaboolibId());
    }

    /**
     * TabooLib 自身类只有带类级 @Inject 时才会被保留（见 readInjectableCandidate）。
     * 第一阶段用扫描缓存里记录的 @Inject 名单预过滤，避免为几百个注定被丢弃的
     * taboolib 类反序列化/构建结构。名单未知（null）时不过滤，保持原行为。
     *
     * @param known 进入并行流之前捕获的名单快照（null 表示未知，不做预过滤）
     */
    private static boolean isTabooLibInjectCandidate(String name, @Nullable Set<String> known) {
        if (!isTabooLibClass(name)) {
            return true;
        }
        return known == null || known.contains(name);
    }

    /**
     * 是否为 TabooLib 类
     */
    static boolean isTabooLibClass(String name) {
        return name.startsWith(ProjectInfoKt.getTaboolibPath()) || name.startsWith(ProjectInfoKt.getTaboolibId());
    }

    /**
     * 是否为可能的第三方库
     * 通过包名判断
     */
    static boolean isLibraryClass(String name) {
        return name.contains(".library.") || name.contains(".libs.");
    }
}
