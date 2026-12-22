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
 * 内联快速路径：无延时无周期（delay/period 均不大于 0）且当前线程已经拥有目标时，
 * 任务在当前线程**同步直执、不投递**——这是归属执行的语义所允许的（任务确实在归属
 * 线程上执行），也是旧 `runSync` 主线程直执行为的延续。若已经拥有目标仍排队投递，
 * 归属线程再同步等待执行结果时会构成「队列里的任务等待自己」的死锁。
 * 实体在 Folia 上已退役时不属于任何区域，归属判断返回 false，自然落入投递路径
 * 触发退休回调，退役语义不受影响。delay 或 period 大于 0 时必须调度，永不内联。
 *
 * 降级语义：平台不提供 [PlatformScheduler] 服务（目前仅 Bukkit 提供）时，
 * 退回 [submit] 普通调度——这些平台本就无区域概念，语义自洽，行为与现状一致。
 *
 * 非 Folia（旧 Bukkit）行为保证不变：普通 Bukkit 后端一切归属主线程——主线程上
 * 直执（与旧 `runSync` 一致），其余线程投递到主线程队列。
 *
 * 实现结构：公共入口只负责服务解析（薄壳），内联/投递/降级的决策逻辑在
 * 显式传参的 internal core 函数中——与 BukkitEntityTarget 相同的可测试性分层，
 * 使决策逻辑脱离平台服务初始化单独测试。
 */

/**
 * [PlatformExecutor.PlatformTask] 的简单 lambda 包装实现（接口无法直接实例化）。
 *
 * 内联快速路径使用：任务已同步执行完毕，取消语义为空操作，句柄仅为满足返回值契约
 * 与供用户回调自取消（同样无效果）。
 */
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
 * 保守的归属判断：判断过程本身出错（世界未加载、适配器异常等）时按「不拥有」处理，
 * 落入投递路径——投递永远安全，内联必须在确凿拥有时才发生。
 */
private fun ownedByCurrentThread(check: () -> Boolean): Boolean {
    return runCatching(check).getOrDefault(false)
}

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
 * 归属任务的降级提交通道：调度服务缺失或目标不可包装时，退回普通调度。
 * 生产实现即 [submit]；测试中注入记录型实现以观察降级行为。
 */
internal typealias OwnedFallbackSubmit =
    (delay: Long, period: Long, executor: PlatformExecutor.PlatformTask.() -> Unit) -> PlatformExecutor.PlatformTask

/** future 型归属执行的降级通道：把任务体交给普通调度执行（无延时参数，立即排队）。 */
internal typealias OwnedFallbackRun = (body: () -> Unit) -> Unit

/**
 * 实体归属执行的决策核心：内联、投递与降级全部逻辑在此，服务解析由调用方负责。
 *
 * @param scheduler 平台归属调度服务，为 null 时直接降级
 * @param fallback 降级提交通道（普通调度）
 */
internal fun submitEntityOwnedCore(
    scheduler: PlatformScheduler?,
    entity: Any,
    delay: Long,
    period: Long,
    onRetired: (() -> Unit)?,
    executor: PlatformExecutor.PlatformTask.() -> Unit,
    fallback: OwnedFallbackSubmit,
): PlatformExecutor.PlatformTask {
    // 捕获提交时的插件上下文：任务体与退役回调在归属线程/回调线程执行时经绑定恢复。
    // 包装是透明的：内联直执路径上嵌套绑定同一上下文后 finally 恢复，不改变时序语义。
    val contextualExecutor = executor.withContext()
    val contextualRetired = onRetired?.withContext()
    if (scheduler != null) {
        val target = runCatching { scheduler.targetOf(entity) }.getOrNull()
        if (target != null) {
            // 内联快速路径：无延时无周期且当前线程已拥有该实体时同步直执。
            // 直执的异常传播给调用方——与旧 runSync 主线程直执的语义一致。
            // 实体退役（Folia 上不属于任何区域）时归属判断为 false，落入投递路径触发退休回调。
            if (delay <= 0 && period <= 0 && ownedByCurrentThread { scheduler.isOwnedByCurrentThread(target) }) {
                val task = SimplePlatformTask { }
                contextualExecutor(task)
                return task
            }
            val retired = contextualRetired?.let { callback -> Runnable { callback() } }
            val scope = scheduler.entity(target, retired)
            return scheduleOwned(scope, delay, period, contextualExecutor)
        }
    }
    // 降级：平台无调度服务或实体不可包装时，退回普通调度（行为与旧 submit 一致）
    return fallback(delay, period, contextualExecutor)
}

/**
 * 位置归属执行的决策核心，语义同 [submitEntityOwnedCore]。
 */
internal fun submitLocationOwnedCore(
    scheduler: PlatformScheduler?,
    location: Location,
    delay: Long,
    period: Long,
    executor: PlatformExecutor.PlatformTask.() -> Unit,
    fallback: OwnedFallbackSubmit,
): PlatformExecutor.PlatformTask {
    // 捕获提交时的插件上下文，语义同实体变体
    val contextualExecutor = executor.withContext()
    if (scheduler != null) {
        // 内联快速路径先于作用域创建判断：已在归属线程时无需为投递建作用域，
        // 直执语义与实体变体一致（异常传播给调用方）。
        if (delay <= 0 && period <= 0 && ownedByCurrentThread { scheduler.isOwnedByCurrentThread(location) }) {
            val task = SimplePlatformTask { }
            contextualExecutor(task)
            return task
        }
        val scope = runCatching { scheduler.region(location) }.getOrNull()
        if (scope != null) {
            return scheduleOwned(scope, delay, period, contextualExecutor)
        }
    }
    return fallback(delay, period, contextualExecutor)
}

/**
 * 实体归属 supply 的决策核心，语义同 [submitEntityOwnedCore]。
 *
 * 内联路径同步执行并就地回填 future：调用方随后 join/get 时任务必然已完成——
 * 若已拥有仍排队投递，归属线程等待自己队列里的任务会构成死锁（kether 写操作回归的成因）。
 */
internal fun <T> supplyEntityOwnedCore(
    scheduler: PlatformScheduler?,
    entity: Any,
    action: () -> T,
    fallback: OwnedFallbackRun,
): CompletableFuture<T> {
    val future = CompletableFuture<T>()
    // 捕获提交时的插件上下文：动作在归属线程执行时经绑定恢复
    val contextualAction = action.withContext()
    val target = scheduler?.let { runCatching { it.targetOf(entity) }.getOrNull() }
    if (scheduler != null && target != null) {
        if (ownedByCurrentThread { scheduler.isOwnedByCurrentThread(target) }) {
            future.completeWith(contextualAction)
            return future
        }
        // 实体退役：future 以异常完成而非悬挂，调用方得以感知。
        val onRetired = Runnable {
            future.completeExceptionally(IllegalStateException("实体在归属任务执行前已退役，无法完成归属执行"))
        }
        scheduler.entity(target, onRetired).schedule(0, 0, Runnable {
            future.completeWith(contextualAction)
        })
    } else {
        fallback {
            future.completeWith(contextualAction)
        }
    }
    return future
}

/**
 * 位置归属 supply 的决策核心，语义同 [supplyEntityOwnedCore]；位置没有退役概念。
 */
internal fun <T> supplyLocationOwnedCore(
    scheduler: PlatformScheduler?,
    location: Location,
    action: () -> T,
    fallback: OwnedFallbackRun,
): CompletableFuture<T> {
    val future = CompletableFuture<T>()
    // 捕获提交时的插件上下文，语义同实体变体
    val contextualAction = action.withContext()
    if (scheduler != null) {
        // 内联快速路径先于作用域创建判断，语义同实体变体。
        if (ownedByCurrentThread { scheduler.isOwnedByCurrentThread(location) }) {
            future.completeWith(contextualAction)
            return future
        }
        val scope = runCatching { scheduler.region(location) }.getOrNull()
        if (scope != null) {
            scope.schedule(0, 0, Runnable {
                future.completeWith(contextualAction)
            })
            return future
        }
    }
    fallback {
        future.completeWith(contextualAction)
    }
    return future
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
    return submitEntityOwnedCore(ownedScheduler(), entity, delay, period, onRetired, executor) { d, p, task ->
        submit(now = false, async = false, delay = d, period = p, executor = task)
    }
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
    return submitLocationOwnedCore(ownedScheduler(), location, delay, period, executor) { d, p, task ->
        submit(now = false, async = false, delay = d, period = p, executor = task)
    }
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
    return supplyEntityOwnedCore(ownedScheduler(), entity, action) { body ->
        submit(now = false, async = false) { body() }
    }
}

/**
 * 在位置归属线程执行 [action] 并返回其结果的 [CompletableFuture]。
 *
 * 语义同 [supplyEntityOwned]；位置没有退役概念，任务一旦投递必定执行。
 */
fun <T> supplyLocationOwned(location: Location, action: () -> T): CompletableFuture<T> {
    return supplyLocationOwnedCore(ownedScheduler(), location, action) { body ->
        submit(now = false, async = false) { body() }
    }
}

/** 执行 [action] 并把结果或异常回填到 [CompletableFuture]。 */
private fun <T> CompletableFuture<T>.completeWith(action: () -> T) {
    try {
        complete(action())
    } catch (throwable: Throwable) {
        completeExceptionally(throwable)
    }
}
