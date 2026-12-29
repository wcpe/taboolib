package taboolib.platform.type

import org.bukkit.plugin.Plugin
import org.tabooproject.reflex.Reflex.Companion.invokeMethod
import taboolib.platform.Folia
import taboolib.common.OpenContainer
import taboolib.common.OpenResult
import taboolib.common.PrimitiveSettings
import taboolib.common.io.groupId
import taboolib.common.io.taboolibId

/**
 * TabooLib
 * taboolib.platform.type.BukkitOpenContainer
 *
 * @author sky
 * @since 2021/7/3 1:44 上午
 */
class BukkitContainer(val plugin: Plugin) : OpenContainer {

    // 共享 Provider 的入口由自身类加载器提供原包名 OpenAPI，旧独立包继续按包名回调。
    private val sharedFramework = Folia.isFolia && plugin is taboolib.platform.BukkitPlugin

    // 获取目标插件的 OpenAPI 类
    private val api = try {
        val name = if (sharedFramework) {
            "taboolib.common.OpenAPI"
        } else {
            "${plugin::class.java.groupId}.${taboolibId}.common.OpenAPI"
        }
        if (Folia.isFolia && sharedFramework) Class.forName(name, false, plugin.javaClass.classLoader) else Class.forName(name)
    } catch (ex: ClassNotFoundException) {
        // 仅在调试模式下输出错误信息
        if (PrimitiveSettings.IS_DEBUG_MODE) {
            // 总是输出错误信息
            ex.printStackTrace()
        }
        null
    }

    // 使用目标加载器和固定的 Object[] 签名，避免按运行时 String[] 错配移除操作。
    private val dispatch by lazy { api?.getMethod("call", String::class.java, Array<Any>::class.java) }

    override fun isValid(): Boolean {
        return api != null
    }

    override fun getName(): String {
        return plugin.name
    }

    override fun call(name: String, args: Array<Any>): OpenResult {
        // 派发失败不得伪装成取消：NoSuchMethodException 是目标插件死体/版本错位的证据，
        // 吞成 OpenResult.failed() 会被派发方按「主动取消」论处吞掉入站包毒杀全服管线。
        // 异常照常抛出，由派发方隔离失败域（逐出容器）而非吞包。
        val result = if (Folia.isFolia && sharedFramework) {
            dispatch?.invoke(null, name, args)
        } else {
            api?.invokeMethod<Any>("call", name, args, isStatic = true, remap = false)
        }
        return OpenResult.cast(result ?: error("OpenAPI not found in ${getName()}"))
    }
}