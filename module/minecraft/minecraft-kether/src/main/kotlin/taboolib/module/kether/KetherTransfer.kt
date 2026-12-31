package taboolib.module.kether

import taboolib.common.platform.ProxyCommandSender
import taboolib.module.lang.TextTransfer

/**
 * TabooLib
 * taboolib.module.lang.TransferKether
 *
 * @author sky
 * @since 2021/6/20 11:08 下午
 */
object KetherTransfer : TextTransfer {

    val cacheMap: KetherShell.Cache get() = ScriptRuntime.current().transferCache
    val namespace: ArrayList<String> get() = ScriptRuntime.current().transferNamespace

    override fun translate(sender: ProxyCommandSender, source: String, vararg args: Any): String {
        if (source.contains("{{")) {
            val options = ScriptOptions(cache = cacheMap, sender = sender, namespace = namespace) {
                args.forEachIndexed { index, any -> set("arg$index", any) }
            }
            return KetherFunction.parse(source, options)
        }
        return source
    }
}