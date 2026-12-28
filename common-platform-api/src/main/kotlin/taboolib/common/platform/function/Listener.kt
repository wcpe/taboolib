package taboolib.common.platform.function

import taboolib.common.TabooLibContext
import taboolib.common.event.InternalEventBus
import taboolib.common.platform.PlatformFactory
import taboolib.common.platform.event.EventPriority
import taboolib.common.platform.event.PostOrder
import taboolib.common.platform.event.ProxyListener
import taboolib.common.platform.service.PlatformListener
import java.io.Closeable
import java.util.concurrent.CopyOnWriteArraySet

/**
 * 判定一个类是否在当前插件内被监听
 */
fun Class<*>.isListened(): Boolean {
    return listenEvents.contains(this) || InternalEventBus.isListening(this)
}

/**
 * 注册一个 Bukkit/Nukkit 监听器
 *
 * 回调在注册时捕获当前插件上下文：事件由服务端在任意线程触发时，
 * 经绑定恢复到注册方插件的上下文，共享框架模式下框架 API 不会解析错插件。
 * 该包装是透明的，不改变回调的执行时序与异常行为。
 *
 * @param event 事件
 * @param priority 优先级
 * @param ignoreCancelled 是否忽略取消事件
 * @param func 事件处理函数
 * @return 监听器
 */
fun <T> registerBukkitListener(
    event: Class<T>,
    priority: EventPriority = EventPriority.NORMAL,
    ignoreCancelled: Boolean = true,
    func: Closeable.(T) -> Unit,
): ProxyListener {
    listenEvents += event
    val closeableListener = CloseableListener()
    val contextualFunc = func.captureContext()
    return PlatformFactory.getService<PlatformListener>().registerListener(event, priority, ignoreCancelled) { contextualFunc(closeableListener, it) }.also {
        closeableListener.proxyListener = it
    }
}

/**
 * 注册一个 BungeeCord 监听器
 *
 * 上下文传播语义同 [registerBukkitListener]。
 *
 * @param event 事件
 * @param level 优先级
 * @param ignoreCancelled 是否忽略取消事件
 * @param func 事件处理函数
 * @return 监听器
 */
fun <T> registerBungeeListener(
    event: Class<T>,
    level: Int = 0,
    ignoreCancelled: Boolean = false,
    func: Closeable.(T) -> Unit,
): ProxyListener {
    listenEvents += event
    val closeableListener = CloseableListener()
    val contextualFunc = func.captureContext()
    return PlatformFactory.getService<PlatformListener>().registerListener(event, level, ignoreCancelled) { contextualFunc(closeableListener, it) }.also {
        closeableListener.proxyListener = it
    }
}

/**
 * 注册一个 AfyBroker 监听器
 *
 * 上下文传播语义同 [registerBukkitListener]。
 *
 * @param event 事件
 * @param level 优先级
 * @param ignoreCancelled 是否忽略取消事件
 * @param func 事件处理函数
 * @return 监听器
 */
fun <T> registerAfyBrokerListener(
    event: Class<T>,
    level: Int = 0,
    ignoreCancelled: Boolean = false,
    func: Closeable.(T) -> Unit,
): ProxyListener {
    listenEvents += event
    val closeableListener = CloseableListener()
    val contextualFunc = func.captureContext()
    return PlatformFactory.getService<PlatformListener>().registerListener(event, level, ignoreCancelled) { contextualFunc(closeableListener, it) }.also {
        closeableListener.proxyListener = it
    }
}

/**
 * 注册一个 Velocity 监听器
 *
 * 上下文传播语义同 [registerBukkitListener]。
 *
 * @param event 事件
 * @param postOrder 优先级
 * @param func 事件处理函数
 * @return 监听器
 */
fun <T> registerVelocityListener(
    event: Class<T>,
    postOrder: PostOrder = PostOrder.NORMAL,
    func: Closeable.(T) -> Unit,
): ProxyListener {
    listenEvents += event
    val closeableListener = CloseableListener()
    val contextualFunc = func.captureContext()
    return PlatformFactory.getService<PlatformListener>().registerListener(event, postOrder) { contextualFunc(closeableListener, it) }.also {
        closeableListener.proxyListener = it
    }
}

/**
 * 注销一个监听器
 */
fun unregisterListener(proxyListener: ProxyListener) {
    PlatformFactory.getService<PlatformListener>().unregisterListener(proxyListener)
}

/**
 * 当前插件正在监听的事件。
 *
 * 按插件上下文隔离存放（共享框架模式下进程级集合会让 [isListened]
 * 分不清是哪个插件在监听）；键固定，不入公开 API。
 */
private val listenEvents: CopyOnWriteArraySet<Class<*>>
    get() {
        val extensions = TabooLibContext.current().extensions
        @Suppress("UNCHECKED_CAST")
        return extensions.getOrPut("taboolib.listenEvents") { CopyOnWriteArraySet<Class<*>>() } as CopyOnWriteArraySet<Class<*>>
    }

/**
 * 带接收者的事件回调包装：捕获注册时的插件上下文，事件触发时经绑定恢复。
 */
private fun <T> (Closeable.(T) -> Unit).captureContext(): Closeable.(T) -> Unit {
    val captured = TabooLibContext.current()
    return { event ->
        val prev = TabooLibContext.bind(captured)
        try {
            this@captureContext.invoke(this, event)
        } finally {
            TabooLibContext.unbind(prev)
        }
    }
}

/**
 * 监听器包装类型
 */
private class CloseableListener : Closeable {

    var proxyListener: ProxyListener? = null

    override fun close() {
        unregisterListener(proxyListener ?: error("close untimely"))
    }
}
