package taboolib.module.ui.virtual

import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException

/**
 * 等待归属执行结果，并把同步 API 原本会直接抛出的异常原因还原给调用方。
 */
internal fun <T> CompletableFuture<T>.joinPreservingCause(): T {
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
