package taboolib.module.kether

import taboolib.common.OpenContainer
import taboolib.common.SharedOpenContainer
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
    return service.takeIf { TabooLibContext.current().isSharedConsumer || it.localContainerName != owner }
}

/** 同一框架的动作和属性已写入同一张表，向自己转发会把本地实现替换为远程代理。 */
internal fun PlatformOpenContainer.externalContainers() = getOpenContainers().filterNot { it is SharedOpenContainer }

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
    private class Slot<V>(var original: V?) {
        val owners = linkedMapOf<SharedKetherRegistrations, Entry<V>>()
    }

    private val slots = linkedMapOf<K, Slot<V>>()

    /** 独立包只能更新远程定义。若当前有消费者覆盖，更新的应是卸载后要恢复的值。 */
    fun remote(key: K, value: V?, isRemote: (V) -> Boolean): Boolean {
        val slot = slots[key]
        val previous = if (slot == null) read(key) else slot.original
        if (previous != null && !isRemote(previous)) return false
        if (previous === value) return false
        if (slot == null) write(key, value) else slot.original = value
        return true
    }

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

        /** 旧版撤销消息不携带发布者，不能据此删除同名的本地定义或整个命名空间。 */
        fun remoteActions(names: List<String>, namespace: String, remote: OpenContainer?) {
            var changed = false
            synchronized(Companion) {
                val keys = if (remote == null && "*" in names) {
                    Kether.scriptRegistry.getRegisteredActions(namespace).toList()
                } else names
                for (name in keys) {
                    val parser = remote?.let { RemoteActionParser(it, name, namespace) }
                    if (actions.remote(ActionKey(namespace, name), parser) { it is RemoteActionParser }) changed = true
                }
            }
            if (changed) KetherShell.Cache.invalidateAll()
        }

        fun remoteProperty(bind: Class<*>, id: String, property: RemoteScriptProperty?) {
            synchronized(Companion) {
                properties.remote(PropertyKey(bind, id), property) { it is RemoteScriptProperty }
            }
        }
    }

    @Volatile
    private var closed = false

    /** 调用方和定义方可以是两个插件，解析、执行和属性读写均使用定义方的上下文。 */
    internal inline fun <T> invokeOwned(block: () -> T): T {
        check(!closed) { "插件已经卸载" }
        val previous = TabooLibContext.bind(context)
        return try {
            block()
        } finally {
            TabooLibContext.unbind(previous)
        }
    }

    fun parser(names: Array<String>, namespace: String, value: ScriptActionParser<*>, shared: Boolean) {
        val parser = ScriptActionParser<Any?> {
            val action = invokeOwned { value.resolve<Any?>(this) }
            object : ScriptAction<Any?>() {
                override fun run(frame: ScriptFrame) = invokeOwned { action.process(frame) }
                override fun toString() = action.toString()
            }
        }
        synchronized(Companion) {
            check(!closed) { "插件已经卸载" }
            names.forEach { actions.add(this, ActionKey(namespace, it), parser, shared) }
        }
        KetherShell.Cache.invalidateAll()
    }

    fun property(bind: Class<*>, value: ScriptProperty<*>, shared: Boolean) {
        synchronized(Companion) {
            check(!closed) { "插件已经卸载" }
            value.bindTo(this)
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
                        remote.call(StandardChannel.REMOTE_ADD_PROPERTY, arrayOf(previousOwner.container.localContainerName, bind, previous.dispatcher))
                    }
                }
            }
            context.extensions.remove("kether.sharedParser")
            context.extensions.remove("kether.sharedScriptProperty")
        }
        KetherShell.Cache.invalidateAll()
        if (updates.isEmpty()) return
        var failure: Throwable? = null
        for (remote in container.externalContainers()) {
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
