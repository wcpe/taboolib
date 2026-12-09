package taboolib.common.util

import taboolib.common.platform.function.isGlobalThread
import taboolib.common.platform.function.submit
import taboolib.common.platform.service.PlatformExecutor
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicReference

/**
 * [sync] / [runSync] 跨线程等待的超时阈值（毫秒）。
 *
 * 默认 30 秒。可用系统属性 `taboolib.syncExecutor.timeoutMillis` 调整；设为不大于 0 的值无效。
 *
 * 为什么需要超时：这两个函数在非全局调度线程调用时会先把任务经 [submit] 投递到
 * 同步调度线程（旧 Bukkit 主线程 / Folia 全局区域线程），再阻塞等待结果。正常情况下
 * 不会死锁——但若同步调度线程被反向阻塞（例如正等待当前线程持有的资源）或服务端卡死，
 * 无超时的 `join` 会永久悬挂。超时把「永久悬挂」变成「响亮失败」，便于定位真正的死锁源，
 * 且只在异常路径触发，不改变正常情况的行为与性能。
 */
private val syncTimeoutMillis: Long =
    System.getProperty("taboolib.syncExecutor.timeoutMillis")?.toLongOrNull()?.takeIf { it > 0 } ?: 30_000L

/** 同步任务的生命周期状态，用于仲裁「任务开始执行」与「超时/中断撤销」之间的竞争。 */
private enum class SyncSubmitState {

    /** 已入队，尚未开始执行。 */
    PENDING,

    /** 已开始执行（一旦进入此状态，操作不可回滚）。 */
    RUNNING,

    /** 在开始执行前被超时/中断撤销（操作保证不会发生）。 */
    CANCELLED,
}

/**
 * 在异步线程执行一个同步任务，并等待其完成
 *
 * Folia 语义警告：任务在 Folia 全局区域线程执行，该线程**不拥有任何实体/方块/区域数据**，
 * 不得在此访问或修改实体与世界状态（传送、改属性、读写方块等）——这类操作须改用归属执行
 * （`taboolib.common.platform.function.submitEntityOwned`/`submitLocationOwned` 等），
 * 否则违反 Folia 线程模型。此处只适合访问全局状态（如在线玩家名单）或纯内存逻辑。
 *
 * @throws IllegalStateException 如果当前线程为全局调度线程
 * @return 任务返回值
 */
fun <T> sync(func: () -> T): T {
    if (isGlobalThread) {
        error("Cannot run sync task in global thread.")
    }
    return submitSyncAndWait(func)
}

/**
 * 在异步线程执行一个同步任务，并等待其完成
 * 与 [sync] 不同，[runSync] 不会抛出异常，而是在全局调度线程直接执行
 *
 * Folia 语义警告：与 [sync] 相同，任务在 Folia 全局区域线程执行，**不可访问实体/区域状态**，
 * 实体操作须改用归属执行（`submitEntityOwned`/`submitLocationOwned` 等）。详见 [sync] 文档。
 *
 * @return 任务返回值
 */
fun <T> runSync(func: () -> T): T {
    if (isGlobalThread) {
        return func()
    }
    return submitSyncAndWait(func)
}

/**
 * [sync] / [runSync] 共用的提交与等待逻辑。
 *
 * 提交任务到同步调度线程后阻塞等待。关键在于超时/中断时的处理：
 *
 * 若只在等待侧超时返回而放任任务留在队列，同步线程恢复后仍会执行它——调用方已收到「失败」，
 * 操作却照常生效（报失败却改数据）。为避免这种语义矛盾，这里保留取消句柄并用原子的
 * 开始/撤销状态仲裁竞争：
 *
 * - 任务体先以 CAS 把状态从 PENDING 抢占为 RUNNING，抢占失败（已被撤销）则直接跳过——
 *   即便调度器之后再把任务出队也不会执行，从根上消除「任务出队」与「等待结束」的竞争。
 * - 超时/中断时尝试把状态从 PENDING 改为 CANCELLED 并调用取消句柄：成功说明任务尚未开始，
 *   操作保证不会发生（结果明确为「未执行」）；失败说明任务已进入执行，操作不可回滚，
 *   结果未知，如实上报。
 */
private fun <T> submitSyncAndWait(func: () -> T): T {
    val future = CompletableFuture<T>()
    val state = AtomicReference(SyncSubmitState.PENDING)
    val task = submit {
        // 原子抢占「开始执行」：若超时/中断已先把状态改为 CANCELLED，这里抢占失败，
        // 任务体直接跳过 func——即便调度器此时才把任务出队也不会执行。
        if (state.compareAndSet(SyncSubmitState.PENDING, SyncSubmitState.RUNNING)) {
            // 用 try/catch 把 func 的结果或异常都回填 future：若 func 抛异常而 future 未完成，
            // 等待方会一直悬挂直到超时、误判为调度超时而非业务异常。
            try {
                future.complete(func())
            } catch (throwable: Throwable) {
                future.completeExceptionally(throwable)
            }
        }
    }
    return future.joinWithSyncTimeoutAndCleanup(task, state)
}

/**
 * 带超时地等待任务完成，并在超时/中断时撤销尚未开始的任务。异常语义与 [CompletableFuture.join] 保持一致。
 *
 * - 超时（[TimeoutException]）：尝试撤销任务。撤销成功（任务未开始）抛出「操作未执行」的
 *   [IllegalStateException]；撤销失败（任务已开始、不可回滚）抛出「结果未知」的 [IllegalStateException]。
 * - 业务异常（[ExecutionException]）：还原为 [CompletionException] 抛出，与 `join()` 一致。
 */
private fun <T> CompletableFuture<T>.joinWithSyncTimeoutAndCleanup(
    task: PlatformExecutor.PlatformTask,
    state: AtomicReference<SyncSubmitState>,
): T {
    return try {
        get(syncTimeoutMillis, TimeUnit.MILLISECONDS)
    } catch (exception: TimeoutException) {
        throw timeoutFailure(state, task)
    } catch (exception: InterruptedException) {
        // 中断同样要撤销未开始的任务，避免调用方已放弃等待而操作仍悄悄生效。
        cancelIfNotStarted(state, task)
        Thread.currentThread().interrupt()
        throw RuntimeException("等待同步任务执行时被中断", exception)
    } catch (exception: ExecutionException) {
        throw CompletionException(exception.cause)
    }
}

/** 尝试把状态从 PENDING 撤销为 CANCELLED；返回是否成功撤销（即任务尚未开始执行）。无论成败都调用取消句柄清理队列。 */
private fun cancelIfNotStarted(state: AtomicReference<SyncSubmitState>, task: PlatformExecutor.PlatformTask): Boolean {
    val cancelledBeforeStart = state.compareAndSet(SyncSubmitState.PENDING, SyncSubmitState.CANCELLED)
    // 取消句柄用于把仍排在队列里的任务移除（清理）；真正的「不执行」由上面的原子状态保证。
    runCatching { task.cancel() }
    return cancelledBeforeStart
}

/** 超时后的失败异常：区分「已撤销、操作未执行」与「任务已开始、结果未知」。 */
private fun timeoutFailure(state: AtomicReference<SyncSubmitState>, task: PlatformExecutor.PlatformTask): IllegalStateException {
    val cancelledBeforeStart = cancelIfNotStarted(state, task)
    return if (cancelledBeforeStart) {
        IllegalStateException(
            "等待同步任务执行超时（${syncTimeoutMillis}ms）：同步调度线程可能正反向等待当前线程" +
                "（循环等待死锁）或服务端已卡死。任务尚未开始，已撤销，操作未执行；" +
                "超时阈值由系统属性 taboolib.syncExecutor.timeoutMillis 调整",
        )
    } else {
        IllegalStateException(
            "等待同步任务执行超时（${syncTimeoutMillis}ms）：任务已开始执行，操作不可回滚，" +
                "结果未知（可能仍会生效）；超时阈值由系统属性 taboolib.syncExecutor.timeoutMillis 调整",
        )
    }
}
