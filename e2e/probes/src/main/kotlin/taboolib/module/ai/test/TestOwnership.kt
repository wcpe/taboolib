package taboolib.module.ai.test

import org.bukkit.Bukkit
import org.bukkit.World
import org.bukkit.entity.Player
import taboolib.common.platform.function.schedulerService
import taboolib.platform.callGlobal

/**
 * 测试夹具的全局状态取证辅助（与 bukkit-nms-stable 测试包中的实现同源，
 * 因模块隔离无法跨模块复用而保留一份）。
 *
 * 世界名单与在线玩家名单属全局状态：区域化平台（Folia）必须在全局线程读取快照，
 * 普通 Bukkit 保持调用线程直读的旧语义（测试行为不变）。
 */
internal fun snapshotWorlds(): List<World> {
    return if (schedulerService?.isRegionized() == true) {
        callGlobal { Bukkit.getWorlds().toList() }
    } else {
        Bukkit.getWorlds().toList()
    }
}

/** 读取一名在线玩家的引用快照，线程语义同 [snapshotWorlds]。 */
internal fun snapshotOnlinePlayer(): Player? {
    return if (schedulerService?.isRegionized() == true) {
        callGlobal { Bukkit.getOnlinePlayers().firstOrNull() }
    } else {
        Bukkit.getOnlinePlayers().firstOrNull()
    }
}
