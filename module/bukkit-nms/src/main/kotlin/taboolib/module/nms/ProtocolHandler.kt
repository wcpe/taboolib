package taboolib.module.nms

import io.netty.channel.Channel
import org.bukkit.entity.Player
import org.bukkit.event.server.PluginDisableEvent
import org.bukkit.event.server.PluginEnableEvent
import taboolib.common.*
import taboolib.common.event.InternalEventBus
import taboolib.common.io.isDebugMode
import taboolib.common.platform.Awake
import taboolib.common.platform.Platform
import taboolib.common.platform.PlatformSide
import taboolib.common.platform.event.SubscribeEvent
import taboolib.common.platform.function.debug
import taboolib.common.platform.function.getOpenContainers
import taboolib.common.platform.function.pluginId
import taboolib.common.platform.function.warning
import taboolib.platform.BukkitPlugin
import taboolib.platform.bukkit.Exchanges

/**
 * @author 坏黑
 * @since 2018-10-28 14:34
 */
@Inject
@Awake
@PlatformSide(Platform.BUKKIT)
object ProtocolHandler : OpenListener {

    // 数据包监听器
    const val PACKET_LISTENER = "packet_listener/v1"

    // 数据包监听器注销
    const val PACKET_LISTENER_EJECT = "packet_listener_eject/v1"

    // 数据包接收
    const val PACKET_RECEIVE = "packet_receive/v1"

    // 数据包发送
    const val PACKET_SEND = "packet_send/v1"

    /**
     * 使用 MeteorInjector 作为 TabooLib 数据包实现。
     * 不再对外开放，因为随着版本更新，底层实现可能会变更，
     * 在这之前曾使用 TinyProtocol 和 LightInjector。
     *
     * 这类工具现均已停止维护，可能因服务端改动频繁维护成本极高。
     * 未来可能会选择使用 retrooper/packetevents，但它是个巨无霸。
     */
    var instance: MeteorInjector? = null

    /**
     * 主注入器来自旧版插件时，用于补齐其遗漏通道的覆盖实例。
     */
    private var fallbackInstance: MeteorInjector? = null

    /**
     * 当前插件是否已经注入数据包监听器
     */
    fun isInjected(): Boolean {
        return instance?.isClosed == false || fallbackInstance?.isClosed == false
    }

    /**
     * 当前所有启用数据包共享的 OpenContainer 缓存
     * 当插件加载或卸载时，缓存会被更新
     */
    var containers = listOf<OpenContainer>()

    /**
     * 更新 OpenContainer 缓存
     */
    fun updateContainer() {
        val owner = Exchanges()[PACKET_LISTENER] as? String
        containers = getOpenContainers().filter {
            it !is SharedOpenContainer && it.name != pluginId && (it.name == owner || Exchanges.contains(PACKET_LISTENER + "/plugin/" + it.name))
        }
    }

    /**
     * 向其他 TabooLib 插件共享数据包事件
     *
     * @param method API 名，指定为 PACKET_RECEIVE 或 PACKET_SEND
     * @param sender 数据包发送者或接收者
     * @param channel 数据包通道
     * @param packet 数据包原始对象
     * @return 返回值将会替换原始数据包，如果为 null 则表示已被拦截
     */
    fun handlePacket(method: String, sender: Player?, channel: Channel, packet: Any): Any? {
        return dispatchPacket(
            containers = containers,
            ejectedContainers = ejectedContainers,
            method = method,
            args = { current -> arrayOf(sender, channel, current) },
            onContainerEjected = { container, ex ->
                warning("数据包派发到插件 ${container.name} 失败（${ex.javaClass.name}: ${ex.message}），该容器已逐出数据包共享——其失败不再毒杀全服管线")
            },
            packet = packet,
        )
    }

    /**
     * 已逐出数据包共享的容器集合（按实例身份）。
     * 逐出不可逆于本化身：派发抛异常即死体实证，重试只会持续产生噪音与延迟；
     * 插件热重载产生新的容器实例，自然不在此集合内，重载语义不受污染。
     */
    private val ejectedContainers: MutableSet<OpenContainer> = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<OpenContainer, Boolean>())


    /**
     * 当前插件是否监听了数据包事件
     */
    private fun isPacketEventListened(): Boolean {
        return InternalEventBus.isListening(PacketReceiveEvent::class.java)
                || InternalEventBus.isListening(PacketReceiveEvent.Handshake::class.java)
                || InternalEventBus.isListening(PacketSendEvent::class.java)
                || InternalEventBus.isListening(PacketSendEvent.Handshake::class.java)
    }

    /**
     * 立刻向服务端注入数据包监听器
     * 并且更新 OpenContainer 缓存
     */
    private fun injectPacketListener() {
        fallbackInstance?.close()
        fallbackInstance = null
        instance = MeteorInjector(BukkitPlugin.getInstance())
        Exchanges[PACKET_LISTENER] = pluginId
        Exchanges["$PACKET_LISTENER/plugin/$pluginId"] = null
        updateContainer()
        debug("MeteorInjector 初始化完成。")
    }

    /**
     * 初始化 MeteorInjector
     */
    @Awake(LifeCycle.ENABLE)
    private fun onEnable() {
        // 同一框架共用注入器和内部事件总线，消费者只注册业务监听。
        if (TabooLib.isStopped() || TabooLibContext.current().isSharedConsumer) {
            return
        }
        // 所有 TabooLib 6.2 只注入一个数据包监听器
        // 借助 Exchanges 和 OpenAPI 减少资源损耗
        if (Exchanges.contains(PACKET_LISTENER)) {
            // 是否监听了数据包相关事件
            // 只有在 Exchanges 中标记本插件，才会收到共享的数据包事件
            if (isPacketEventListened()) {
                Exchanges["$PACKET_LISTENER/plugin/$pluginId"] = true
                debug("MeteorInjector 已在其他插件中初始化。")
                // 为已有主注入器补齐尚未覆盖的晚注册通道。
                fallbackInstance = MeteorInjector(BukkitPlugin.getInstance())
                updateContainer()
            }
        } else {
            injectPacketListener()
        }
    }

    /**
     * 卸载 MeteorInjector，需要其他插件立刻顶替
     */
    @Awake(LifeCycle.DISABLE)
    private fun onDisable() {
        if (TabooLib.isStopped() || TabooLibContext.current().isSharedConsumer || !isBukkitServerRunning) {
            return
        }
        fallbackInstance?.close()
        fallbackInstance = null
        if (instance != null) {
            // 注销数据包监听器
            instance?.close()
            // 通知其他插件立刻接管
            val next = containers.firstOrNull { it.name != pluginId }
            if (next != null) {
                try {
                    if (next.call(PACKET_LISTENER_EJECT, arrayOf()).isSuccessful) {
                        debug("MeteorInjector closed, current packet listener is taken over by ${next.name}.")
                    }
                } catch (ex: IllegalStateException) {
                    if (ex.message != "zip file closed") ex.printStackTrace()
                }
            }
        }
    }

    @Awake(LifeCycle.ACTIVE)
    private fun onActive() {
        if (TabooLibContext.current().isSharedConsumer) return
        if (instance != null || fallbackInstance != null) {
            updateContainer()
        }
    }

    // 订阅器根据形参类型注册启用与停用事件，两者都只需触发容器刷新。
    @SubscribeEvent
    private fun onEnabled(@Suppress("UNUSED_PARAMETER") e: PluginEnableEvent) {
        if (instance != null || fallbackInstance != null) {
            updateContainer()
        }
    }

    @SubscribeEvent
    private fun onDisable(@Suppress("UNUSED_PARAMETER") e: PluginDisableEvent) {
        if (instance != null || fallbackInstance != null) {
            updateContainer()
        }
    }

    override fun call(name: String, data: Array<Any?>): OpenResult {
        when (name) {
            // 数据包接收
            PACKET_RECEIVE -> {
                val player = data[0] as? Player
                val channel = data[1] as Channel
                val packet = data[2] as Any
                if (player != null) {
                    val event = PacketReceiveEvent(player, PacketImpl(packet))
                    return if (event.callIf()) OpenResult.successful(event.packet.source) else OpenResult.failed()
                } else {
                    val event = PacketReceiveEvent.Handshake(channel, PacketImpl(packet))
                    return if (event.callIf()) OpenResult.successful(event.packet.source) else OpenResult.failed()
                }
            }
            // 数据包发送
            PACKET_SEND -> {
                val player = data[0] as? Player
                val channel = data[1] as Channel
                val packet = data[2] as Any
                if (player != null) {
                    val event = PacketSendEvent(player, PacketImpl(packet))
                    return if (event.callIf()) OpenResult.successful(event.packet.source) else OpenResult.failed()
                } else {
                    val event = PacketSendEvent.Handshake(channel, PacketImpl(packet))
                    return if (event.callIf()) OpenResult.successful(event.packet.source) else OpenResult.failed()
                }
            }
            // 数据包监听器注销
            PACKET_LISTENER_EJECT -> {
                try {
                    injectPacketListener()
                    return OpenResult.successful()
                } catch (ex: Throwable) {
                    if (isDebugMode) ex.printStackTrace()
                }
            }
        }
        // 不认识的方法名：这是「没有认领」，不是「取消」，必须区分开。
        return OpenResult.unhandled()
    }
}

/**
 * 数据包派发的纯逻辑核心（与 netty/Bukkit 类型解耦，便于单测）。
 *
 * 规则：
 * - 容器调用抛异常（OOME 除外）→ 按实例身份逐出该容器并跳过，不按取消论处吞包；
 * - 返回 successful → 用 `value` 替换当前包（null 表示不改）；
 * - 返回 unhandled → 该容器没认领这个方法（它没参与），放行、不算取消；
 * - 返回非 unhandled 的 failed → 该容器**显式取消**了这个包 → 最终返回 null（拦截）。
 *
 * @return 处理后的包对象；返回 null 表示被拦截。
 */
internal fun dispatchPacket(
    containers: List<OpenContainer>,
    ejectedContainers: MutableSet<OpenContainer>,
    method: String,
    args: (Any) -> Array<Any?>,
    onContainerEjected: (OpenContainer, Throwable) -> Unit,
    packet: Any,
): Any? {
    var current = packet
    var isCancelled = false
    containers.forEach {
        if (it in ejectedContainers) return@forEach
        // 插件停用事件与网络线程并发到达时，缓存列表可能仍保留旧容器。
        // 先复查有效性，避免调用已关闭的 JarFile/ClassLoader，产生 zip file closed。
        if (!it.isValid()) return@forEach
        val result = try {
            it.call(method, args(current))
        } catch (ex: OutOfMemoryError) {
            throw ex
        } catch (ex: Throwable) {
            ejectedContainers += it
            onContainerEjected(it, ex)
            return@forEach
        }
        if (result.isSuccessful) {
            current = result.value ?: current
        } else if (result.isUnhandled) {
            // 「我没参与」不是「我取消」，绝不能当作取消吞掉全服数据包。
            // 历史事故：某插件的 ProtocolHandler 未醒来时，它的 OpenAPI.call 会走到
            // OpenAPI 尾部返回 failed()，被这里当取消，导致全服入站包被吞、没人能进服。
        } else {
            isCancelled = true
        }
    }
    return if (isCancelled) null else current
}
