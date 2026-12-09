package taboolib.common.platform.function

import taboolib.common.util.unsafeLazy

/**
 * 获取当前插件名称
 */
val pluginId by unsafeLazy { ioService.pluginId }

/**
 * 获取当前插件版本
 */
val pluginVersion by unsafeLazy { ioService.pluginVersion }

/**
 * 当前是否在服务器 tick 线程中运行。旧 Bukkit 为主线程；Folia 下任一区域或全局 tick 线程。
 * 需要判断全局状态所有权时使用 [isGlobalThread]，需要实体/位置所有权时使用归属执行 API。
 */
inline val isPrimaryThread: Boolean
    get() = ioService.isPrimaryThread

/**
 * 当前是否在全局调度线程。Folia 下只有全局区域线程返回 true；
 * 无区域模型的平台与 [isPrimaryThread] 相同。
 */
inline val isGlobalThread: Boolean
    get() = ioService.isGlobalThread
