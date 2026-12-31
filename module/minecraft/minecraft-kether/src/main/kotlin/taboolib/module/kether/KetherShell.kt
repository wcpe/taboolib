package taboolib.module.kether

import taboolib.common.platform.ProxyCommandSender
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap

object KetherShell {

    val mainCache: Cache get() = ScriptRuntime.current().mainCache

    fun eval(source: List<String>, options: ScriptOptions = ScriptOptions()): CompletableFuture<Any?> {
        return eval(source.joinToString("\n"), options)
    }

    fun eval(source: String, options: ScriptOptions = ScriptOptions()): CompletableFuture<Any?> {
        fun process() = evalScript(source, options.useCache, options.namespace, options.cache, options.sender, options.vars, options.context)
        return if (options.sandbox) runKether(detailError = options.detailError) { process() } ?: CompletableFuture.completedFuture(null) else process()
    }

    @Deprecated(
        "use eval(source: String, options: ScriptOptions = ScriptOptions()) instead", ReplaceWith(
            "eval(source, ScriptOptions.builder().namespace(namespace).sender(sender).build())",
            "taboolib.module.kether.KetherShell.eval"
        )
    )
    fun eval(
        source: List<String>,
        cacheScript: Boolean = true,
        namespace: List<String> = emptyList(),
        cache: Cache = mainCache,
        sender: ProxyCommandSender? = null,
        vars: VariableMap? = null,
        context: ScriptContext.() -> Unit = {},
    ): CompletableFuture<Any?> {
        return evalScript(source.joinToString("\n"), cacheScript, namespace, cache, sender, vars, context)
    }

    @Deprecated(
        "use eval(source: String, options: ScriptOptions = ScriptOptions()) instead", ReplaceWith(
            "eval(source, ScriptOptions.builder().namespace(namespace).sender(sender).build())",
            "taboolib.module.kether.KetherShell.eval"
        )
    )
    fun eval(
        source: String,
        cacheScript: Boolean = true,
        namespace: List<String> = emptyList(),
        cache: Cache = mainCache,
        sender: ProxyCommandSender? = null,
        vars: VariableMap? = null,
        context: ScriptContext.() -> Unit = {},
    ): CompletableFuture<Any?> {
        return evalScript(source, cacheScript, namespace, cache, sender, vars, context)
    }

    @JvmSynthetic
    internal fun evalScript(
        source: String,
        cacheScript: Boolean,
        namespace: List<String>,
        cache: Cache,
        sender: ProxyCommandSender?,
        vars: VariableMap?,
        context: ScriptContext.() -> Unit,
    ): CompletableFuture<Any?> {
        val s = if (source.startsWith("def ")) source else "def main = { $source }"
        val script = if (cacheScript) cache.scriptMap.computeIfAbsent(s) {
            it.parseKetherScript(namespace)
        } else {
            s.parseKetherScript(namespace)
        }
        return ScriptContext.create(script).also {
            if (sender != null) {
                it.sender = sender
            }
            vars?.map?.forEach { (k, v) -> it.rootFrame().variables()[k] = v }
            context(it)
        }.runActions()
    }

    /** 临时变量容器 */
    class VariableMap(map: Map<String, Any?>) {

        val map = map.toMutableMap()

        constructor(vararg map: Pair<String, Any?>) : this(map.toMap())
    }

    /** 脚本缓存容器 */
    class Cache {

        val scriptMap = ConcurrentHashMap<String, Script>()

        init {
            synchronized(caches) { caches.add(this) }
        }

        companion object {
            private val caches = Collections.newSetFromMap(WeakHashMap<Cache, Boolean>())

            /** 已解析脚本直接持有动作实例，覆盖或卸载时同步丢弃旧实现。 */
            internal fun invalidateAll() {
                synchronized(caches) { caches.toList() }.forEach { it.scriptMap.clear() }
            }
        }
    }
}
