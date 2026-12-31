package taboolib.platform.bukkit

import org.bukkit.Bukkit
import org.bukkit.Server
import org.bukkit.command.Command
import org.bukkit.command.CommandSender
import org.bukkit.configuration.file.FileConfiguration
import org.bukkit.generator.BiomeProvider
import org.bukkit.generator.ChunkGenerator
import org.bukkit.plugin.Plugin
import org.bukkit.plugin.PluginDescriptionFile
import org.bukkit.plugin.PluginLoader
import org.bukkit.plugin.ServicePriority
import org.bukkit.plugin.ServicesManager
import taboolib.common.TabooLibContext
import java.io.File
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.logging.Logger

/**
 * 借助 BukkitServicesManager 注册一个全局的 ConcurrentHashMap 用于存储数据
 * 用于解决不同插件之间的数据交换问题，例如 A 加载的映射文件，B 插件无需重复加载
 */
@Suppress("UNCHECKED_CAST")
object Exchanges {

    // 旧版语言缓存每行含名称、源文件、解析容器。保留旧键供仍使用三列格式的插件使用。
    const val MINECRAFT_LANGUAGE = "minecraft_language"

    // 只共享名称和源文件，禁止覆盖仍由旧插件读取的三列缓存。
    const val MINECRAFT_LANGUAGE_SOURCES = "minecraft_language_sources_v2"

    // 新版按需加载成员，旧版需要完整列表。使用独立映射键，避免混版插件共用就绪标记。
    // Spigot 映射表
    const val MAPPING_SPIGOT = "mapping_spigot#v2"

    // Paper 映射表
    const val MAPPING_PAPER = "mapping_paper#v2"

    private val map: MutableMap<String, Any>
        get() = TabooLibContext.current().resource(Registration::class.java) {
            Registration(Bukkit.getServicesManager())
        }.values

    /** 每个上下文用独立身份登记同一份数据，首个插件卸载时其它登记仍然有效。 */
    internal class Registration(private val services: ServicesManager) : AutoCloseable {
        private val owner = object : Plugin by ExchangePlugin {}
        val values = synchronized(services) {
            val previous = services.getRegistrations(ConcurrentHashMap::class.java).find { it.plugin.name == owner.name }
            val shared = previous?.provider as? ConcurrentHashMap<String, Any> ?: ConcurrentHashMap()
            services.register(ConcurrentHashMap::class.java, shared, owner, ServicePriority.Low)
            shared
        }

        override fun close() {
            services.unregisterAll(owner)
        }
    }

    /**
     * 是否存在数据
     */
    operator fun contains(key: String): Boolean {
        return map.containsKey(key)
    }

    /**
     * 读取数据
     */
    operator fun <T> get(key: String): T {
        return map[key] as T
    }

    /**
     * 读取数据，如果不存在则写入默认值
     */
    fun <T> getOrPut(key: String, defaultValue: () -> T): T {
        return map.getOrPut(key) { defaultValue()!! } as T
    }

    /**
     * 写入数据
     */
    operator fun set(key: String, value: Any?) {
        if (value != null) {
            map[key] = value
        } else {
            map.remove(key)
        }
    }

    /**
     * 获取容器
     */
    operator fun invoke(): MutableMap<String, Any> {
        return map
    }

    // region ExchangePlugin
    object ExchangePlugin : Plugin {

        override fun onTabComplete(p0: CommandSender, p1: Command, p2: String, p3: Array<out String>?): MutableList<String>? {
            error("Unsupported operation")
        }

        override fun onCommand(p0: CommandSender, p1: Command, p2: String, p3: Array<out String>?): Boolean {
            error("Unsupported operation")
        }

        override fun getDataFolder(): File {
            error("Unsupported operation")
        }

        override fun getDescription(): PluginDescriptionFile {
            error("Unsupported operation")
        }

        override fun getConfig(): FileConfiguration {
            error("Unsupported operation")
        }

        override fun getResource(p0: String): InputStream? {
            error("Unsupported operation")
        }

        override fun saveConfig() {
        }

        override fun saveDefaultConfig() {
        }

        override fun saveResource(p0: String, p1: Boolean) {
        }

        override fun reloadConfig() {
        }

        override fun getPluginLoader(): PluginLoader {
            error("Unsupported operation")
        }

        override fun getServer(): Server {
            error("Unsupported operation")
        }

        override fun isEnabled(): Boolean {
            error("Unsupported operation")
        }

        override fun onDisable() {
        }

        override fun onLoad() {
        }

        override fun onEnable() {
        }

        override fun isNaggable(): Boolean {
            error("Unsupported operation")
        }

        override fun setNaggable(p0: Boolean) {
        }

        override fun getDefaultWorldGenerator(p0: String, p1: String?): ChunkGenerator? {
            error("Unsupported operation")
        }

        override fun getDefaultBiomeProvider(p0: String, p1: String?): BiomeProvider? {
            error("Unsupported operation")
        }

        override fun getLogger(): Logger {
            error("Unsupported operation")
        }

        override fun getName(): String {
            return "TabooLibExchange/v1"
        }
    }
    // endregion
}