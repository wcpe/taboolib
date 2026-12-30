package taboolib.common.platform.service

import taboolib.common.Inject
import taboolib.common.TabooLibContext
import taboolib.common.io.newFile
import taboolib.common.platform.PlatformService
import java.io.File

@Inject
@PlatformService
interface PlatformIO {

    val pluginId: String

    val pluginVersion: String

    val isPrimaryThread: Boolean

    /**
     * 当前是否在全局调度线程。无区域模型的平台与 [isPrimaryThread] 相同。
     */
    val isGlobalThread: Boolean
        get() = isPrimaryThread

    fun <T> server(): T

    fun info(vararg message: Any?)

    fun severe(vararg message: Any?)

    fun warning(vararg message: Any?)

    /** 共享模式下先读取消费者的资源，再回退到当前平台实现提供的默认资源。 */
    fun releaseResourceFile(source: String, target: String = source, replace: Boolean = false): File {
        return releasePluginResource(
            File(getDataFolder(), target), source, replace,
            TabooLibContext.current().pluginClassLoader, javaClass.classLoader
        )
    }

    fun getJarFile(): File

    fun getDataFolder(): File

    fun getPlatformData(): Map<String, Any>
}

/** 先读当前消费者，再回退到提供者。资源不存在时保留目标文件原状，避免创建空配置。 */
internal fun releasePluginResource(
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
