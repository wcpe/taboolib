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
        // 共享框架模式下，消费者插件与 Provider 的资源分别位于不同的类加载器。
        // 先读取消费者资源，找不到时继续回退到当前 IO 实现和 TabooLib 框架，
        // 这样 @Config("kether.yml")、@Config("datasource.yml") 等框架默认资源
        // 不会因上下文类加载器遮蔽 Provider 资源而产生告警。
        val resource = sequenceOf(
            taboolib.common.TabooLibContext.current().pluginClassLoader,
            Thread.currentThread().contextClassLoader,
            taboolib.common.ClassAppender.getClassLoader(),
            javaClass.classLoader,
            taboolib.common.TabooLib::class.java.classLoader
        ).filterNotNull().distinct().mapNotNull { loader ->
            loader.getResourceAsStream(source)?.use { it.readBytes() }
        }.firstOrNull() ?: error("resource not found: $source")
        newFile(file).writeBytes(resource)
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
