package taboolib.e2e

import org.bukkit.event.player.PlayerCommandPreprocessEvent
import taboolib.common.Inject
import taboolib.common.platform.event.SubscribeEvent
import java.util.concurrent.CompletableFuture

/** 仅接受本次原生机器人在收到动作栏后发出的命令，直接读取服务端的快捷栏状态。 */
@Inject
object E2EProbeListener {

    val receipt = CompletableFuture<Boolean>()

    @SubscribeEvent
    fun onConfirm(event: PlayerCommandPreprocessEvent) {
        if (!E2EMcTestkitVerdict.requiresPlayer() || event.message != "/tbprobe") return
        if (event.player.name != "TabooProbe") return
        event.isCancelled = true
        receipt.complete(event.player.inventory.heldItemSlot == 5)
    }
}
