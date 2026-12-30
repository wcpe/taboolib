package taboolib.expansion

import kotlinx.coroutines.*
import kotlinx.coroutines.future.future
import taboolib.common.TabooLibContext
import taboolib.common.platform.function.submit
import taboolib.expansion.DispatcherType.ASYNC
import taboolib.expansion.DispatcherType.SYNC
import taboolib.expansion.DurationType.MILLIS
import taboolib.expansion.DurationType.MINECRAFT_TICK
import java.util.concurrent.CompletableFuture
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

enum class DispatcherType {

    SYNC, ASYNC
}

enum class DurationType {

    MINECRAFT_TICK, MILLIS
}

object SyncDispatcher : CoroutineDispatcher() {

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        dispatchChain(context, block, false)
    }
}

object AsyncDispatcher : CoroutineDispatcher() {

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        dispatchChain(context, block, true)
    }
}

/** 协程延迟后由计时线程重新派发，此时已没有可供推断插件归属的业务调用栈。 */
private class ChainScope(val owner: TabooLibContext) :
    AbstractCoroutineContextElement(Key), ThreadContextElement<TabooLibContext?>, AutoCloseable {

    companion object Key : CoroutineContext.Key<ChainScope>

    val job = SupervisorJob()

    override fun updateThreadContext(context: CoroutineContext) = TabooLibContext.bind(owner)

    override fun restoreThreadContext(context: CoroutineContext, oldState: TabooLibContext?) {
        TabooLibContext.unbind(oldState)
    }

    override fun close() {
        job.cancel()
    }
}

private fun dispatchChain(context: CoroutineContext, block: Runnable, async: Boolean) {
    val scope = context[ChainScope]
    if (scope == null) {
        submit(async = async) { block.run() }
        return
    }
    val previous = TabooLibContext.bind(scope.owner)
    try {
        // 停用时平台已拒绝新任务，仅执行取消后的协程收尾。
        if (scope.job.isCancelled) block.run() else submit(async = async) { block.run() }
    } finally {
        TabooLibContext.unbind(previous)
    }
}

open class Chain<R>(val chain: suspend Chain<R>.() -> R) {

    suspend fun <T> async(block: () -> T): T {
        return withContext(AsyncDispatcher) {
            block()
        }
    }

    suspend fun <T> sync(block: () -> T): T {
        return withContext(SyncDispatcher) {
            block()
        }
    }

    suspend fun wait(value: Long, type: DurationType) {
        withContext(AsyncDispatcher) {
            when (type) {
                // 50ms = 1 tick in Minecraft
                MINECRAFT_TICK -> delay(value * 50)
                MILLIS -> delay(value)
            }
        }
    }

    suspend fun <T> sync(period: Long, now: Boolean = false, delay: Long = 0L, block: Cancellable.() -> T): T {
        return withContext(SyncDispatcher) {
            SynchronousRepeatChain(block, period, now, delay).execute()
        }
    }

    suspend fun <T> async(period: Long, now: Boolean = false, delay: Long = 0L, block: Cancellable.() -> T): T {
        return withContext(AsyncDispatcher) {
            AsynchronousRepeatChain(block, period, now, delay).execute()
        }
    }

    fun run(type: DispatcherType): CompletableFuture<R> {
        val owner = TabooLibContext.current()
        if (owner.isSharedConsumer) {
            val scope = owner.resource(ChainScope::class.java) { ChainScope(owner) }
            val dispatcher = if (type == SYNC) SyncDispatcher else AsyncDispatcher
            return CoroutineScope(scope.job + dispatcher + scope).future { chain(this@Chain) }
        }
        val future = CompletableFuture<R>()
        when (type) {
            SYNC -> CoroutineScope(SyncDispatcher).launch { future.complete(chain(this@Chain)) }
            ASYNC -> CoroutineScope(AsyncDispatcher).launch { future.complete(chain(this@Chain)) }
        }
        return future
    }
}

fun <R> chain(type: DispatcherType = ASYNC, block: suspend Chain<R>.() -> R): CompletableFuture<R> {
    return Chain(block).run(type)
}

fun <R> submitChain(type: DispatcherType = ASYNC, block: suspend Chain<R>.() -> R): CompletableFuture<R> {
    return Chain(block).run(type)
}
