package taboolib.module.kether

import taboolib.common.OpenContainer
import taboolib.common.TabooLibContext
import taboolib.common.io.taboolibPath
import taboolib.common.platform.PlatformFactory
import taboolib.common.platform.function.ioServiceOrNull
import taboolib.common.platform.service.PlatformOpenContainer
import taboolib.library.kether.DefaultRegistry
import taboolib.library.kether.QuestActionParser

/** 只有借用提供者回调地址的消费者需要在共享注册表里单独维护所有权。 */
internal fun sharedKetherContainer(): PlatformOpenContainer? {
    val service = PlatformFactory.getServiceOrNull<PlatformOpenContainer>() ?: return null
    val owner = ioServiceOrNull?.pluginId ?: TabooLibContext.current().name
    return service.takeIf { it.localContainerName != owner }
}

internal fun propertyAddress(bind: Class<*>): String {
    val name = bind.name
    return if (name.startsWith(taboolibPath)) "@${name.substring(taboolibPath.length)}" else name
}

/**
 * 同一名称允许被覆盖。每个上下文只保留最后一次定义，卸载时只恢复仍有效的前一项。
 * 框架原有定义不归消费者所有，第三方后来直接替换的值也不能被卸载覆盖。
 */
private class Registrations<K, V : Any>(
    val read: (K) -> V?,
    val write: (K, V?) -> Unit
) {
    private class Entry<V>(val owner: SharedKetherRegistrations, val value: V, val published: Boolean)
    private class Slot<V>(val original: V?) {
        val owners = linkedMapOf<SharedKetherRegistrations, Entry<V>>()
    }

    private val slots = linkedMapOf<K, Slot<V>>()

    fun add(owner: SharedKetherRegistrations, key: K, value: V, published: Boolean) {
        val current = read(key)
        val slot = slots.getOrPut(key) { Slot(current) }
        slot.owners.remove(owner)
        slot.owners[owner] = Entry(owner, value, published)
        write(key, value)
    }

    fun release(owner: SharedKetherRegistrations, notify: (K, V?, SharedKetherRegistrations?) -> Unit) {
        val iterator = slots.iterator()
        while (iterator.hasNext()) {
            val (key, slot) = iterator.next()
            val owners = slot.owners
            val entry = owners[owner] ?: continue
            val active = owners.values.last() === entry
            owners.remove(owner)
            val previous = owners.values.lastOrNull()
            if (active && read(key) === entry.value) {
                write(key, previous?.value ?: slot.original)
            }
            val published = owners.values.lastOrNull { it.published }
            if (entry.published && (published == null || published.owner !== entry.owner)) {
                notify(key, published?.value, published?.owner)
            }
            if (owners.isEmpty()) iterator.remove()
        }
    }
}

private data class ActionKey(val namespace: String, val name: String)
private data class PropertyKey(val bind: Class<*>, val id: String)

internal class SharedKetherRegistrations private constructor(
    private val context: TabooLibContext,
    private val container: PlatformOpenContainer
) : AutoCloseable {

    companion object {
        private const val KEY = "kether.registrations"
        private val actions = Registrations<ActionKey, QuestActionParser>(
            { (namespace, name) -> (Kether.scriptRegistry as DefaultRegistry).getExactParser(namespace, name) },
            { (namespace, name), value ->
                if (value == null) (Kether.scriptRegistry as DefaultRegistry).removeExactParser(namespace, name)
                else Kether.addAction(name, value, namespace)
            }
        )
        private val properties = Registrations<PropertyKey, ScriptProperty<*>>(
            { (bind, id) -> Kether.registeredScriptProperty[bind]?.get(id) },
            { (bind, id), value ->
                if (value == null) {
                    val table = Kether.registeredScriptProperty[bind]
                    table?.remove(id)
                    if (table.isNullOrEmpty()) Kether.registeredScriptProperty.remove(bind)
                } else Kether.addScriptProperty(bind, value)
            }
        )

        fun of(container: PlatformOpenContainer): SharedKetherRegistrations {
            val context = TabooLibContext.current()
            return context.resource(SharedKetherRegistrations::class.java) {
                SharedKetherRegistrations(context, container).also { context.extensions[KEY] = it }
            }
        }

        fun current() = TabooLibContext.current().extensions[KEY] as? SharedKetherRegistrations
    }

    private var closed = false

    fun parser(names: Array<String>, namespace: String, value: ScriptActionParser<*>, shared: Boolean) {
        synchronized(Companion) {
            check(!closed) { "插件已经卸载" }
            names.forEach { actions.add(this, ActionKey(namespace, it), value, shared) }
        }
    }

    fun property(bind: Class<*>, value: ScriptProperty<*>, shared: Boolean) {
        synchronized(Companion) {
            check(!closed) { "插件已经卸载" }
            properties.add(this, PropertyKey(bind, value.id), value, shared)
        }
    }

    /** 先完成本地清理。远端可能同步回调或已经下线，不能在持锁时调用。 */
    override fun close() {
        val updates = mutableListOf<(OpenContainer) -> Unit>()
        synchronized(Companion) {
            if (closed) return
            closed = true
            actions.release(this) { key, previous, previousOwner ->
                // 旧协议的星号表示清空整个命名空间，不能用它撤销单个别名。
                updates += { remote ->
                    if (previous == null && key.name != "*") {
                        remote.call(StandardChannel.REMOTE_REMOVE_ACTION, arrayOf(arrayOf(key.name), key.namespace))
                    } else if (previous != null && previousOwner != null) {
                        remote.call(StandardChannel.REMOTE_ADD_ACTION, arrayOf(previousOwner.container.localContainerName, arrayOf(key.name), key.namespace))
                    }
                }
            }
            properties.release(this) { key, previous, previousOwner ->
                val bind = propertyAddress(key.bind)
                updates += { remote ->
                    if (previous == null) {
                        remote.call(StandardChannel.REMOTE_REMOVE_PROPERTY, arrayOf(bind, key.id))
                    } else if (previousOwner != null) {
                        // 属性代理保存的是对象本身，同名覆盖回退时需要重新发送前一对象。
                        remote.call(StandardChannel.REMOTE_ADD_PROPERTY, arrayOf(previousOwner.container.localContainerName, bind, previous))
                    }
                }
            }
            context.extensions.remove("kether.sharedParser")
            context.extensions.remove("kether.sharedScriptProperty")
        }
        if (updates.isEmpty()) return
        var failure: Throwable? = null
        for (remote in container.getOpenContainers()) {
            for (update in updates) {
                try {
                    update(remote)
                } catch (ex: Throwable) {
                    val first = failure
                    if (first == null) failure = ex else if (first !== ex) first.addSuppressed(ex)
                }
            }
        }
        failure?.let { throw it }
    }
}
