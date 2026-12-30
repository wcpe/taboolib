package fixture.taboolib.common

import org.bukkit.plugin.Plugin
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import taboolib.common.OpenContainer
import taboolib.common.OpenResult
import taboolib.platform.Folia
import taboolib.platform.type.BukkitContainer
import java.io.Serializable
import java.lang.reflect.Proxy
import java.net.URLClassLoader

/** 独立插件的入口类和开放接口都位于重定位后的包内。 */
class IndependentPlugin(delegate: Plugin) : Plugin by delegate

object OpenAPI {

    @JvmStatic
    fun call(name: String, args: Array<Any>): OpenResult {
        check(name == "kether_remove_action")
        check((args[0] as Array<*>).single() == "seq" && args[1] == "kether")
        return OpenResult.successful(OpenAPI::class.java.classLoader)
    }
}

class FoliaContainerTest {

    @Test
    @DisplayName("Folia 撤销注册时，独立插件的同名回调须由目标加载器解析并接受协变数组")
    fun dispatchesCovariantArrayToIndependentPlugin() {
        val delegate = Proxy.newProxyInstance(Plugin::class.java.classLoader, arrayOf(Plugin::class.java)) { _, _, _ ->
            error("解析回调无需访问插件状态")
        } as Plugin
        val previous = Folia.isFolia
        try {
            Folia.isFolia = true
            val location = javaClass.protectionDomain.codeSource.location
            // 两个加载器都有同名 API，独立包只从自己的类路径取入口和回调。
            val loader = object : URLClassLoader(arrayOf(location), javaClass.classLoader) {
                override fun loadClass(name: String, resolve: Boolean): Class<*> {
                    if (name == IndependentPlugin::class.java.name || name == OpenAPI::class.java.name) {
                        return findLoadedClass(name) ?: findClass(name)
                    }
                    return super.loadClass(name, resolve)
                }
            }
            val container: OpenContainer = loader.use {
                val entry = it.loadClass(IndependentPlugin::class.java.name)
                val plugin = entry.getConstructor(Plugin::class.java).newInstance(delegate) as Plugin
                BukkitContainer(plugin).also { target -> assertTrue(target.isValid) }
            }
            // 停服时独立插件可能已关闭，回调不能再借用提供者的加载器或依赖重扫类文件。
            val args = arrayOf<Serializable>(arrayOf("seq"), "kether")
            val result = container.call("kether_remove_action", args)
            assertTrue(result.isSuccessful)
            assertSame(loader, result.value)
        } finally {
            Folia.isFolia = previous
        }
    }
}
