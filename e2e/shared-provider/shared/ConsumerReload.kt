package suite.@suffix@

import org.bukkit.Bukkit
import org.bukkit.plugin.Plugin
import taboolib.common.TabooLibContext

/**
 * 仅供 1.20.1 无人测试服的显式重载场景。宿主停用插件后仍占用名称，没有单插件卸载接口。
 * 在验证框架已自行注销上下文后，只摘除宿主内这个测试插件的登记，保留框架和其他插件。
 */
internal fun detachDisabledBeta(previous: TabooLibContext) {
    val target = previous.owner as Plugin
    val manager = Bukkit.getPluginManager()
    check(java.lang.Boolean.getBoolean("shared.test.reload") && Bukkit.getBukkitVersion().startsWith("1.20.1-"))
    check(target.name == "SharedBeta" && !target.isEnabled && manager.getPlugin(target.name) === target)
    check(TabooLibContext.findByOwner(target) == null)
    fun Any.field(name: String) = javaClass.getDeclaredField(name).apply { isAccessible = true }.get(this)
    val paper = Class.forName("io.papermc.paper.plugin.manager.PaperPluginManagerImpl")
        .getMethod("getInstance").invoke(null)
    val instances = paper.field("instanceManager")
    val plugins = instances.field("plugins") as MutableList<*>
    val names = instances.field("lookupNames") as MutableMap<*, *>
    val dependencies = instances.field("dependencyTree")
    val meta = Class.forName("io.papermc.paper.plugin.configuration.PluginMeta")
    check(plugins.count { it === target } == 1 && names.values.any { it === target })
    dependencies.javaClass.getMethod("remove", meta).invoke(dependencies, target.pluginMeta)
    plugins.removeIf { it === target }
    names.values.removeIf { it === target }
    check(manager.getPlugin(target.name) == null && manager.plugins.none { it === target })
}
