package taboolib.module.nms

import org.bukkit.event.player.PlayerQuitEvent
import taboolib.common.Inject
import taboolib.common.TabooLibContext
import taboolib.common.platform.Platform
import taboolib.common.platform.PlatformSide
import taboolib.common.platform.event.SubscribeEvent
import taboolib.common.platform.function.submitEntityOwned
import taboolib.common.platform.function.withContext
import java.util.concurrent.ConcurrentHashMap

// region NMSSignListener
/**
 * 接收牌子更新包并完成输入回调。
 *
 * @author sky
 */
@Inject
@PlatformSide(Platform.BUKKIT)
internal object NMSSignListener {

    /**
     * 等待用户输入的回调。
     */
    private val callback = ConcurrentHashMap<String, PendingInput>()

    private class PendingInput(val scope: InputScope?, val accept: (Array<String>) -> Unit)

    private class InputScope : AutoCloseable {
        @Volatile var closed = false

        override fun close() {
            closed = true
            callback.entries.removeIf { it.value.scope === this }
        }
    }

    /** 数据包由提供者接收，用户回调需要恢复发起输入的插件。 */
    fun register(name: String, accept: (Array<String>) -> Unit) {
        val context = TabooLibContext.current()
        if (context.isSharedConsumer) {
            synchronized(context) {
                val scope = context.resource(InputScope::class.java, ::InputScope)
                callback[name] = PendingInput(scope, accept.withContext())
            }
        } else {
            callback[name] = PendingInput(null, accept)
        }
    }

    /**
     * 玩家离开时清理尚未完成的输入回调。
     *
     * @param event 玩家离开事件
     */
    @SubscribeEvent
    fun onQuit(event: PlayerQuitEvent) {
        callback.remove(event.player.name)
    }

    /**
     * 处理玩家提交的牌子文本，每个回调只会消费一次。
     *
     * @param event 数据包接收事件
     */
    @SubscribeEvent
    fun onReceive(event: PacketReceiveEvent) {
        if ((event.packet.name == "PacketPlayInUpdateSign" || event.packet.name == "ServerboundSignUpdatePacket") && callback.containsKey(event.player.name)) {
            val pending = callback.remove(event.player.name) ?: return
            val lines = when {
                // 26.3 起该字段由 String[] 变为 List<String>，统一为数组后再交给回调
                MinecraftVersion.isHigherOrEqual(MinecraftVersion.V1_17) -> event.packet.read<Any>("lines").toSignLines()
                MinecraftVersion.isHigherOrEqual(MinecraftVersion.V1_9) -> event.packet.read<Array<String>>("b")!!
                else -> event.packet.read<Array<Any>>("b")!!.map { NMSSign.instance.deserialize(it) }.toTypedArray()
            }
            // 用户回调通常操作玩家实体，回收牌子也读写玩家脚下的方块；
            // 统一用实体归属执行（跟随玩家跨区），取代原先的 Folia 区域线程双轨分叉。
            // 普通 Bukkit 落主线程、非 Bukkit 降级普通调度，行为与旧 submit 一致。
            submitEntityOwned(event.player) {
                if (pending.scope?.closed != true) pending.accept(lines)
            }
        }
    }

    /**
     * 将牌子更新包中的行内容统一为数组。
     * 26.3 起服务端的字段类型为 List，更早版本为 String[]，此处一并兼容。
     *
     * @return 牌子内容（固定 4 行）
     */
    private fun Any?.toSignLines(): Array<String> {
        return when (this) {
            null -> emptyArray()
            is Array<*> -> map { it.toString() }.toTypedArray()
            is Collection<*> -> map { it.toString() }.toTypedArray()
            else -> arrayOf(toString())
        }
    }
}
// endregion
