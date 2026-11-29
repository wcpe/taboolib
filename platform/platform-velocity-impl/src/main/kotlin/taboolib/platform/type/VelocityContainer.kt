package taboolib.platform.type

import com.velocitypowered.api.plugin.PluginContainer
import org.tabooproject.reflex.Reflex.Companion.invokeLocalMethod
import org.tabooproject.reflex.Reflex.Companion.invokeMethod
import taboolib.common.OpenContainer
import taboolib.common.OpenResult
import taboolib.common.io.groupId
import taboolib.common.io.isDebugMode
import taboolib.common.io.taboolibId

/**
 * TabooLib
 * taboolib.platform.type.VelocityOpenContainer
 *
 * @author sky
 * @since 2021/7/3 1:44 上午
 */
class VelocityContainer(val plugin: PluginContainer) : OpenContainer {

    // 获取目标插件的 OpenAPI 类
    private val api = try {
        Class.forName("${plugin::class.java.groupId}.$taboolibId.common.OpenAPI")
    } catch (ex: ClassNotFoundException) {
        // 在调试模式下输出错误信息
        if (isDebugMode) ex.printStackTrace()
        null
    }

    override fun isValid(): Boolean {
        return api != null
    }

    override fun getName(): String {
        return plugin.description.id
    }

    override fun call(name: String, args: Array<Any>): OpenResult {
        return try {
            OpenResult.cast(api?.invokeMethod<Any>("call", name, args, isStatic = true, remap = false) ?: error("OpenAPI not found in ${getName()}"))
        } catch (ex: NoSuchMethodException) {
            // 派发失败不得伪装成取消：死体/版本错位证据吞成 failed() 会被派发方按
            // 「主动取消」论处吞掉入站包毒杀全服管线——异常照常抛出由派发方隔离失败域。
            throw ex
        }
    }
}