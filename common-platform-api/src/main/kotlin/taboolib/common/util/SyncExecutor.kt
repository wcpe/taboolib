package taboolib.common.util

import taboolib.common.platform.function.isPrimaryThread
import taboolib.common.platform.function.submit
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * [sync] / [runSync] 跨线程等待的超时阈值（毫秒）。
 *
 * 默认 30 秒。可用系统属性 `taboolib.syncExecutor.timeoutMillis` 调整；设为不大于 0 的值无效。
 *
 * 为什么需要超时：这两个函数在「非主线程」调用时会先把任务经 [submit] 投递到
 * 同步调度线程（旧 Bukkit 主线程 / Folia 全局区域线程），再阻塞等待结果。正常情况下
 * 不会死锁——但若同步调度线程被反向阻塞（例如正等待当前线程持有的资源）或服务端卡死，
 * 无超时的 `join` 会永久悬挂。超时把「永久悬挂」变成「响亮失败」，便于定位真正的死锁源，
 * 且只在异常路径触发，不改变正常情况的行为与性能。
 */
private val syncTimeoutMillis: Long =
    System.getProperty("taboolib.syncExecutor.timeoutMillis")?.toLongOrNull()?.takeIf { it > 0 } ?: 30_000L

/**
 * 在异步线程执行一个同步任务，并等待其完成
 *
 * Folia 语义警告：任务在 Folia 全局区域线程执行，该线程**不拥有任何实体/方块/区域数据**，
 * 不得在此访问或修改实体与世界状态（传送、改属性、读写方块等）——这类操作须改用归属执行
 * （`taboolib.common.platform.function.submitEntityOwned`/`submitLocationOwned` 等），
 * 否则违反 Folia 线程模型。此处只适合访问全局状态（如在线玩家名单）或纯内存逻辑。
 *
 * @throws IllegalStateException 如果当前线程为主线程
 * @return 任务返回值
 */
fun <T> sync(func: () -> T): T {
    if (isPrimaryThread) {
        error("Cannot run sync task in main thread.")
    }
    val future = CompletableFuture<T>()
    submit { future.complete(func()) }
    return future.joinWithSyncTimeout()
}

/**
 * 在异步线程执行一个同步任务，并等待其完成
 * 与 [sync] 不同，[runSync] 不会抛出异常，而是直接返回主线程执行
 *
 * Folia 语义警告：与 [sync] 相同，任务在 Folia 全局区域线程执行，**不可访问实体/区域状态**，
 * 实体操作须改用归属执行（`submitEntityOwned`/`submitLocationOwned` 等）。详见 [sync] 文档。
 *
 * @return 任务返回值
 */
fun <T> runSync(func: () -> T): T {
    if (isPrimaryThread) {
        return func()
    }
    val future = CompletableFuture<T>()
    submit { future.complete(func()) }
    return future.joinWithSyncTimeout()
}

/**
 * 带超时地等待任务完成，异常语义与 [CompletableFuture.join] 保持一致。
 *
 * - 超时（[TimeoutException]）：说明同步调度线程从未执行本任务——循环等待死锁或服务端
 *   卡死，两者都必须响亮失败而非永久悬挂，抛出带定位信息的 [IllegalStateException]。
 * - 业务异常（[ExecutionException]）：还原为 [CompletionException] 抛出，与 `join()` 一致。
 */
private fun <T> CompletableFuture<T>.joinWithSyncTimeout(): T {
    return try {
        get(syncTimeoutMillis, TimeUnit.MILLISECONDS)
    } catch (exception: TimeoutException) {
        throw IllegalStateException(
            "等待同步任务执行超时（${syncTimeoutMillis}ms）：同步调度线程可能正反向等待当前线程" +
                "（循环等待死锁）或服务端已卡死；超时阈值由系统属性 taboolib.syncExecutor.timeoutMillis 调整",
        )
    } catch (exception: InterruptedException) {
        Thread.currentThread().interrupt()
        throw RuntimeException("等待同步任务执行时被中断", exception)
    } catch (exception: ExecutionException) {
        throw CompletionException(exception.cause)
    }
}
