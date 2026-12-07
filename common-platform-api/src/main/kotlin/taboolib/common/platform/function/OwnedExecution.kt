package taboolib.common.platform.function

import taboolib.common.platform.ProxyCommandSender
import taboolib.common.platform.service.PlatformExecutor
import taboolib.common.platform.service.PlatformScheduler
import taboolib.common.util.Location
import java.util.concurrent.CompletableFuture

/**
 * 跨平台「归属执行」入口：把任务投递到拥有目标状态的线程执行。
 *
 * 设计背景（Folia 线程模型）：
 * Folia 没有唯一主线程，实体/方块状态只能由「拥有它们的区域线程」访问，
 * 全局区域线程不拥有任何区域数据。跨平台模块（kether、ui、nms、effect 等）
 * 若沿用旧的 [submit]（在 Bukkit 上落到主线程 / Folia 全局区域线程）执行实体或
 * 世界状态操作，在 Folia 上会违反线程模型。本组函数按「归属」投递：
 *
 * - 实体归属：Folia 在拥有该实体的区域线程执行；普通 Bukkit 在主线程执行。
 * - 位置归属：Folia 在拥有该位置的区域线程执行；普通 Bukkit 在主线程执行。
 *
 * 降级语义：平台不提供 [PlatformScheduler] 服务（目前仅 Bukkit 提供）时，
 * 退回 [submit] 普通调度——这些平台本就无区域概念，语义自洽，行为与现状一致。
 *
 * 非 Folia（旧 Bukkit）行为保证不变：普通 Bukkit 后端的 region/entity 调度本就
 * 落在主线程，与旧 [submit] 的语义一致。
 */

/** [PlatformExecutor.PlatformTask] 的简单 lambda 包装实现（接口无法直接实例化）。 */
private class SimplePlatformTask(private val onCancel: () -> Unit) : PlatformExecutor.PlatformTask {
    override fun cancel() = onCancel()
}

/**
 * 自取消任务句柄。
 *
 * 调度回调可能早于 [PlatformScheduler.Scope.schedule] 返回就在别的线程触发，
 * 因此不能依赖「先拿到返回值再写引用」的时序假设。句柄先交给回调，调度结果返回后
 * 经 [attach] 补上真正的底层任务；若attach前已被取消，则在 attach 时补取消。
 * 这与旧 [submit] 的语义一致：用户在回调里取消自己等价于外部取消。
 */
private class SelfCancellingTask : PlatformExecutor.PlatformTask {

    private val lock = Any()
    private var delegate: PlatformScheduler.Task? = null
    private var cancelled = false

    fun attach(task: PlatformScheduler.Task) {
        var cancelNow = false
        synchronized(lock) {
            if (cancelled) {
                cancelNow = true
            } else {
                delegate = task
            }
        }
        if (cancelNow) {
            task.cancel()
        }
    }

    override fun cancel() {
        val task: PlatformScheduler.Task?
        synchronized(lock) {
            if (cancelled) return
            cancelled = true
            task = delegate
        }
        task?.cancel()
    }
}

/** 平台是否提供归属调度服务（目前仅 Bukkit 提供）。 */
private fun ownedScheduler(): PlatformScheduler? = schedulerService

/**
 * 经归属作用域调度任务，返回外部取消句柄，且用户回调收到的句柄可安全自取消。
 */
private fun scheduleOwned(
    scope: PlatformScheduler.Scope,
    delay: Long,
    period: Long,
    executor: PlatformExecutor.PlatformTask.() -> Unit,
): PlatformExecutor.PlatformTask {
    val self = SelfCancellingTask()
    val handle = scope.schedule(delay.coerceAtLeast(0), period.coerceAtLeast(0), Runnable {
        executor(self)
    })
    self.attach(handle)
    return self
}

/**
 * 在实体归属线程执行一个任务。
 *
 * @param entity 跨平台实体引用（通常传 [ProxyCommandSender] 或其 [ProxyCommandSender.origin]）
 * @param onRetired 实体在任务执行前退役（死亡、移除、卸载）时的回调；为 null 时不感知退役
 * @param executor 任务体，在实体归属线程执行
 * @return 取消句柄
 */
@JvmOverloads
fun submitEntityOwned(
    entity: ProxyCommandSender,
    delay: Long = 0,
    period: Long = 0,
    onRetired: (() -> Unit)? = null,
    executor: PlatformExecutor.PlatformTask.() -> Unit,
): PlatformExecutor.PlatformTask {
    return submitEntityOwned(entity.origin, delay, period, onRetired, executor)
}

/**
 * [submitEntityOwned] 的原生实体变体，直接接受平台原生实体对象。
 *
 * 实体类型不被当前平台识别（[PlatformScheduler.targetOf] 抛出异常）时，
 * 降级为普通 [submit] 调度而不是失败——跨平台调用方无需关心平台差异。
 */
@JvmOverloads
fun submitEntityOwned(
    entity: Any,
    delay: Long = 0,
    period: Long = 0,
    onRetired: (() -> Unit)? = null,
    executor: PlatformExecutor.PlatformTask.() -> Unit,
): PlatformExecutor.PlatformTask {
    val scheduler = ownedScheduler()
    if (scheduler != null) {
        val target = runCatching { scheduler.targetOf(entity) }.getOrNull()
        if (target != null) {
            val retired = onRetired?.let { callback -> Runnable { callback() } }
            val scope = scheduler.entity(target, retired)
            return scheduleOwned(scope, delay, period, executor)
        }
    }
    // 降级：平台无调度服务或实体不可包装时，退回普通调度（行为与旧 submit 一致）
    return submit(now = false, async = false, delay = delay, period = period, executor = executor)
}

/**
 * 在位置归属线程执行一个任务。
 *
 * 位置没有退役概念，任务一旦投递必定执行（除非主动取消）。
 *
 * @param location 跨平台位置（世界名 + 坐标）
 * @param executor 任务体，在位置归属线程执行
 * @return 取消句柄
 */
@JvmOverloads
fun submitLocationOwned(
    location: Location,
    delay: Long = 0,
    period: Long = 0,
    executor: PlatformExecutor.PlatformTask.() -> Unit,
): PlatformExecutor.PlatformTask {
    val scheduler = ownedScheduler()
    if (scheduler != null) {
        val scope = runCatching { scheduler.region(location) }.getOrNull()
        if (scope != null) {
            return scheduleOwned(scope, delay, period, executor)
        }
    }
    return submit(now = false, async = false, delay = delay, period = period, executor = executor)
}

// ----------------------------------------
// future 型归属执行：投递到归属线程执行并返回 CompletableFuture
// ----------------------------------------

/**
 * 在实体归属线程执行 [action] 并返回其结果的 [CompletableFuture]。
 *
 * 适用于需要拿到执行结果或接入 `CompletableFuture` 链（thenCompose 等）的场景——
 * 调用方不阻塞线程，而是由归属线程执行完毕后回填 future。实体在任务执行前退役时，
 * future 以 [IllegalStateException] 完成（语义对齐 Folia 的 EntityRetiredException，
 * 跨平台层不引用平台具体异常类型）。
 *
 * 降级（无调度服务或实体不可包装）：退回 [submit] 普通调度执行并回填 future。
 */
fun <T> supplyEntityOwned(entity: ProxyCommandSender, action: () -> T): CompletableFuture<T> {
    return supplyEntityOwned(entity.origin, action)
}

/** [supplyEntityOwned] 的原生实体变体。 */
fun <T> supplyEntityOwned(entity: Any, action: () -> T): CompletableFuture<T> {
    val future = CompletableFuture<T>()
    val scheduler = ownedScheduler()
    val target = scheduler?.let { runCatching { it.targetOf(entity) }.getOrNull() }
    if (scheduler != null && target != null) {
        // 实体退役：future 以异常完成而非悬挂，调用方得以感知。
        val onRetired = Runnable {
            future.completeExceptionally(IllegalStateException("实体在归属任务执行前已退役，无法完成归属执行"))
        }
        scheduler.entity(target, onRetired).schedule(0, 0, Runnable {
            future.completeWith(action)
        })
    } else {
        submit(now = false, async = false) {
            future.completeWith(action)
        }
    }
    return future
}

/**
 * 在位置归属线程执行 [action] 并返回其结果的 [CompletableFuture]。
 *
 * 语义同 [supplyEntityOwned]；位置没有退役概念，任务一旦投递必定执行。
 */
fun <T> supplyLocationOwned(location: Location, action: () -> T): CompletableFuture<T> {
    val future = CompletableFuture<T>()
    val scheduler = ownedScheduler()
    val scope = scheduler?.let { runCatching { it.region(location) }.getOrNull() }
    if (scope != null) {
        scope.schedule(0, 0, Runnable {
            future.completeWith(action)
        })
    } else {
        submit(now = false, async = false) {
            future.completeWith(action)
        }
    }
    return future
}

/** 执行 [action] 并把结果或异常回填到 [CompletableFuture]。 */
private fun <T> CompletableFuture<T>.completeWith(action: () -> T) {
    try {
        complete(action())
    } catch (throwable: Throwable) {
        completeExceptionally(throwable)
    }
}
