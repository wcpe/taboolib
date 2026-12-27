package taboolib.module.incision.gate

import java.util.concurrent.ConcurrentHashMap

/**
 * Gate 的跨 ClassLoader 共享槽位 —— 平台中立实现。
 *
 * 上游 6.5 通过 `ClassLoaderBridge.sharedMap`（共享运行时）实现；本版本没有该共享根，
 * 因此直接以 JDK 系统属性表作为进程级共享根：键与容器均为引导类加载器类型
 * （`String` / `ConcurrentHashMap`），任何插件 ClassLoader 都能访问到同一份映射，
 * 无需依赖 Bukkit 的 `Exchanges`（ServicesManager）。
 *
 * 旧版本通过系统 ClassLoader 上的 holder 类 `taboolib.incision.gate.IncisionGate$V<N>`
 * 发布的 gate 仍可被只读发现，保证新旧插件混跑时接入同一个 Gate。
 */
internal object SharedGateSlot {

    /**
     * 系统属性键必须运行时拼接，避免插件 Shadow 把字面量误当作 taboolib 包名重定位。
     */
    private val propKey = String(charArrayOf('t', 'a', 'b', 'o', 'o', 'l', 'i', 'b')) + ".incision.gate"

    private fun key(apiVersion: Int): String = "v$apiVersion"

    @Suppress("UNCHECKED_CAST")
    private fun slots(): ConcurrentHashMap<String, Any> {
        val props = System.getProperties()
        synchronized(props) {
            val existing = props.get(propKey)
            if (existing is ConcurrentHashMap<*, *>) {
                return existing as ConcurrentHashMap<String, Any>
            }
            val created = ConcurrentHashMap<String, Any>()
            props.put(propKey, created)
            return created
        }
    }

    fun get(apiVersion: Int): Any? = slots()[key(apiVersion)] ?: legacyDelegate(apiVersion)

    /** 原子发布：已有实例时返回已有实例（调用方据此接入，而不是覆盖）。 */
    fun publishIfAbsent(apiVersion: Int, gate: Any): Any =
        slots().putIfAbsent(key(apiVersion), gate) ?: gate

    /** 仅当槽位仍指向 [gate] 时清除，避免误清其他插件后发布的实例。 */
    fun clear(apiVersion: Int, gate: Any) {
        slots().remove(key(apiVersion), gate)
        clearLegacyDelegate(apiVersion, gate)
    }

    /** 兼容旧版本插件通过系统 ClassLoader holder 类发布的 gate。 */
    private fun legacyDelegate(apiVersion: Int): Any? = try {
        Class.forName("taboolib.incision.gate.IncisionGate\$V$apiVersion", false, ClassLoader.getSystemClassLoader())
            .getMethod("getDelegate").invoke(null)
    } catch (_: Throwable) {
        null
    }

    /** 释放旧版系统 ClassLoader holder 对 Gate 的强引用，避免重载后重新接入过期实例。 */
    private fun clearLegacyDelegate(apiVersion: Int, gate: Any) {
        try {
            val holder = Class.forName(
                "taboolib.incision.gate.IncisionGate\$V$apiVersion",
                false,
                ClassLoader.getSystemClassLoader()
            )
            val getter = holder.getMethod("getDelegate")
            if (getter.invoke(null) === gate) {
                holder.getMethod("setDelegate", Object::class.java).invoke(null, null)
            }
        } catch (_: Throwable) {
            // 旧 holder 不存在或不可访问时，共享槽位仍应正常释放。
        }
    }
}
