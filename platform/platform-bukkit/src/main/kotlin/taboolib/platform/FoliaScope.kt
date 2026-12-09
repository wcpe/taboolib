package taboolib.platform

import io.papermc.paper.threadedregions.scheduler.ScheduledTask
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.entity.Entity
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicReference

/**
 * 实体在任务执行前退役（死亡、移除、卸载），归属作用域永远不会再执行该任务。
 * 同步等待方收到本异常而不是永久悬挂。
 */
class EntityRetiredException(entity: Entity) :
    IllegalStateException("实体在归属任务执行前已退役：type=${entity.type} uuid=${entity.uniqueId}")

/**
 * sync 语义的归属作用域执行——Folia 与旧 Bukkit 双平台统一抽象。
 *
 * 语义约定：「作用域」= 一块世界状态的所有权边界。Folia 下是区域线程（实体/位置归属
 * 的区域，全局状态归属全局区域）；旧 Bukkit 下一切归属主线程。本组函数保证整段
 * action 在归属线程上一次性执行完毕，调用方拿到的是 action 的真实返回值或异常——
 * 与旧时代主线程独占下的 sync 业务代码语义完全一致，区别只是「独占范围」从全服
 * 收窄到作用域。
 *
 * 与逐调用透明代理的本质区别：迁移单位是一整个业务操作而不是一次 API 调用，
 * action 内部对世界状态的多次访问保持原子一致（执行期间作用域内无并发写入），
 * 因此存量 sync 代码按操作粒度搬进 action 即可，不需要逐行改造。
 *
 * 死锁与超时：sync 等待是跨线程阻塞，若归属线程正反向等待调用方线程则构成循环
 * 等待。为此同步变体带超时保护（系统属性 taboolib.folia.syncTimeoutMillis，默认
 * 30000 毫秒），超时抛出带定位信息的 IllegalStateException 而不是永久悬挂；
 * 能用协程的调用方应优先使用 withXxxScope 挂起变体——挂起不占用线程，从根本上
 * 消除大部分死锁面。
 *
 * 实现约束：本文件位于 platform-bukkit 主源集，org.bukkit.Bukkit / Entity 被
 * ink.ptms.core 旧版遮蔽，Folia 专有方法一律经 FoliaAdapter 接口调用（直调实现
 * 在 folia 源码集），本文件自身不出现任何反射。
 */

// ----------------------------------------
// 超时配置
// ----------------------------------------

private val syncTimeoutMillis: Long =
    System.getProperty("taboolib.folia.syncTimeoutMillis")?.toLongOrNull()?.takeIf { it > 0 } ?: 30_000L

// ----------------------------------------
// 全局线程身份捕获
// ----------------------------------------

/**
 * 全局作用域重入标记：经本件投递的全局任务执行期间置位。
 *
 * Folia 的 isGlobalTickThread 按「当前正在处理的 tick 任务是否为全局 tick 任务」
 * 判定（不是线程身份），因此在全局 tick 上下文中是可靠的。本件在此基础上再叠加
 * 本标记覆盖投递链路：complete 触发的 whenComplete/thenApply 同步延续回调即便
 * 发生在任务收尾、tick 任务上下文交接的边界，语义上也仍处于全局作用域。
 */
private val inGlobalScope = ThreadLocal<Boolean>()

/** 当前是否处于可直执全局操作的上下文（旧 Bukkit 主线程，或经本件投递的全局任务内）。 */
private fun isInGlobalScope(): Boolean {
    if (!Folia.isFolia) {
        return Bukkit.isPrimaryThread()
    }
    if (inGlobalScope.get() == true) {
        return true
    }
    // isGlobalTickThread 校验的是当前 ticking task 是否为全局 tick 任务，
    // 与工作线程池复用无关：全局 tick 任务内调用 callGlobal 直接内联，
    // 否则会再投递一个下一 tick 的任务并阻塞当前全局线程直到超时。
    return foliaAdapterOrThrow().isGlobalTickThread()
}

// ----------------------------------------
// 可撤销归属任务（超时不留挂起操作的语义）
// ----------------------------------------

/** 归属任务生命周期状态，仲裁「任务开始执行」与「调用方放弃等待」之间的竞争。 */
private enum class OwnedScopeState {

    /** 已入队，尚未开始执行。 */
    PENDING,

    /** 已开始执行（不可回滚）。 */
    RUNNING,

    /** 在执行前被撤销（任务体保证不会运行）。 */
    CANCELLED,
}

/**
 * 带撤销钩子的归属作用域 future。
 *
 * 语义与 SyncExecutor 一致：同步等待超时/中断时，若任务尚未开始执行，
 * 撤销后操作保证不会发生——不允许「调用方收到失败、任务却照常生效」。
 * 公开 API 仍返回 CompletableFuture 类型，撤销能力经内部类型恢复。
 */
private class OwnedScopeFuture<T>(
    private val state: AtomicReference<OwnedScopeState>,
    private val cancelHook: () -> Unit,
) : CompletableFuture<T>() {

    override fun cancel(mayInterruptIfRunning: Boolean): Boolean {
        state.compareAndSet(OwnedScopeState.PENDING, OwnedScopeState.CANCELLED)
        val result = super.cancel(mayInterruptIfRunning)
        if (result) {
            runCatching { cancelHook() }
        }
        return result
    }
}

/** 任务体开场白：只有抢占到「开始执行」才运行，否则丢弃本任务。 */
private fun tryBegin(state: AtomicReference<OwnedScopeState>): Boolean {
    return state.compareAndSet(OwnedScopeState.PENDING, OwnedScopeState.RUNNING)
}

/** 同步等待路径的撤销入口：仅内部类型具备撤销语义。 */
private fun CompletableFuture<*>.revokeOwnedScope() {
    if (this is OwnedScopeFuture<*>) {
        cancel(true)
    }
}

/** 在置位全局作用域标记的前提下执行任务。 */
private fun <T> withinGlobalScopeMarker(action: () -> T): T {
    inGlobalScope.set(true)
    try {
        return action()
    } finally {
        inGlobalScope.remove()
    }
}

// ----------------------------------------
// 归属判断（公共 API）
// ----------------------------------------

/** 当前线程是否拥有该位置所属区域。非 Folia 环境下主线程拥有一切，其余线程均不拥有。 */
fun isOwnedByCurrentRegion(location: Location): Boolean {
    if (!Folia.isFolia) {
        return Bukkit.isPrimaryThread()
    }
    return foliaAdapterOrThrow().isOwnedByCurrentRegion(location)
}

/** 当前线程是否拥有该实体所属区域。非 Folia 环境下主线程拥有一切，其余线程均不拥有。 */
fun isOwnedByCurrentRegion(entity: Entity): Boolean {
    if (!Folia.isFolia) {
        return Bukkit.isPrimaryThread()
    }
    return foliaAdapterOrThrow().isOwnedByCurrentRegion(entity)
}

// ----------------------------------------
// 同步作用域执行
// ----------------------------------------

/**
 * 在实体归属作用域同步执行整段 action 并返回其结果。
 *
 * 已在归属线程时直接执行；否则投递到实体调度器并阻塞等待。实体在任务执行前退役时
 * 抛出 EntityRetiredException。跨线程阻塞带超时保护，超时抛出带定位信息的
 * IllegalStateException。
 */
fun <T> callAtEntity(entity: Entity, action: () -> T): T {
    if (isOwnedByCurrentRegion(entity)) {
        return action()
    }
    return submitAtEntity(entity, action).awaitSync("实体 ${entity.type}/${entity.uniqueId}")
}

/**
 * 在位置归属作用域同步执行整段 action 并返回其结果。
 *
 * 语义与异常口径同 callAtEntity；位置没有退役概念，任务一旦投递必定执行。
 */
fun <T> callAtLocation(location: Location, action: () -> T): T {
    if (isOwnedByCurrentRegion(location)) {
        return action()
    }
    return submitAtLocation(location, action).awaitSync("位置 ${location.world?.name}(${location.blockX},${location.blockY},${location.blockZ})")
}

/**
 * 在全局作用域同步执行整段 action 并返回其结果。
 *
 * 全局作用域拥有不属于任何区域的状态（玩家列表、计分板、插件间共享注册表等）。
 * Folia 下投递到全局区域线程；旧 Bukkit 下归属主线程，与位置/实体一致。
 */
fun <T> callGlobal(action: () -> T): T {
    if (isInGlobalScope()) {
        return action()
    }
    return submitGlobal(action).awaitSync("全局作用域")
}

// ----------------------------------------
// 异步作用域执行（返回 CompletableFuture，不阻塞调用方）
// ----------------------------------------

/** 投递到实体归属作用域执行，立即返回 CompletableFuture。实体退役时 future 以 EntityRetiredException 完成。 */
fun <T> submitAtEntity(entity: Entity, action: () -> T): CompletableFuture<T> {
    if (isOwnedByCurrentRegion(entity)) {
        return completedWith(action)
    }
    val state = AtomicReference(OwnedScopeState.PENDING)
    var cancelHook: () -> Unit = { }
    val future = OwnedScopeFuture<T>(state) { cancelHook() }
    if (!Folia.isFolia) {
        runOnMainThread {
            if (tryBegin(state)) {
                future.completeWith(action)
            }
        }
        return future
    }
    val adapter = foliaAdapterOrThrow()
    val plugin = BukkitPlugin.getInstance()
    if (!plugin.isEnabled) {
        future.completeExceptionally(IllegalStateException("插件已禁用，拒绝投递实体归属任务"))
        return future
    }
    // run 返回 null 表示实体在投递时已退役——两个回调都不会再执行，
    // 若不就地补全异常，future 与协程等待方会悬挂到超时。
    // 使用 run 而非 execute：run 返回 ScheduledTask 句柄，
    // 同步等待超时时才能真正撤销尚未开始的任务（execute 无句柄可撤销）。
    val handle: ScheduledTask? = adapter.entityScheduler(entity).run(plugin, {
        if (tryBegin(state)) {
            future.completeWith(action)
        }
    }, Runnable {
        if (tryBegin(state)) {
            future.completeExceptionally(EntityRetiredException(entity))
        }
    })
    if (handle == null) {
        future.completeExceptionally(EntityRetiredException(entity))
    } else {
        cancelHook = { handle.cancel() }
    }
    return future
}

/** 投递到位置归属作用域执行，立即返回 CompletableFuture。 */
fun <T> submitAtLocation(location: Location, action: () -> T): CompletableFuture<T> {
    if (isOwnedByCurrentRegion(location)) {
        return completedWith(action)
    }
    val state = AtomicReference(OwnedScopeState.PENDING)
    var cancelHook: () -> Unit = { }
    val future = OwnedScopeFuture<T>(state) { cancelHook() }
    if (!Folia.isFolia) {
        runOnMainThread {
            if (tryBegin(state)) {
                future.completeWith(action)
            }
        }
        return future
    }
    if (location.world == null) {
        future.completeExceptionally(IllegalStateException("位置缺少世界引用，无法确定归属区域"))
        return future
    }
    val plugin = BukkitPlugin.getInstance()
    if (!plugin.isEnabled) {
        future.completeExceptionally(IllegalStateException("插件已禁用，拒绝投递位置归属任务"))
        return future
    }
    val adapter = foliaAdapterOrThrow()
    val handle: ScheduledTask = adapter.regionScheduler().run(plugin, location) {
        if (tryBegin(state)) {
            future.completeWith(action)
        }
    }
    cancelHook = { handle.cancel() }
    return future
}

/** 投递到全局作用域执行，立即返回 CompletableFuture。 */
fun <T> submitGlobal(action: () -> T): CompletableFuture<T> {
    if (!Folia.isFolia) {
        if (Bukkit.isPrimaryThread()) {
            return completedWith(action)
        }
        val state = AtomicReference(OwnedScopeState.PENDING)
        val future = OwnedScopeFuture<T>(state) { }
        runOnMainThread {
            if (tryBegin(state)) {
                future.completeWith(action)
            }
        }
        return future
    }
    // 已在全局作用域时内联执行（与 submitAtEntity/submitAtLocation 的已归属内联语义一致）。
    // 否则嵌套 submitGlobal 会把任务投回当前所在的全局调度器——
    // 等待方若在全局线程内阻塞等待，队列里的任务永远等不到执行机会。
    if (isInGlobalScope()) {
        return completedWith(action)
    }
    val state = AtomicReference(OwnedScopeState.PENDING)
    var cancelHook: () -> Unit = { }
    val future = OwnedScopeFuture<T>(state) { cancelHook() }
    val plugin = BukkitPlugin.getInstance()
    if (!plugin.isEnabled) {
        future.completeExceptionally(IllegalStateException("插件已禁用，拒绝投递全局归属任务"))
        return future
    }
    val adapter = foliaAdapterOrThrow()
    val handle: ScheduledTask = adapter.globalRegionScheduler().run(plugin) {
        // 标记必须覆盖 complete 本身：whenComplete/thenApply 等同步延续回调就在
        // 全局线程上就地触发，它们语义上仍处于全局执行上下文——若标记已清，
        // 回调里的 callGlobal 会把任务投回当前全局调度器并阻塞它直到超时。
        withinGlobalScopeMarker {
            if (tryBegin(state)) {
                future.completeWith(action)
            }
        }
    }
    cancelHook = { handle.cancel() }
    return future
}

// ----------------------------------------
// 协程挂起变体——不占用调用方线程，消除死锁面
// ----------------------------------------

/**
 * 挂起直到 action 在实体归属作用域执行完毕并返回其结果。
 *
 * 与 callAtEntity 的语义相同，但等待方式是协程挂起而非线程阻塞：
 * 调用方线程立即释放，不存在跨线程循环等待，是 sync 语义的无死锁形态。
 */
suspend fun <T> withEntityScope(entity: Entity, action: () -> T): T {
    if (isOwnedByCurrentRegion(entity)) {
        return action()
    }
    return submitAtEntity(entity, action).awaitSuspending()
}

/** 挂起直到 action 在位置归属作用域执行完毕，语义见 withEntityScope。 */
suspend fun <T> withLocationScope(location: Location, action: () -> T): T {
    if (isOwnedByCurrentRegion(location)) {
        return action()
    }
    return submitAtLocation(location, action).awaitSuspending()
}

/** 挂起直到 action 在全局作用域执行完毕，语义见 withEntityScope。 */
suspend fun <T> withGlobalScope(action: () -> T): T {
    if (isInGlobalScope()) {
        return action()
    }
    return submitGlobal(action).awaitSuspending()
}

// ----------------------------------------
// 内部实现
// ----------------------------------------

private fun foliaAdapterOrThrow(): FoliaAdapter {
    return FoliaExecutor.adapter()
        ?: throw IllegalStateException(
            "Folia 适配器未就绪：当前不是 Folia 环境却走了归属调度路径，或适配器初始化失败",
            FoliaExecutor.adapterError(),
        )
}

/** 旧 Bukkit 路径：投递到主线程执行。runTask 从任何线程调用都安全。 */
private fun runOnMainThread(task: Runnable) {
    Bukkit.getScheduler().runTask(BukkitPlugin.getInstance(), task)
}

private fun <T> completedWith(action: () -> T): CompletableFuture<T> {
    val future = CompletableFuture<T>()
    future.completeWith(action)
    return future
}

internal fun <T> CompletableFuture<T>.completeWith(action: () -> T) {
    try {
        complete(action())
    } catch (throwable: Throwable) {
        completeExceptionally(throwable)
    }
}

/**
 * 同步等待并带超时保护。超时意味着归属线程从未执行本任务——死锁或服务端卡死，
 * 两者都必须响亮失败而不是永久悬挂；异常信息带作用域定位与可调参数提示。
 *
 * 超时/中断时撤销尚未开始执行的任务：等待方已经收到「失败」，任务不能在随后
 * 悄悄生效（SyncExecutor 同款语义）。任务若已开始执行则操作不可回滚，撤销无效，
 * 但任务体本身仍在归属线程内执行完毕，不会破坏所有权模型。
 */
private fun <T> CompletableFuture<T>.awaitSync(scopeDescription: String): T {
    try {
        return get(syncTimeoutMillis, TimeUnit.MILLISECONDS)
    } catch (exception: TimeoutException) {
        // 撤销尚未开始的任务：动作保证不会发生。
        revokeOwnedScope()
        throw IllegalStateException(
            "等待归属作用域执行超时（${syncTimeoutMillis}ms）：$scopeDescription。" +
                "归属线程可能正反向等待当前线程（循环等待死锁）或服务端已卡死；" +
                "能挂起的调用方应改用 withXxxScope 协程变体，超时阈值由系统属性 taboolib.folia.syncTimeoutMillis 调整",
        )
    } catch (exception: InterruptedException) {
        // 中断同样撤销未开始的任务，语义与超时一致。
        revokeOwnedScope()
        Thread.currentThread().interrupt()
        throw RuntimeException("等待归属作用域执行时被中断：$scopeDescription", exception)
    } catch (exception: ExecutionException) {
        throw rethrowCause(exception)
    }
}

private fun rethrowCause(exception: ExecutionException): RuntimeException {
    val cause = exception.cause
    if (cause is RuntimeException) {
        return cause
    }
    if (cause is Error) {
        throw cause
    }
    return RuntimeException(cause)
}

/** 协程挂起等待：注册完成回调后挂起，不占用线程。 */
private suspend fun <T> CompletableFuture<T>.awaitSuspending(): T {
    return kotlinx.coroutines.suspendCancellableCoroutine { continuation ->
        whenComplete { result, throwable ->
            when {
                throwable == null -> continuation.resumeWith(Result.success(result))
                throwable is ExecutionException && throwable.cause != null ->
                    continuation.resumeWith(Result.failure(throwable.cause!!))
                else -> continuation.resumeWith(Result.failure(throwable))
            }
        }
    }
}
