package taboolib.platform

import org.bukkit.Bukkit
import taboolib.common.Inject
import taboolib.common.io.newFile
import taboolib.common.platform.Awake
import taboolib.common.platform.Platform
import taboolib.common.platform.PlatformSide
import taboolib.common.platform.service.PlatformIO
import java.io.File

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
class BukkitIO : PlatformIO {

    val plugin: BukkitPlugin
        get() = BukkitPlugin.getInstance()

    override val pluginId: String
        get() = plugin.description.name

    override val pluginVersion: String
        get() = plugin.description.version

    override val isPrimaryThread: Boolean
        // 保留 Bukkit 原始语义：Folia 下表示任意 tick 线程，供遗留同步/异步上下文判断使用。
        get() = Bukkit.isPrimaryThread()

    override val isGlobalThread: Boolean
        get() = FoliaThreading.isGlobalThread()

    @Suppress("UNCHECKED_CAST")
    override fun <T> server(): T {
        return Bukkit.getServer() as T
    }

    override fun info(vararg message: Any?) {
        message.filterNotNull().forEach { plugin.logger.info(it.toString()) }
    }

    override fun severe(vararg message: Any?) {
        message.filterNotNull().forEach { plugin.logger.severe(it.toString()) }
    }

    override fun warning(vararg message: Any?) {
        message.filterNotNull().forEach { plugin.logger.warning(it.toString()) }
    }

    override fun releaseResourceFile(source: String, target: String, replace: Boolean): File {
        val file = File(getDataFolder(), target)
        if (file.exists() && !replace) {
            return file
        }
        // 资源归属必须按当前插件上下文解析：共享框架模式下 javaClass.classLoader 是
        // 框架类的定义加载器（即提供者插件的加载器），用它读资源永远读不到消费者
        // 自己 jar 里的 config.yml 等——历史上这正是共享部署下 @Config 注入
        // 全线报「resource not found」的根因。优先用上下文的插件类加载器，
        // 缺失时回落框架加载器（单插件/旧行为等价）。
        val resourceLoader = taboolib.common.TabooLibContext.current().pluginClassLoader ?: javaClass.classLoader
        newFile(file).writeBytes(resourceLoader.getResourceAsStream(source)?.readBytes() ?: error("resource not found: $source"))
        return file
    }

    override fun getJarFile(): File {
        return BukkitPlugin.getPluginInstance()?.nativeJarFile() ?: plugin.file
    }

    override fun getDataFolder(): File {
        return BukkitPlugin.getPluginInstance()?.nativeDataFolder() ?: plugin.dataFolder
    }

    override fun getPlatformData(): Map<String, Any> {
        return mapOf(
            "bukkitVersion" to Bukkit.getVersion(),
            "bukkitName" to Bukkit.getName(),
            "onlineMode" to if (Bukkit.getOnlineMode()) 1 else 0
        )
    }
}