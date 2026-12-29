package taboolib.platform

import com.velocitypowered.api.plugin.Plugin
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import taboolib.common.Inject
import taboolib.common.TabooLibContext
import taboolib.common.io.newFile
import taboolib.common.platform.Awake
import taboolib.common.platform.Platform
import taboolib.common.platform.PlatformSide
import taboolib.common.platform.service.PlatformIO
import java.io.File

/**
 * TabooLib
 * taboolib.platform.VelocityIO
 *
 * @author sky
 * @since 2021/6/14 11:10 下午
 */
@Awake
@Inject
@PlatformSide(Platform.VELOCITY)
class VelocityIO : PlatformIO {

    val plugin: VelocityPlugin
        get() = VelocityPlugin.getInstance()

    private val logger: Logger
        get() = try {
            VelocityPlugin.getInstance().logger
        } catch (ex: Exception) {
            LoggerFactory.getLogger("Anonymous")
        }

    override val pluginId: String
        // 当前入口已用注解或 Velocity 注入的数据目录名认领上下文。
        get() = TabooLibContext.current().name

    override val pluginVersion: String
        get() {
            val owner = plugin
            return owner.javaClass.getAnnotation(Plugin::class.java)?.version
                ?: owner.server.pluginManager.fromInstance(owner).flatMap { it.description.version }.orElse("")
        }

    override val isPrimaryThread: Boolean
        get() = true

    @Suppress("UNCHECKED_CAST")
    override fun <T> server(): T {
        return plugin.server as T
    }

    override fun info(vararg message: Any?) {
        message.filterNotNull().forEach { logger.info(it.toString()) }
    }

    override fun severe(vararg message: Any?) {
        message.filterNotNull().forEach { logger.error(it.toString()) }
    }

    override fun warning(vararg message: Any?) {
        message.filterNotNull().forEach { logger.warn(it.toString()) }
    }

    override fun releaseResourceFile(source: String, target: String, replace: Boolean): File {
        return releaseVelocityResource(
            File(getDataFolder(), target), source, replace,
            TabooLibContext.current().pluginClassLoader, javaClass.classLoader
        )
    }

    override fun getJarFile(): File {
        val context = TabooLibContext.current()
        return context.plugin?.nativeJarFile() ?: context.sourceFile ?: File(plugin.javaClass.protectionDomain.codeSource.location.toURI())
    }

    override fun getDataFolder(): File {
        return TabooLibContext.current().plugin?.nativeDataFolder() ?: plugin.configDirectory.toFile()
    }

    override fun getPlatformData(): Map<String, Any> {
        val server = VelocityPlugin.getInstance().server
        return mapOf(
            "managedServers" to server.allServers.size,
            "onlineMode" to if (server.configuration.isOnlineMode) 1 else 0,
            "velocityVersionVersion" to server.version.version,
            "velocityVersionName" to server.version.name,
            "velocityVersionVendor" to server.version.vendor,
        )
    }
}

/** 先读当前消费者，再回退到提供者。资源不存在时保留目标文件原状，避免创建空配置。 */
internal fun releaseVelocityResource(
    file: File,
    source: String,
    replace: Boolean,
    consumer: ClassLoader?,
    provider: ClassLoader
): File {
    if (file.exists() && !replace) return file
    val stream = consumer?.getResourceAsStream(source)
        ?: provider.getResourceAsStream(source)
        ?: error("找不到插件资源：$source")
    val bytes = stream.use { it.readBytes() }
    newFile(file).writeBytes(bytes)
    return file
}
