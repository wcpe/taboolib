package taboolib.common;

import org.jetbrains.annotations.NotNull;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import static taboolib.common.PrimitiveIO.t;

/**
 * TabooLib
 * taboolib.common.TabooLib
 *
 * @author sky
 * @since 2021/6/15 2:45 下午
 */
public class TabooLib {

    /**
     * 默认类查找器。
     */
    public static ClassFinder newClassFinder() {
        return new ClassFinder() {

            @Override
            public Class<?> getClass(String name) throws ClassNotFoundException {
                return Class.forName(name);
            }

            @Override
            public Class<?> getClass(String name, boolean initialize) throws ClassNotFoundException {
                return Class.forName(name, initialize, TabooLib.class.getClassLoader());
            }

            @Override
            public Class<?> getClass(String name, boolean initialize, ClassLoader classLoader) throws ClassNotFoundException {
                return Class.forName(name, initialize, classLoader);
            }
        };
    }

    /**
     * 执行生命周期任务
     */
    public static void lifeCycle(LifeCycle lifeCycle) {
        TabooLibContext context = TabooLibContext.current();
        if (context.stopped) {
            return;
        }
        // 检查 Kotlin 环境是否就绪
        if (!TabooLib.isKotlinEnvironment()) {
            context.stopped = true;
            throw new RuntimeException(
                    t(
                            "运行环境初始化失败，请反馈此问题 (没有找到 Kotlin 环境)",
                            "Runtime environment setup failed, please feedback! (Kotlin Environment Not Found)"
                    ));
        }
        long time = execution(() -> {
            // 记录生命周期
            context.currentLifeCycle = lifeCycle;
            // 运行生命周期任务
            List<LifeCycleTask> taskList = context.lifeCycleTask.remove(lifeCycle);
            if (taskList != null) {
                for (LifeCycleTask task : taskList) {
                    task.run();
                }
            }
        });
        PrimitiveIO.debug("生命周期 \"{0}\" 用时 {1} 毫秒。", lifeCycle, time);
        // 服务端在首个上下文进入 ACTIVE 后汇总。独立应用没有插件所有者，启动止于 ENABLE。
        if (TabooLibContext.isBootstrap(context) && (lifeCycle == LifeCycle.ACTIVE
                || (lifeCycle == LifeCycle.ENABLE && context.getOwner() == null))) {
            String summary = CacheStatistics.finish();
            if (summary != null) PrimitiveIO.println(summary);
        }
    }

    /**
     * 推迟任务到指定生命周期下执行，如果生命周期已经过去则立即执行
     *
     * @param lifeCycle 生命周期
     * @param runnable  任务
     */
    public static void registerLifeCycleTask(LifeCycle lifeCycle, int priority, Runnable runnable) {
        TabooLibContext context = TabooLibContext.current();
        // 推断抑制窗口内的登记是「模块补全期的迟到登记」，属于模块机制而非当前调用栈的
        // 插件业务。此时绝不能走「已越过即立即执行」捷径：current() 回落的是首个上下文
        // （提供者），其生命周期必然已越过早期阶段，捷径会让任务只在提供者上跑一次、
        // 模板登记与 retro 传播被整个绕过——其他插件永远收不到该模块的生命周期任务。
        if (TabooLibContext.isInferenceSuppressed()) {
            LifeCycleTask task = new LifeCycleTask() {

                @Override
                public int priority() {
                    return priority;
                }

                @Override
                public void run() {
                    runnable.run();
                }
            };
            // 登记模板并 retro 传播到所有已认领的非首个上下文（阶段未过入队、已过立即执行）
            TabooLibContext.registerTemplate(lifeCycle, task);
            // 首个上下文不在 retro 传播范围内，这里单独处理
            if (context.currentLifeCycle.ordinal() >= lifeCycle.ordinal()) {
                TabooLibContext.deferRetroImmediate(context, lifeCycle, task);
            } else {
                List<LifeCycleTask> tasks = context.lifeCycleTask.computeIfAbsent(lifeCycle, k -> new CopyOnWriteArrayList<>());
                tasks.add(task);
                tasks.sort(Comparator.comparingInt(LifeCycleTask::priority));
            }
            return;
        }
        if (context.currentLifeCycle.ordinal() >= lifeCycle.ordinal()) {
            runnable.run();
        } else {
            LifeCycleTask task = new LifeCycleTask() {

                @Override
                public int priority() {
                    return priority;
                }

                @Override
                public void run() {
                    runnable.run();
                }
            };
            // 模块初始化期登记的全局任务同时作为模板：之后每个插件上下文都会复制一份
            // （共享 TabooLib 时模块只初始化一次，但每个插件都要按自己的类图跑生命周期任务）
            if (TabooLibContext.isBootstrap(context)) {
                TabooLibContext.registerTemplate(lifeCycle, task);
            }
            List<LifeCycleTask> tasks = context.lifeCycleTask.computeIfAbsent(lifeCycle, k -> new CopyOnWriteArrayList<>());
            tasks.add(task);
            tasks.sort(Comparator.comparingInt(LifeCycleTask::priority));
        }
    }

    /**
     * 检查当前 Kotlin 环境是否有效
     */
    public static boolean isKotlinEnvironment() {
        try {
            Class.forName("kotlin.Lazy", false, ClassAppender.getClassLoader());
            return true;
        } catch (ClassNotFoundException ignored) {
            return false;
        }
    }

    /**
     * 检查当前 Kotlin Coroutines 环境是否有效
     */
    public static boolean isKotlinCoroutinesEnvironment() {
        try {
            Class.forName("kotlinx.coroutines.CoroutineScope", false, ClassAppender.getClassLoader());
            return true;
        } catch (ClassNotFoundException ignored) {
            return false;
        }
    }

    /**
     * 获取当前生命周期
     */
    @NotNull
    public static LifeCycle getCurrentLifeCycle() {
        return TabooLibContext.current().currentLifeCycle;
    }

    /**
     * 是否停止 TabooLib 及插件加载流程
     */
    public static boolean isStopped() {
        return TabooLibContext.current().stopped;
    }

    /**
     * 停止 TabooLib 及插件加载流程
     *
     * @param value 是否停止
     */
    public static void setStopped(boolean value) {
        TabooLibContext.current().stopped = value;
    }

    /**
     * 获取当前插件所有被唤醒的类
     */
    public static Map<String, Object> getAwakenedClasses() {
        return TabooLibContext.current().awakenedClasses;
    }

    /**
     * 获取类
     * 由于 Paper 1.20.6+ 会在运行时修改字节码以接管插件的 Class.forName 调用，
     * 因此 TabooLib 的外部模块均需要通过此方法获取类，以借助 Paper 的重定向机制。
     */
    public static Class<?> getClass(String name) throws ClassNotFoundException {
        return TabooLibContext.current().classFinder.getClass(name);
    }

    /**
     * 获取类
     * 逆天 Paper，这俩玩意儿反而不接管，想不明白。
     */
    public static Class<?> getClass(String name, boolean initialize) throws ClassNotFoundException {
        return TabooLibContext.current().classFinder.getClass(name, initialize);
    }

    public static Class<?> getClass(String name, boolean initialize, ClassLoader classLoader) throws ClassNotFoundException {
        return TabooLibContext.current().classFinder.getClass(name, initialize, classLoader);
    }

    public static void setClassFinder(ClassFinder classFinder) {
        TabooLibContext.current().classFinder = classFinder;
    }

    public static ClassFinder getClassFinder() {
        return TabooLibContext.current().classFinder;
    }

    public static abstract class ClassFinder {

        public abstract Class<?> getClass(String name) throws ClassNotFoundException;

        public abstract Class<?> getClass(String name, boolean initialize) throws ClassNotFoundException;

        public abstract Class<?> getClass(String name, boolean initialize, ClassLoader classLoader) throws ClassNotFoundException;
    }

    /**
     * 执行给定的代码块，并返回所用时间（以毫秒为单位）。
     *
     * @param task 要执行的代码块
     * @return 执行代码块所用的时间（以毫秒为单位）
     */
    public static long execution(Runnable task) {
        long startTime = System.nanoTime();
        // 执行传入的代码块
        task.run();
        long endTime = System.nanoTime();
        // 计算执行时间（以毫秒为单位）
        return (endTime - startTime) / 1_000_000;
    }
}
