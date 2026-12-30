package taboolib.platform

import net.afyer.afybroker.server.Broker
import net.afyer.afybroker.server.plugin.Plugin
import taboolib.common.Inject
import taboolib.common.OpenContainer
import taboolib.common.SharedOpenContainer
import taboolib.common.platform.Awake
import taboolib.common.platform.Platform
import taboolib.common.platform.PlatformSide
import taboolib.common.platform.function.pluginId
import taboolib.common.platform.service.PlatformOpenContainer
import taboolib.platform.type.AfyBrokerContainer
import java.util.concurrent.ConcurrentHashMap

/**
 * TabooLib
 * taboolib.platform.AfyBrokerOpenContainer
 *
 * @author CziSKY
 * @since 2021/6/21 14:28
 */
@Awake
@Inject
@PlatformSide(Platform.AFYBROKER)
class AfyBrokerOpenContainer : PlatformOpenContainer {

    val pluginContainer = ConcurrentHashMap<String, OpenContainer>()

    override fun getOpenContainers(): List<OpenContainer> {
        return Broker.getPluginManager().plugins
            .filter { it.description.name != pluginId }
            .mapNotNull { container(it) }
            .filter { it.isValid }
    }

    override fun getOpenContainer(name: String): OpenContainer? {
        return Broker.getPluginManager().getPlugin(name)?.let { container(it) }
    }

    private fun container(plugin: Plugin): OpenContainer? {
        val name = plugin.description.name
        // 共享消费者的入口由构建插件生成，按父类身份识别。独立包仍通过原有容器回调。
        if (plugin is AfyBrokerPlugin) return SharedOpenContainer(name, plugin)
        if (!plugin.javaClass.name.endsWith("platform.AfyBrokerPlugin")) return null
        return pluginContainer.computeIfAbsent(name) { AfyBrokerContainer(plugin) }
    }
}
