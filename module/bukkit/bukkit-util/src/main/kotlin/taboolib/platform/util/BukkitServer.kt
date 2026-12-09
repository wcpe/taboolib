package taboolib.platform.util

import org.bukkit.Bukkit
import org.bukkit.entity.Player
import org.tabooproject.reflex.Reflex.Companion.getProperty

/**
 * 获取所有在线玩家。
 *
 * 线程归属：在线玩家名单属全局状态。Folia 下应当在全局线程读取
 * （经 `submit`/`sync` 或 callGlobal 切入）；本函数保持调用线程直读的旧语义，
 * 线程合规由调用方负责。普通 Bukkit 任意线程读取行为不变。
 */
val onlinePlayers: List<Player>
    get() = Bukkit.getOnlinePlayers().toList()

/**
 * 将数据作为字符串发送给所有玩家和控制台。
 *
 * 线程归属：广播遍历在线玩家名单属全局状态。Folia 下应当在全局线程调用；
 * 本函数保持调用线程直执的旧语义，线程合规由调用方负责。普通 Bukkit 语义不变。
 */
fun Any?.broadcast() = Bukkit.broadcastMessage(toString())