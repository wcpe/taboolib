package taboolib.platform

import org.bukkit.Bukkit
import taboolib.common.Inject
import taboolib.common.OpenContainer
import taboolib.common.platform.Awake
import taboolib.common.platform.Platform
import taboolib.common.platform.PlatformSide
import taboolib.common.platform.function.pluginId
import taboolib.common.platform.service.PlatformOpenContainer
import taboolib.platform.type.BukkitContainer
import java.util.concurrent.ConcurrentHashMap

/**
 * TabooLib
 * taboolib.platform.BukkitIO
 *
 * @author sky
 * @since 2021/6/14 11:10 下午
 */
@Awake
@Inject
@PlatformSide(Platform.BUKKIT)
class BukkitOpenContainer : PlatformOpenContainer {

    val pluginContainer = ConcurrentHashMap<String, OpenContainer>()

    // 瘦插件的入口类由构建插件生成，旧版只认识形如 *.platform.BukkitPlugin 的容器。
    // 以类身份确认提供者，避免独立打包的插件误用同名插件的回调入口。
    override val localContainerName: String
        get() = if (Folia.isFolia) {
            (Bukkit.getPluginManager().getPlugin("TabooLib") as? BukkitPlugin)?.name ?: pluginId
        } else pluginId

    override fun getOpenContainers(): List<OpenContainer> {
        val candidates = if (Folia.isFolia) {
            Bukkit.getPluginManager().plugins.filter { it is BukkitPlugin || it.javaClass.name.endsWith("platform.BukkitPlugin") }
        } else {
            Bukkit.getPluginManager().plugins.filter { it.javaClass.name.endsWith("platform.BukkitPlugin") }
        }
        return candidates.filter { it.name != pluginId }.mapNotNull {
            pluginContainer.computeIfAbsent(it.name) { _ -> BukkitContainer(it) }
        }.filter {
            it.isValid
        }
    }

    override fun getOpenContainer(name: String): OpenContainer? {
        if (pluginContainer.containsKey(name)) {
            return pluginContainer[name]
        }
        val plugin = Bukkit.getPluginManager().getPlugin(name)
        if (plugin != null && (if (Folia.isFolia) plugin is BukkitPlugin || plugin.javaClass.name.endsWith("platform.BukkitPlugin") else plugin.javaClass.name.endsWith("platform.BukkitPlugin"))) {
            val container = BukkitContainer(plugin)
            pluginContainer[name] = container
            return container
        }
        return null
    }
}