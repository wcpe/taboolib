package taboolib.common.platform.command

import taboolib.common.platform.ProxyPlayer
import taboolib.common.platform.function.onlinePlayers

@Deprecated("请按节点名称读取参数", ReplaceWith("int(id)"))
fun <T> CommandContext<T>.int(offset: Int): Int {
    return args()[index + offset].toInt()
}

@Deprecated("请按节点名称读取参数", ReplaceWith("int(id)"))
fun <T> CommandContext<T>.intAt(index: Int): Int {
    return args()[index].toInt()
}

@Deprecated("请按节点名称读取参数", ReplaceWith("double(id)"))
fun <T> CommandContext<T>.double(offset: Int): Double {
    return args()[index + offset].toDouble()
}

@Deprecated("请按节点名称读取参数", ReplaceWith("double(id)"))
fun <T> CommandContext<T>.doubleAt(index: Int): Double {
    return args()[index].toDouble()
}

@Deprecated("请按节点名称读取参数", ReplaceWith("bool(id)"))
fun <T> CommandContext<T>.bool(offset: Int): Boolean {
    return args()[index + offset].toBooleanStrict()
}

@Deprecated("请按节点名称读取参数", ReplaceWith("bool(id)"))
fun <T> CommandContext<T>.boolAt(index: Int): Boolean {
    return args()[index].toBoolean()
}

@Deprecated("请按节点名称读取参数", ReplaceWith("player(id)"))
fun <T> CommandContext<T>.player(offset: Int): ProxyPlayer {
    return onlinePlayers().first { it.name == args()[index + offset] }
}

@Deprecated("请按节点名称读取参数", ReplaceWith("player(id)"))
fun <T> CommandContext<T>.playerAt(index: Int): ProxyPlayer {
    return onlinePlayers().first { it.name == args()[index] }
}