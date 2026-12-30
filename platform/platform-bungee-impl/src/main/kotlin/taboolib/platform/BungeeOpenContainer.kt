package taboolib.platform

import net.md_5.bungee.BungeeCord
import net.md_5.bungee.api.plugin.Plugin
import taboolib.common.Inject
import taboolib.common.OpenContainer
import taboolib.common.SharedOpenContainer
import taboolib.common.platform.Awake
import taboolib.common.platform.Platform
import taboolib.common.platform.PlatformSide
import taboolib.common.platform.function.pluginId
import taboolib.common.platform.service.PlatformOpenContainer
import taboolib.platform.type.BungeeContainer
import java.util.concurrent.ConcurrentHashMap

/**
 * TabooLib
 * taboolib.platform.BungeeOpenContainer
 *
 * @author CziSKY
 * @since 2021/6/21 14:28
 */
@Awake
@Inject
@PlatformSide(Platform.BUNGEE)
class BungeeOpenContainer : PlatformOpenContainer {

    val pluginContainer = ConcurrentHashMap<String, OpenContainer>()

    override fun getOpenContainers(): List<OpenContainer> {
        return BungeeCord.getInstance().pluginManager.plugins
            .filter { it.description.name != pluginId }
            .mapNotNull { container(it) }
            .filter { it.isValid }
    }

    override fun getOpenContainer(name: String): OpenContainer? {
        return BungeeCord.getInstance().pluginManager.getPlugin(name)?.let { container(it) }
    }

    private fun container(plugin: Plugin): OpenContainer? {
        val name = plugin.description.name
        // 共享消费者的入口由构建插件生成，按父类身份识别。独立包仍通过原有容器回调。
        if (plugin is BungeePlugin) return SharedOpenContainer(name, plugin)
        if (!plugin.javaClass.name.endsWith("platform.BungeePlugin")) return null
        return pluginContainer.computeIfAbsent(name) { BungeeContainer(plugin) }
    }
}
