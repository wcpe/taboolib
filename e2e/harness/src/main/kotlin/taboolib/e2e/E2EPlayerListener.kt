package taboolib.e2e

import org.bukkit.event.player.PlayerJoinEvent
import taboolib.common.Inject
import taboolib.common.platform.event.EventPriority
import taboolib.common.platform.event.SubscribeEvent
import taboolib.common.platform.function.submitEntityOwned

@Inject
object E2EPlayerListener {

    @SubscribeEvent(priority = EventPriority.MONITOR)
    fun onPlayerJoin(event: PlayerJoinEvent) {
        if (!E2EMcTestkitVerdict.requiresPlayer()) return
        val player = event.player
        if (player.name != "TabooProbe") return
        submitEntityOwned(player, delay = 5) {
            player.sendMessage("E2E_READY:${E2EMcTestkitVerdict.scenarioId()}")
            E2EPlugin.markPlayerReady()
        }
    }
}
