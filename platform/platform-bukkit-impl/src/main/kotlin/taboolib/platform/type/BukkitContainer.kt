package taboolib.platform.type

import org.bukkit.plugin.Plugin
import org.tabooproject.reflex.Reflex.Companion.invokeMethod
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

    // 获取目标插件的 OpenAPI 类
    private val api = try {
        Class.forName("${plugin::class.java.groupId}.${taboolibId}.common.OpenAPI")
    } catch (ex: ClassNotFoundException) {
        // 仅在调试模式下输出错误信息
        if (PrimitiveSettings.IS_DEBUG_MODE) {
            // 总是输出错误信息
            ex.printStackTrace()
        }
        null
    }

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
        return OpenResult.cast(api?.invokeMethod<Any>("call", name, args, isStatic = true, remap = false) ?: error("OpenAPI not found in ${getName()}"))
    }
}