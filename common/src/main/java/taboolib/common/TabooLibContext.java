package taboolib.common;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import taboolib.common.platform.Plugin;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;

/**
 * 每插件上下文。
 * <p>
 * 共享 TabooLib（多个插件共用同一份 {@code taboolib.*} 类）后，框架原先的静态状态不再天然
 * 按插件隔离：生命周期、唤醒类、类查找器、类图扫描结果等都是进程唯一的一份。
 * 这里把这些状态收进按插件名登记的上下文，静态 API 经 {@link #current()} 取当前插件的上下文。
 * <p>
 * 当前上下文的解析顺序：
 * <ol>
 *     <li>线程上绑定的上下文（插件生命周期回调等入口处 {@link #bind}）；</li>
 *     <li>按调用栈上的业务类加载器推断仍然有效的上下文；</li>
 *     <li>首个创建的上下文（未绑定时的兜底：单插件/旧行为与全局代码都落到这里）。</li>
 * </ol>
 * <p>
 * 生命周期任务模板：模块初始化期（上下文还没被任何插件认领时）登记的全局任务会同时写入
 * {@link #TEMPLATES}，之后每个新插件上下文创建时复制一份——共享 TabooLib 时模块只会初始化一次，
 * 但每个插件都要按自己的类图跑一遍这些生命周期任务（扫描、注入、释放等）。
 */
public final class TabooLibContext {

    /** 按插件名登记的上下文 */
    private static final Map<String, TabooLibContext> REGISTRY = new ConcurrentHashMap<>();

    /** 线程上绑定的「当前插件上下文」 */
    private static final ThreadLocal<TabooLibContext> CURRENT = new ThreadLocal<>();

    /** 模块初始化期登记的全局生命周期任务模板 */
    private static final Map<LifeCycle, List<LifeCycleTask>> TEMPLATES = new ConcurrentHashMap<>();

    /** 首个创建的上下文（未绑定时的兜底） */
    private static volatile TabooLibContext first;

    /** 即便最后一个消费者先卸载，提供者仍可能收到独立插件的撤销消息。 */
    private static volatile boolean sharedFramework;

    /**
     * 框架包前缀（如 {@code org.example.taboolib}；未重定位/共享模式下为裸 {@code taboolib}）。
     * 调用栈归属推断用：由框架前缀开头的类不算业务类。
     */
    private static final String FRAMEWORK_PREFIX = deriveFrameworkPrefix();

    /** 调用栈推断结果缓存：业务类 → 所属上下文，消费者释放时移除 */
    private static final Map<Class<?>, TabooLibContext> CALLER_CACHE = new ConcurrentHashMap<>();

    static String deriveFrameworkPrefix() {
        String self = TabooLibContext.class.getName();
        String suffix = ".common.TabooLibContext";
        return self.endsWith(suffix) ? self.substring(0, self.length() - suffix.length()) : "taboolib";
    }

    /**
     * 判断类名是否属于框架自身（含重定位后的框架前缀）。
     * <p>
     * 共享框架下模块级监听器是进程级全局监听，不能按插件上下文重复注册；
     * 调用方据此识别框架类并做一次性的全局去重。
     */
    public static boolean isFrameworkClass(@NotNull String className) {
        return className.startsWith(FRAMEWORK_PREFIX + ".") || className.startsWith("taboolib.");
    }

    /**
     * 调用栈提取器（Java 8 兼容的 SecurityManager 方式，远比 getStackTrace 便宜）。
     */
    @SuppressWarnings("removal")
    private static final class CallerResolver extends SecurityManager {

        static final CallerResolver INSTANCE = new CallerResolver();

        Class<?>[] classContext() {
            return getClassContext();
        }
    }

    private volatile String name;
    private volatile boolean claimed;

    // 名称与版本一起发布。诊断不能使用上下文临时名（可能是本地文件名）。
    private volatile Map.Entry<String, String> consumerInfo;

    /** 插件源文件（类扫描 / 缓存标识用）；null 时回落到 TabooLib 类自身的位置 */
    private volatile File sourceFile;

    /** 插件自身的类加载器（扫描类解析、调用栈归属推断用） */
    private volatile ClassLoader pluginClassLoader;

    /** 平台插件实例（如 BukkitPlugin 子类实例） */
    private volatile Object owner;

    /** 是否停止加载 */
    public volatile boolean stopped;

    /** 当前生命周期 */
    public volatile LifeCycle currentLifeCycle = LifeCycle.NONE;

    /** 当前插件所有被唤醒的类 */
    public final ConcurrentHashMap<String, Object> awakenedClasses = new ConcurrentHashMap<>();

    /** 已注册的跨平台服务 */
    public final ConcurrentHashMap<String, Object> serviceMap = new ConcurrentHashMap<>();

    /** 生命周期任务 */
    public final ConcurrentHashMap<LifeCycle, List<LifeCycleTask>> lifeCycleTask = new ConcurrentHashMap<>();

    /** 其他模块挂载的每插件状态（类图扫描结果、类结构集合等） */
    public final ConcurrentHashMap<String, Object> extensions = new ConcurrentHashMap<>();

    /** 运行期资源归当前插件所有，不参与生命周期模板复制。 */
    private final Map<Class<?>, AutoCloseable> resources = new LinkedHashMap<>();
    private volatile boolean released;

    /** 只保护本上下文的缓存回填与清理，不能和运行外部工厂的资源锁混用。 */
    private final Object callerCacheLock = new Object();

    /** 同一插件内按类型惰性创建。构造时允许先取得依赖资源，释放时顺序相反。 */
    public synchronized <T extends AutoCloseable> T resource(Class<T> type, Supplier<T> factory) {
        if (released) {
            throw new IllegalStateException("插件上下文已释放：" + name);
        }
        AutoCloseable existing = resources.get(type);
        if (existing != null) {
            return type.cast(existing);
        }
        T value = factory.get();
        resources.put(type, value);
        return value;
    }

    /** 先摘除再逐项关闭，不在持锁期间调用外部代码。 */
    public void releaseResources() throws Exception {
        List<AutoCloseable> pending;
        synchronized (this) {
            released = true;
            pending = new ArrayList<>(resources.values());
            resources.clear();
        }
        Throwable failure = null;
        for (int i = pending.size() - 1; i >= 0; i--) {
            try {
                pending.get(i).close();
            } catch (Throwable ex) {
                if (failure == null) {
                    failure = ex;
                } else if (failure != ex) {
                    failure.addSuppressed(ex);
                }
            }
        }
        // 共享框架的提供者持有注册表。消费者卸载后，不能再通过旧的调用栈或名称找到它。
        // 首个上下文属于框架自身，仍承担模板来源和无绑定调用的兜底职责。
        if (this != first) {
            REGISTRY.remove(name, this);
            synchronized (callerCacheLock) {
                CALLER_CACHE.values().removeIf(context -> context == this);
            }
        }
        if (failure instanceof Error) {
            throw (Error) failure;
        }
        if (failure instanceof Exception) {
            throw (Exception) failure;
        }
        if (failure != null) {
            throw new IllegalStateException(failure);
        }
    }

    /** 类查找器 */
    public volatile TabooLib.ClassFinder classFinder = TabooLib.newClassFinder();

    /** 插件实现（Plugin 子类实例） */
    public volatile Plugin plugin;

    private TabooLibContext(String name) {
        this.name = name;
    }

    @NotNull
    public String getName() {
        return name;
    }

    @Nullable
    public File getSourceFile() {
        return sourceFile;
    }

    public void setSourceFile(@Nullable File sourceFile) {
        this.sourceFile = sourceFile;
    }

    @Nullable
    public ClassLoader getPluginClassLoader() {
        return pluginClassLoader;
    }

    public void setPluginClassLoader(@Nullable ClassLoader pluginClassLoader) {
        this.pluginClassLoader = pluginClassLoader;
    }

    @Nullable
    public Object getOwner() {
        return owner;
    }

    /** 共享入口可能使用文件名认领上下文。通过平台实例定位，避免误建同名的空上下文。 */
    @Nullable
    public static TabooLibContext findByOwner(@NotNull Object owner) {
        for (TabooLibContext context : REGISTRY.values()) {
            if (context.owner == owner && !context.released) {
                return context;
            }
        }
        return null;
    }

    public void setOwner(@Nullable Object owner) {
        this.owner = owner;
    }

    public boolean isClaimed() {
        return claimed;
    }

    /** 同一份框架的首个入口负责引导，此后认领独立生命周期的入口为共享消费者。 */
    public boolean isSharedConsumer() {
        return claimed && this != first;
    }

    /** 仅在共享消费者加载时读取自己的版本声明。缺失时不猜测，也不影响兼容性。 */
    public void recordConsumer(String pluginName) {
        if (!isSharedConsumer() || released) return;
        java.util.Properties versions = SharedFrameworkCheck.readJarEntry(sourceFile, "META-INF/taboolib/version.properties");
        String declared = versions == null ? null : versions.getProperty(PrimitiveSettings.ID);
        consumerInfo = new java.util.AbstractMap.SimpleImmutableEntry<>(pluginName, declared);
    }

    /** 不调用 current 或 of，不持有插件、加载器或旧上下文的引用。 */
    static List<Map.Entry<String, String>> consumers() {
        List<Map.Entry<String, String>> entries = new ArrayList<>();
        REGISTRY.forEach((key, context) -> {
            Map.Entry<String, String> info = context.consumerInfo;
            if (info != null && !context.released && !context.stopped && context.currentLifeCycle != LifeCycle.DISABLE
                    && REGISTRY.get(key) == context) {
                entries.add(info);
            }
        });
        return entries;
    }

    public static boolean isSharedFramework() {
        return sharedFramework;
    }

    /** 框架级资源应随引导上下文释放，不受首次调用它的消费者影响。 */
    @NotNull
    public static TabooLibContext framework() {
        TabooLibContext bootstrap = first;
        return bootstrap == null ? current() : bootstrap;
    }

    /**
     * 取（或创建）指定名字的上下文。
     */
    @NotNull
    public static TabooLibContext of(@NotNull String name) {
        TabooLibContext ctx = REGISTRY.get(name);
        if (ctx != null) {
            return ctx;
        }
        ctx = new TabooLibContext(name);
        TabooLibContext prev = REGISTRY.putIfAbsent(name, ctx);
        if (prev != null) {
            return prev;
        }
        synchronized (TabooLibContext.class) {
            if (first == null) {
                first = ctx;
            }
        }
        return ctx;
    }

    /**
     * 当前上下文。
     * <p>
     * 解析顺序：线程绑定 → 调用栈归属推断 → 首个创建的上下文兜底（与旧全局行为一致）。
     * 调用栈推断用于事件回调、异步线程等没有显式绑定的场景：找到栈上第一个
     * 「属于某插件类加载器且不是框架类」的业务类，按类归属解析上下文并按类缓存结果。
     */
    @NotNull
    public static TabooLibContext current() {
        TabooLibContext ctx = CURRENT.get();
        if (ctx != null) {
            return ctx;
        }
        ctx = inferFromCallStack();
        if (ctx != null) {
            return ctx;
        }
        TabooLibContext f = first;
        if (f != null) {
            return f;
        }
        return of(PrimitiveIO.getRunningFileName());
    }

    /**
     * 经调用栈推断当前业务归属的上下文；无法归因时返回 null。
     * <p>
     * 只扫描有限深度（业务调用方几乎总是出现在栈顶十几个帧内）：
     * 命中过的业务类会按类缓存结果，真正反复走这段逻辑的只有
     * 「纯框架/服务端帧」的稀有路径，限深保证其开销有界。
     */
    /**
     * 调用栈归属推断的线程级抑制标记。
     * <p>
     * 共享框架的模块补全场景：模块在消费者插件的构造期才被加载，其 init 代码
     * 运行于消费者构造函数的调用栈内——此时按调用栈归因会把模块机制的生命周期任务
     * 错误地注册进消费者自己的上下文（而不是模板体系），其他插件永远拿不到。
     * 模块加载期间置起此标记，推断被跳过、一律回落到首个上下文（模板来源）。
     */
    private static final ThreadLocal<Boolean> INFERENCE_SUPPRESSED = new ThreadLocal<>();

    /**
     * 抑制（或恢复）当前线程的调用栈上下文归属推断。
     * <p>
     * 抑制窗口同时是「迟到生命周期任务立即执行」的批处理窗口：窗口内 retro 传播
     * 遇到的立即执行需求不逐个触发，而是按上下文缓冲、窗口结束时按
     * （生命周期阶段, 优先级）排序后统一执行——与正常生命周期推进中的排序契约一致。
     *
     * @return 之前的抑制状态（供嵌套恢复）
     */
    public static boolean suppressInference(boolean suppressed) {
        Boolean prev = INFERENCE_SUPPRESSED.get();
        if (suppressed) {
            INFERENCE_SUPPRESSED.set(Boolean.TRUE);
            ensureRetroBuffer();
        } else {
            INFERENCE_SUPPRESSED.remove();
            // 窗口结束：冲刷本线程缓冲的 retro 立即执行任务
            flushRetroBuffer();
        }
        return prev != null && prev;
    }

    /**
     * 当前线程是否处于推断抑制窗口内。
     * {@link TabooLib#registerLifeCycleTask} 用它区分「正常生命周期推进期的登记」
     * 与「模块补全期的迟到登记」——后者不能走「已越过即立即执行」捷径，
     * 否则模板登记与 retro 传播会被整个绕过。
     */
    public static boolean isInferenceSuppressed() {
        return INFERENCE_SUPPRESSED.get() != null;
    }

    /**
     * retro 传播中「上下文生命周期已越过目标阶段」的待执行任务。
     */
    private static final class RetroEntry {

        final TabooLibContext context;
        final LifeCycle lifeCycle;
        final LifeCycleTask task;

        RetroEntry(TabooLibContext context, LifeCycle lifeCycle, LifeCycleTask task) {
            this.context = context;
            this.lifeCycle = lifeCycle;
            this.task = task;
        }
    }

    /** 推断抑制窗口内缓冲的 retro 立即执行任务（仅本线程访问） */
    private static final ThreadLocal<List<RetroEntry>> RETRO_BUFFER = new ThreadLocal<>();

    /**
     * retro 传播中对已越过阶段的上下文执行任务的入口。
     * 抑制窗口内缓冲等待统一冲刷（保证排序）；窗口外立即执行。
     */
    static void deferRetroImmediate(@NotNull TabooLibContext ctx, @NotNull LifeCycle lifeCycle, @NotNull LifeCycleTask task) {
        List<RetroEntry> buffer = RETRO_BUFFER.get();
        if (buffer != null) {
            buffer.add(new RetroEntry(ctx, lifeCycle, task));
            return;
        }
        runRetroImmediate(ctx, task);
    }

    /**
     * 开始（或进入嵌套的）批处理窗口。由 suppressInference(true) 链路调用。
     */
    static void ensureRetroBuffer() {
        if (RETRO_BUFFER.get() == null) {
            RETRO_BUFFER.set(new java.util.ArrayList<>());
        }
    }

    /**
     * 在目标上下文内立即执行 retro 任务。失败记为错误日志（不静默降级，
     * 也不让迟到任务拖垮整个模块补全）。
     */
    private static void runRetroImmediate(@NotNull TabooLibContext ctx, @NotNull LifeCycleTask task) {
        TabooLibContext prev = bind(ctx);
        try {
            task.run();
        } catch (Throwable ex) {
            PrimitiveIO.error("迟到的生命周期任务在上下文 " + ctx.getName() + " 内立即执行失败：" + ex);
        } finally {
            unbind(prev);
        }
    }

    /**
     * 冲刷 retro 缓冲：按（生命周期阶段, 优先级）排序后逐个在目标上下文内执行。
     * 排序契约与正常生命周期推进（TabooLib.lifeCycle 队列按 priority 排序）一致；
     * 同键保持登记顺序（稳定排序），与模块 init 原有的注册序语义衔接。
     */
    private static void flushRetroBuffer() {
        List<RetroEntry> buffer = RETRO_BUFFER.get();
        RETRO_BUFFER.remove();
        if (buffer == null || buffer.isEmpty()) {
            return;
        }
        List<RetroEntry> sorted = new java.util.ArrayList<>(buffer);
        sorted.sort(java.util.Comparator
                .comparingInt((RetroEntry e) -> e.lifeCycle.ordinal())
                .thenComparingInt(e -> e.task.priority()));
        for (RetroEntry entry : sorted) {
            runRetroImmediate(entry.context, entry.task);
        }
    }

    @Nullable
    static TabooLibContext inferFromCallStack() {
        if (INFERENCE_SUPPRESSED.get() != null) {
            return null;
        }
        try {
            Class<?>[] frames = CallerResolver.INSTANCE.classContext();
            if (frames == null) {
                return null;
            }
            int limit = Math.min(frames.length, 16);
            for (int depth = 0; depth < limit; depth++) {
                Class<?> frame = frames[depth];
                // 跳过基础设施：本类、SecurityManager、JDK 内部
                if (frame == TabooLibContext.class || frame == CallerResolver.class || frame.getName().startsWith("java.")) {
                    continue;
                }
                // 框架类不算业务类（共享模式下所有插件共用同一份框架类）
                if (frame.getName().startsWith(FRAMEWORK_PREFIX + ".") || frame.getName().startsWith("taboolib.")) {
                    continue;
                }
                TabooLibContext cached = CALLER_CACHE.get(frame);
                if (cached != null) {
                    return cached.released ? null : cached;
                }
                ClassLoader loader = frame.getClassLoader();
                if (loader == null) {
                    continue;
                }
                for (TabooLibContext ctx : REGISTRY.values()) {
                    if (ctx.pluginClassLoader == loader) {
                        return ctx.cacheCaller(frame);
                    }
                }
                // 该业务类不属于任何已注册插件（其它插件/服务端代码），不做负缓存——
                // 本插件可能还没完成 claim，后续帧仍可能归因
                return null;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /**
     * 与 releaseResources 清理缓存使用同一把锁。先写入的项由释放流程清理，
     * 已经选中但晚到的写入直接放弃。缓存命中不需要加锁。
     */
    @Nullable
    TabooLibContext cacheCaller(Class<?> frame) {
        synchronized (callerCacheLock) {
            if (released) {
                return null;
            }
            CALLER_CACHE.put(frame, this);
            return this;
        }
    }

    @Nullable
    public static TabooLibContext getBound() {
        return CURRENT.get();
    }

    /**
     * 绑定当前上下文，返回之前的绑定（供 {@link #unbind} 恢复）。
     */
    @Nullable
    public static TabooLibContext bind(@NotNull TabooLibContext ctx) {
        TabooLibContext prev = CURRENT.get();
        CURRENT.set(ctx);
        return prev;
    }

    /**
     * 恢复之前的线程绑定。
     */
    public static void unbind(@Nullable TabooLibContext prev) {
        if (prev == null) {
            CURRENT.remove();
        } else {
            CURRENT.set(prev);
        }
    }

    /**
     * 插件认领自己的上下文。
     * <p>
     * 首个插件认领「启动期上下文」（静态初始化、模块加载阶段记下的状态都归它）；
     * 之后加载的插件新建自己的上下文并复制一份生命周期任务模板。
     */
    @NotNull
    public static TabooLibContext claim(@NotNull String name, @Nullable File sourceFile, @Nullable Object owner) {
        synchronized (TabooLibContext.class) {
            TabooLibContext f = first;
            if (f != null && !f.claimed) {
                f.claimed = true;
                String old = f.name;
                if (!old.equals(name)) {
                    REGISTRY.remove(old, f);
                    f.name = name;
                    REGISTRY.put(name, f);
                }
                if (sourceFile != null) {
                    f.sourceFile = sourceFile;
                }
                f.owner = owner;
                return f;
            }
            TabooLibContext ctx = of(name);
            ctx.claimed = true;
            if (ctx != first) {
                sharedFramework = true;
            }
            if (sourceFile != null) {
                ctx.sourceFile = sourceFile;
            }
            ctx.owner = owner;
            seedTemplates(ctx);
            return ctx;
        }
    }

    /**
     * 判断是不是「首个上下文」（模板来源）。
     * <p>
     * 服务端插件加载是串行的：第二个插件被创建之前，所有登记进首个上下文的生命周期任务
     * 都无法区分是「模块机制」还是「首插件业务」，而模块机制（扫描、注入、释放等）漏传播
     * 是致命错误、首插件业务的少量误传播只是边缘case，因此模板来源取首个上下文全程
     * （不只认领先后的启动期）。后续插件上下文在 claim 时复制当时的模板快照。
     */
    public static boolean isBootstrap(@NotNull TabooLibContext ctx) {
        return first == ctx;
    }

    /**
     * 登记全局生命周期任务模板（每个新插件上下文会复制一份）。
     * <p>
     * 模板快照只在「之后创建」的上下文 claim 时播种；对「已经存在」的非首个上下文，
     * 这里同步追加传播（retro-propagation）——共享框架下模块可能在第二、三个插件的
     * 构造期才被补全加载，其 init 注册的生命周期任务必须抵达每一个插件上下文，
     * 否则先加载的插件永远缺失该模块的扫描/注入/释放逻辑。
     * <p>
     * 对生命周期已越过目标阶段的上下文，与 {@link TabooLib#registerLifeCycleTask} 的
     * 语义一致：立即在该上下文内执行任务。
     * <p>
     * 首个上下文（模板来源）不在传播范围内——调用方登记模板时已经把任务直接注册进
     * 首个上下文自己的任务队列（见 {@link TabooLib#registerLifeCycleTask}）。
     */
    public static void registerTemplate(@NotNull LifeCycle lifeCycle, @NotNull LifeCycleTask task) {
        // 并发不变量：claim 的 seedTemplates 在类锁内完成，而本方法的 retro 循环不加锁。
        // 两者真正并发时存在理论性重复登记窗口（retro 先入队、seed 又复制一份）。
        // 该窗口依赖服务端插件加载的串行性不成立——所有平台的插件构造/认领都在
        // 主加载线程串行进行，registerTemplate 的触发点（模块补全）同样在该线程内。
        // 若未来引入并行插件加载，必须把 retro 传播与 seed 收进同一把锁。
        TEMPLATES.computeIfAbsent(lifeCycle, k -> new CopyOnWriteArrayList<>()).add(task);
        TabooLibContext firstCtx = first;
        for (TabooLibContext ctx : REGISTRY.values()) {
            if (ctx == firstCtx || !ctx.claimed) {
                continue;
            }
            if (ctx.currentLifeCycle.ordinal() >= lifeCycle.ordinal()) {
                deferRetroImmediate(ctx, lifeCycle, task);
            } else {
                List<LifeCycleTask> tasks = ctx.lifeCycleTask.computeIfAbsent(lifeCycle, k -> new CopyOnWriteArrayList<>());
                tasks.add(task);
                tasks.sort(java.util.Comparator.comparingInt(LifeCycleTask::priority));
            }
        }
    }

    private static void seedTemplates(@NotNull TabooLibContext ctx) {
        for (Map.Entry<LifeCycle, List<LifeCycleTask>> entry : TEMPLATES.entrySet()) {
            List<LifeCycleTask> list = new CopyOnWriteArrayList<>(entry.getValue());
            list.sort((a, b) -> Integer.compare(a.priority(), b.priority()));
            ctx.lifeCycleTask.put(entry.getKey(), list);
        }
    }
}
