package taboolib.platform

import org.bukkit.Bukkit
import org.bukkit.plugin.Plugin
import taboolib.common.Inject
import taboolib.common.LifeCycle
import taboolib.common.OpenContainer
import taboolib.common.SharedOpenContainer
import taboolib.common.TabooLibContext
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

    // 旧版独立包只能发现框架入口。消费者共用该入口发布跨框架回调。
    override val localContainerName: String
        get() = if (TabooLibContext.current().isSharedConsumer) {
            (TabooLibContext.framework().owner as? BukkitPlugin)?.name ?: pluginId
        } else pluginId

    override fun getOpenContainers(): List<OpenContainer> {
        return Bukkit.getPluginManager().plugins
            .filter { it.name != pluginId }
            .mapNotNull { container(it) }
            .filter { it.isValid }
    }

    override fun getOpenContainer(name: String): OpenContainer? {
        return Bukkit.getPluginManager().getPlugin(name)?.let { container(it) }
    }

    private fun container(plugin: Plugin): OpenContainer? {
        // 共享框架内直接绑定目标实例。消费者可能被卸载、重载，不在长期缓存里持有它。
        if (plugin is BukkitPlugin && (TabooLibContext.current().isSharedConsumer || plugin !== TabooLibContext.framework().owner)) {
            if (TabooLibContext.findByOwner(plugin) == null) return null
            return SharedOpenContainer(plugin.name, plugin)
        }
        if (!plugin.javaClass.name.endsWith("platform.BukkitPlugin") && !(Folia.isFolia && plugin is BukkitPlugin)) return null
        if (!TabooLibContext.isSharedFramework()) {
            return pluginContainer.computeIfAbsent(plugin.name) { BukkitContainer(plugin) }
        }
        if (TabooLibContext.framework().currentLifeCycle >= LifeCycle.ACTIVE && !plugin.isEnabled) {
            pluginContainer.remove(plugin.name)
            return null
        }
        // 独立包重新加载后插件名不变，旧实例的 OpenAPI 不能继续使用。
        return pluginContainer.compute(plugin.name) { _, cached ->
            val entry = (cached as? BukkitContainer)?.takeIf { it.plugin === plugin } ?: BukkitContainer(plugin)
            entry.takeIf { it.isValid }
        }
    }
}
