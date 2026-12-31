package taboolib.module.nms.test

import org.bukkit.Bukkit
import org.bukkit.World
import org.bukkit.entity.Player
import taboolib.common.platform.function.schedulerService
import taboolib.platform.callGlobal

/**
 * 测试夹具的全局状态取证辅助。
 *
 * 世界名单与在线玩家名单属全局状态：区域化平台（Folia）必须在全局线程读取快照，
 * 普通 Bukkit 保持调用线程直读的旧语义（测试行为不变）。
 * 快照取出的 World/Player 仅作对象引用传递，实际实体与世界访问仍须在归属线程进行。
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
