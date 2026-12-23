package taboolib.common.platform.function

import taboolib.common.platform.PlatformFactory
import taboolib.common.platform.service.PlatformScheduler

/**
 * 跨平台调度服务，目前只有 Bukkit（含 Folia）提供服务实例。
 *
 * 其它平台上该值为 null，跨平台代码必须判空，需要保底执行时退回 [executorService]。
 * 不要假定它一定存在。
 *
 * 不做进程级记忆化：共享框架模式下服务实例按插件上下文隔离，必须由
 * [PlatformFactory.getServiceOrNull] 每次解析（底层是 ConcurrentHashMap 查找，开销可忽略）。
 * 服务尚未注册时返回 null，不缓存该瞬态结果，下次访问重新查询。
 */
val schedulerService: PlatformScheduler?
    get() = PlatformFactory.getServiceOrNull()
