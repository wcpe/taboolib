package taboolib.platform.bukkit

import org.bukkit.plugin.Plugin
import org.bukkit.plugin.RegisteredServiceProvider
import org.bukkit.plugin.ServicePriority
import org.bukkit.plugin.ServicesManager
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class ExchangeRegistrationTest {

    @Test
    fun `首个插件退出后共享数据继续可用且最后一份登记能释放`() {
        val services = Services()
        val first = Exchanges.Registration(services)
        first.values["mapping"] = "共享数据"
        val second = Exchanges.Registration(services)
        assertSame(first.values, second.values)
        val original = services.entries.first().plugin
        first.close()
        assertNotSame(original, services.entries.single().plugin)
        val third = Exchanges.Registration(services)
        assertSame(second.values, third.values)
        assertEquals("共享数据", third.values["mapping"])
        second.close()
        third.close()
        assertTrue(services.entries.isEmpty())
    }

    @Test
    fun `新旧插件以任意顺序登记语言缓存都能读取自身的格式`() {
        for (legacyFirst in listOf(true, false)) {
            val services = Services()
            val first = Exchanges.Registration(services)
            val second = Exchanges.Registration(services)
            val file = java.io.File("zh_cn.json")
            val parsed = java.util.Properties()
            val legacy = { first.values["minecraft_language"] = listOf(listOf("zh_cn", file, parsed)) }
            val current = { second.values[Exchanges.MINECRAFT_LANGUAGE_SOURCES] = mapOf("zh_cn" to file) }
            if (legacyFirst) legacy() else current()
            if (legacyFirst) current() else legacy()
            val rows = first.values.getValue(Exchanges.MINECRAFT_LANGUAGE) as List<*>
            assertSame(parsed, (rows.single() as List<*>)[2])
            assertEquals(mapOf("zh_cn" to file), second.values[Exchanges.MINECRAFT_LANGUAGE_SOURCES])
            first.close()
            second.close()
        }
    }

    private class Services : ServicesManager {
        val entries = mutableListOf<RegisteredServiceProvider<*>>()

        override fun <T : Any> register(type: Class<T>, service: T, plugin: Plugin, priority: ServicePriority) {
            entries += RegisteredServiceProvider(type, service, priority, plugin)
        }

        override fun unregisterAll(plugin: Plugin) {
            entries.removeIf { it.plugin === plugin }
        }

        @Suppress("UNCHECKED_CAST")
        override fun <T : Any> getRegistrations(type: Class<T>) =
            entries.filter { it.service == type } as Collection<RegisteredServiceProvider<T>>

        override fun unregister(type: Class<*>, service: Any) = error("不能按共享数据取消登记")
        override fun unregister(service: Any) = error("不能按共享数据取消登记")
        override fun <T : Any> load(type: Class<T>): T? = error("不会调用")
        override fun <T : Any> getRegistration(type: Class<T>): RegisteredServiceProvider<T>? = error("不会调用")
        override fun getRegistrations(plugin: Plugin) = entries.filter { it.plugin == plugin }
        override fun getKnownServices(): Collection<Class<*>> = error("不会调用")
        override fun <T : Any> isProvidedFor(type: Class<T>) = error("不会调用")
    }
}
