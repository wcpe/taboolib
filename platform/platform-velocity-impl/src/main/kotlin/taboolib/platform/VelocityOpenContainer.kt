package taboolib.platform

import com.velocitypowered.api.plugin.PluginContainer
import taboolib.common.Inject
import taboolib.common.OpenContainer
import taboolib.common.SharedOpenContainer
import taboolib.common.platform.Awake
import taboolib.common.platform.Platform
import taboolib.common.platform.PlatformSide
import taboolib.common.platform.function.pluginId
import taboolib.common.platform.service.PlatformOpenContainer
import taboolib.common.util.orNull
import taboolib.platform.type.VelocityContainer
import java.util.concurrent.ConcurrentHashMap

/**
 * TabooLib
 * taboolib.platform.VelocityOpenContainer
 *
 * @author sky
 * @since 2021/6/14 11:10 下午
 */
@Awake
@Inject
@PlatformSide(Platform.VELOCITY)
class VelocityOpenContainer : PlatformOpenContainer {

    val pluginContainer = ConcurrentHashMap<String, OpenContainer>()

    override fun getOpenContainers(): List<OpenContainer> {
        return VelocityPlugin.getInstance().server.pluginManager.plugins
            .filter { it.description.id != pluginId }
            .mapNotNull { container(it) }
            .filter { it.isValid }
    }

    override fun getOpenContainer(name: String): OpenContainer? {
        return VelocityPlugin.getInstance().server.pluginManager.getPlugin(name).orNull()?.let { container(it) }
    }

    private fun container(plugin: PluginContainer): OpenContainer? {
        val name = plugin.description.id
        val owner = plugin.instance.orNull() ?: return null
        // 共享消费者的入口由构建插件生成，按父类身份识别。独立包仍通过原有容器回调。
        if (owner is VelocityPlugin) return SharedOpenContainer(name, owner)
        if (!owner.javaClass.name.endsWith("platform.VelocityPlugin")) return null
        return pluginContainer.computeIfAbsent(name) { VelocityContainer(plugin) }
    }
}
