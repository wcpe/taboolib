package taboolib.module.kether

import taboolib.common.platform.ProxyCommandSender
import taboolib.common.util.VariableReader

/**
 * your health {{player health}}, your name {{player name}}
 */
object KetherFunction {

    val reader = VariableReader()

    fun parse(input: List<String>, options: ScriptOptions = ScriptOptions()): List<String> {
        return input.map { parse(it, options) }
    }

    fun parse(input: String, options: ScriptOptions = ScriptOptions()): String {
        fun process() = parseScript(input, options.useCache, options.namespace, options.cache, options.sender, options.vars, options.context)
        return if (options.sandbox) runKether(detailError = options.detailError) { process() } ?: "ERROR" else process()
    }

    @Deprecated(
        "use parse(input: String, options: ScriptOptions = ScriptOptions()) instead", ReplaceWith(
            "parse(input, ScriptOptions.builder().namespace(namespace).sender(sender).build())",
            "taboolib.module.kether.KetherFunction.parse"
        )
    )
    fun parse(
        input: List<String>,
        cacheScript: Boolean = true,
        namespace: List<String> = emptyList(),
        cache: KetherShell.Cache = KetherShell.mainCache,
        sender: ProxyCommandSender? = null,
        vars: KetherShell.VariableMap? = null,
        context: ScriptContext.() -> Unit = {},
    ): List<String> {
        return input.map { parseScript(it, cacheScript, namespace, cache, sender, vars, context) }
    }

    @Deprecated(
        "use parse(input: String, options: ScriptOptions = ScriptOptions()) instead", ReplaceWith(
            "parse(input, ScriptOptions.builder().namespace(namespace).sender(sender).build())",
            "taboolib.module.kether.KetherFunction.parse"
        )
    )
    fun parse(
        input: String,
        cacheScript: Boolean = true,
        namespace: List<String> = emptyList(),
        cache: KetherShell.Cache = KetherShell.mainCache,
        sender: ProxyCommandSender? = null,
        vars: KetherShell.VariableMap? = null,
        context: ScriptContext.() -> Unit = {},
    ): String {
        return parseScript(input, cacheScript, namespace, cache, sender, vars, context)
    }

    private fun parseScript(
        input: String,
        cacheScript: Boolean,
        namespace: List<String>,
        cache: KetherShell.Cache,
        sender: ProxyCommandSender?,
        vars: KetherShell.VariableMap?,
        context: ScriptContext.() -> Unit,
    ): String {
        return reader.replaceNested(input) {
            KetherShell.evalScript(this, cacheScript, namespace, cache, sender, vars, context).getNow(null).toString()
        }
    }
}