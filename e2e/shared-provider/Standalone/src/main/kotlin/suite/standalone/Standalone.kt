package suite.standalone

import taboolib.common.OpenListener
import taboolib.common.OpenResult
import taboolib.common.TabooLib
import taboolib.common.TabooLibContext
import taboolib.common.platform.Plugin
import taboolib.common.platform.function.pluginId
import taboolib.module.kether.*
import taboolib.module.kether.action.ActionProperty

/** 同服独立包用于验证重定位后的回调和共享入口能否同时工作。 */
object Standalone : Plugin() {
    override fun onEnable() {
        val owner = TabooLibContext.current()
        KetherLoader.registerParser(scriptParser { actionNow { pluginId } }, arrayOf("legacy-probe"), shared = true)
        KetherLoader.registerProperty(object : ScriptProperty<String>("legacy-probe") {
            override fun read(instance: String, key: String) =
                if (key == id) OpenResult.successful(pluginId) else OpenResult.failed()

            override fun write(instance: String, key: String, value: Any?) = OpenResult.failed()
        }, String::class.java, shared = true)
        check(Plugin::class.java.classLoader === javaClass.classLoader)
        TabooLib.getAwakenedClasses()["shared.test"] = OpenListener { name, args ->
            if (name != "shared.identity") return@OpenListener OpenResult.unhandled()
            check(TabooLibContext.current() === owner)
            val sender = args[0].toString()
            val key = "verify-" + sender.removePrefix("Shared").lowercase()
            val result = KetherShell.eval(key, ScriptOptions(useCache = false)).getNow(null)
            check(result == sender) { "独立插件执行 $key 预期 $sender 实际 $result" }
            val value = ActionProperty.getScriptProperty("target", key)
            check(value == sender) { "独立插件读取 $key 预期 $sender 实际 $value" }
            check(pluginId == "SharedStandalone")
            OpenResult.successful("$pluginId/${args[0]}")
        }
    }
}
