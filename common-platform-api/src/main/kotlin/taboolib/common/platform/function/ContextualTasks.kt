package taboolib.common.platform.function

import taboolib.common.TabooLibContext
import taboolib.common.platform.service.PlatformExecutor
import java.util.concurrent.Callable
import java.util.concurrent.CompletableFuture
import java.util.function.Function

/**
 * 跨线程回调的「当前插件上下文」传播工具。
 *
 * 共享框架模式（多个插件共用同一份 `taboolib.*` 类）下，框架的静态 API 经
 * [TabooLibContext.current] 解析到「当前插件」的上下文；其解析依赖线程绑定或调用栈推断。
 * 任务一旦被调度到别的线程执行，提交时的绑定就丢失了，而执行栈上未必有可归因的业务类
 * （框架内部任务、经模块化 lambda 间接调用的场景），因此需要在提交点捕获上下文、
 * 在执行点恢复。
 *
 * 本组扩展把「捕获-恢复」包装成透明的装饰：非共享模式下绑定/恢复的是同一个上下文，
 * 时序与语义完全不变；内联直执路径（now = true、归属执行的快速路径）上包装同样透明——
 * 嵌套绑定同一上下文后 finally 恢复，效果与未包装一致。
 */

/**
 * 捕获当前插件上下文，返回包装后的 [Runnable]：执行时绑定捕获的上下文，
 * 结束后（含异常）经 finally 恢复之前的绑定。
 */
fun Runnable.withContext(): Runnable {
    val captured = TabooLibContext.current()
    return Runnable {
        val prev = TabooLibContext.bind(captured)
        try {
            run()
        } finally {
            TabooLibContext.unbind(prev)
        }
    }
}

/** [withContext] 的 [Callable] 变体，语义相同。 */
fun <T> Callable<T>.withContext(): Callable<T> {
    val captured = TabooLibContext.current()
    return Callable {
        val prev = TabooLibContext.bind(captured)
        try {
            call()
        } finally {
            TabooLibContext.unbind(prev)
        }
    }
}

/**
 * [withContext] 的调度器任务体变体：捕获提交时的插件上下文，
 * 任务在目标线程执行时恢复绑定。
 *
 * 带接收者的函数类型与单参函数类型在 JVM 上同为 `Function1`，
 * 需要 [JvmName] 区分签名；Kotlin 侧调用不受影响。
 */
@JvmName("withContextPlatformTask")
fun (PlatformExecutor.PlatformTask.() -> Unit).withContext(): PlatformExecutor.PlatformTask.() -> Unit {
    val captured = TabooLibContext.current()
    return {
        val prev = TabooLibContext.bind(captured)
        try {
            this@withContext.invoke(this)
        } finally {
            TabooLibContext.unbind(prev)
        }
    }
}

/** [withContext] 的无参函数变体（supply 型归属执行等场景使用）。 */
fun <T> (() -> T).withContext(): () -> T {
    val captured = TabooLibContext.current()
    return {
        val prev = TabooLibContext.bind(captured)
        try {
            this@withContext()
        } finally {
            TabooLibContext.unbind(prev)
        }
    }
}

/** [withContext] 的单参函数变体（事件回调等场景使用）。 */
fun <T> ((T) -> Unit).withContext(): (T) -> Unit {
    val captured = TabooLibContext.current()
    return { event ->
        val prev = TabooLibContext.bind(captured)
        try {
            this@withContext(event)
        } finally {
            TabooLibContext.unbind(prev)
        }
    }
}

/** [withContext] 的双参函数变体（Hytale ECS 事件回调使用）。 */
fun <A, B> ((A, B) -> Unit).withContext(): (A, B) -> Unit {
    val captured = TabooLibContext.current()
    return { a, b ->
        val prev = TabooLibContext.bind(captured)
        try {
            this@withContext(a, b)
        } finally {
            TabooLibContext.unbind(prev)
        }
    }
}

/**
 * [withContext] 的 Hytale 异步事件链变体。
 *
 * 只绑定异步链的入口帧；链内后续的 [CompletableFuture] 阶段在何种线程恢复
 * 由用户自己控制，不在本包装的保障范围内。
 */
fun <T> Function<CompletableFuture<T>, CompletableFuture<T>>.withContext(): Function<CompletableFuture<T>, CompletableFuture<T>> {
    val captured = TabooLibContext.current()
    return Function { future ->
        val prev = TabooLibContext.bind(captured)
        try {
            apply(future)
        } finally {
            TabooLibContext.unbind(prev)
        }
    }
}
