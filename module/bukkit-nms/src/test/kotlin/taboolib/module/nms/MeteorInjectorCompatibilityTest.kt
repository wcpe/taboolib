package taboolib.module.nms

import org.bukkit.Server
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.server.ServerLoadEvent
import org.bukkit.plugin.EventExecutor
import org.bukkit.plugin.Plugin
import org.bukkit.plugin.PluginManager
import org.bukkit.plugin.RegisteredListener
import org.bukkit.scheduler.BukkitScheduler
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy

class MeteorInjectorCompatibilityTest {

    private val loader = MeteorInjectorEventSupport::class.java.classLoader
    private val tasks = mutableListOf<Runnable>()
    private lateinit var registration: RegisteredListener
    private var scans = 0

    private inline fun <reified T> proxy(crossinline call: (String, Array<out Any?>) -> Any?): T {
        return Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args ->
            call(method.name, args ?: emptyArray())
        } as T
    }

    private fun plugin(accessor: String, service: Any): Plugin {
        val server = proxy<Server> { method, _ ->
            assertEquals(accessor, method)
            service
        }
        return proxy { method, _ ->
            assertEquals("getServer", method)
            server
        }
    }

    private fun installLegacy(): MeteorInjectorEventSupport {
        val legacy = object : ClassLoader(loader) {
            override fun loadClass(name: String, resolve: Boolean): Class<*> {
                if (name == "org.bukkit.event.server.ServerLoadEvent") {
                    throw ClassNotFoundException(name)
                }
                return super.loadClass(name, resolve)
            }
        }
        lateinit var owner: Plugin
        val scheduler = proxy<BukkitScheduler> { method, args ->
            assertEquals("runTask", method)
            assertSame(owner, args[0])
            tasks += args[1] as Runnable
            null
        }
        owner = plugin("getScheduler", scheduler)
        return MeteorInjectorEventSupport(legacy, owner) { scans++ }
    }

    private fun installModern(): MeteorInjectorEventSupport {
        lateinit var owner: Plugin
        val manager = proxy<PluginManager> { method, args ->
            assertEquals("registerEvent", method)
            assertSame(ServerLoadEvent::class.java, args[0])
            assertEquals(EventPriority.MONITOR, args[2])
            assertSame(owner, args[4])
            assertFalse(::registration.isInitialized)
            registration = RegisteredListener(args[1] as Listener, args[3] as EventExecutor, args[2] as EventPriority, owner, false)
            ServerLoadEvent.getHandlerList().register(registration)
            null
        }
        owner = plugin("getPluginManager", manager)
        return MeteorInjectorEventSupport(loader, owner) { scans++ }
    }

    @AfterEach
    fun cleanup() {
        if (::registration.isInitialized) {
            ServerLoadEvent.getHandlerList().unregister(registration)
        }
    }

    @Test
    fun `旧版缺少加载事件时只在下一刻同步补扫一次`() {
        installLegacy().use {
            assertEquals(0, scans)
            val nextTick = tasks.single()
            nextTick.run()
            assertEquals(1, scans)
            nextTick.run()
            assertEquals(1, scans)
        }
    }

    @Test
    fun `旧版在下一刻之前关闭时已排队的补扫失效`() {
        installLegacy().close()
        tasks.single().run()
        assertEquals(0, scans)
    }

    @Test
    fun `新版以监视优先级监听加载事件并在补扫后注销`() {
        installModern().use {
            val event = ServerLoadEvent(ServerLoadEvent.LoadType.STARTUP)
            assertTrue(registration in event.handlers.registeredListeners)
            assertEquals(0, scans)
            registration.callEvent(event)
            assertFalse(registration in event.handlers.registeredListeners)
            assertEquals(1, scans)
            registration.callEvent(event)
            assertEquals(1, scans)
        }
    }

    @Test
    fun `新版在事件前关闭时注销监听且迟到的回调失效`() {
        installModern().close()
        val event = ServerLoadEvent(ServerLoadEvent.LoadType.STARTUP)
        assertFalse(registration in event.handlers.registeredListeners)
        registration.callEvent(event)
        assertEquals(0, scans)
    }
}
