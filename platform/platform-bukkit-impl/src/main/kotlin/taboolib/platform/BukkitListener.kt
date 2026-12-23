package taboolib.platform

import org.bukkit.Bukkit
import org.bukkit.event.Event
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.plugin.EventExecutor
import taboolib.common.Inject
import taboolib.common.platform.Awake
import taboolib.common.platform.Platform
import taboolib.common.platform.PlatformSide
import taboolib.common.platform.event.EventPriority
import taboolib.common.platform.event.ProxyListener
import taboolib.common.platform.service.PlatformListener
import java.util.concurrent.CopyOnWriteArraySet

/**
 * TabooLib
 * taboolib.platform.BukkitAdapter
 *
 * @author sky
 * @since 2021/6/17 12:22 上午
 */
@Awake
@Inject
@PlatformSide(Platform.BUKKIT)
class BukkitListener : PlatformListener {

    val plugin: BukkitPlugin
        get() = BukkitPlugin.getInstance()

    @Suppress("UNCHECKED_CAST")
    override fun <T> registerListener(event: Class<T>, priority: EventPriority, ignoreCancelled: Boolean, func: (T) -> Unit): ProxyListener {
        // 类型检查
        if (Event::class.java.isAssignableFrom(event)) {
            // 捕获注册时的插件上下文：事件在服务端事件线程上回调，线程本身没有上下文绑定，
            // 共享框架模式下不随监听器携带的话，回调内的 TabooLib 门面会串到别的插件。
            // 注意捕获必须发生在注册点（此时线程绑定着注册方插件的上下文），而不是回调点。
            val captured = taboolib.common.TabooLibContext.current()
            val listener = BukkitListener(event) { evt ->
                val prev = taboolib.common.TabooLibContext.bind(captured)
                try {
                    func(evt as T)
                } finally {
                    taboolib.common.TabooLibContext.unbind(prev)
                }
            }
            val bukkitPriority = org.bukkit.event.EventPriority.values()[priority.ordinal]
            Bukkit.getPluginManager().registerEvent(event as Class<Event>, listener, bukkitPriority, listener, plugin, ignoreCancelled)
            return listener
        }
        error("Unsupported event type: ${event.name}")
    }

    override fun unregisterListener(proxyListener: ProxyListener) {
        HandlerList.unregisterAll(proxyListener as Listener)
    }

    class BukkitListener(private val clazz: Class<*>, val consumer: (Any) -> Unit) : Listener, EventExecutor, ProxyListener {

        val ignored = CopyOnWriteArraySet<Class<*>>()

        override fun execute(listener: Listener, event: Event) {
            if (ignored.contains(event.javaClass)) {
                return
            }
            if (clazz.isAssignableFrom(event.javaClass)) {
                consumer(event)
            } else {
                ignored += event.javaClass
            }
        }
    }
}