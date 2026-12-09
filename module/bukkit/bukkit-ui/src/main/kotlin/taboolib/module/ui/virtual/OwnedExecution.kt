package taboolib.module.ui.virtual

import org.bukkit.Bukkit
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException

/**
 * 等待归属执行结果，并把同步 API 原本会直接抛出的异常原因还原给调用方。
 */
internal fun <T> CompletableFuture<T>.joinPreservingCause(): T {
    if (Bukkit.isPrimaryThread() && !isDone) {
        error("同步虚拟背包操作不能跨 Folia 区域等待；请在玩家实体归属线程或非 tick 线程调用")
    }
    return try {
        join()
    } catch (exception: CompletionException) {
        when (val cause = exception.cause) {
            is RuntimeException -> throw cause
            is Error -> throw cause
            else -> throw exception
        }
    }
}
