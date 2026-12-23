package taboolib.platform

import io.papermc.paper.threadedregions.scheduler.EntityScheduler
import io.papermc.paper.threadedregions.scheduler.ScheduledTask
import org.bukkit.plugin.Plugin
import taboolib.common.platform.service.PlatformScheduler
import taboolib.common.platform.service.PlatformScheduler.EntityTarget
import taboolib.common.platform.service.PlatformScheduler.Scope
import taboolib.common.platform.service.PlatformScheduler.Task
import taboolib.common.util.Location
import java.util.concurrent.TimeUnit.MILLISECONDS

/**
 * 只在 Folia 上装配，调度和取消均使用公开 API。
 *
 * 调度器实例统一取自 [FoliaExecutor]：主源集因 org.bukkit.Bukkit 被 ptms core 旧版遮蔽
 * 而无法直接调用 getGlobalRegionScheduler 之类的方法，[FoliaExecutor] 已在静态初始化时
 * 经独立 folia 源码集的直调实现取好（编译期类型安全，热路径无反射）。
 */
internal class FoliaSchedulerBackend : PlatformScheduler {

    private val globalScheduler
        get() = FoliaExecutor.GLOBAL_REGION_SCHEDULER ?: error("Folia 全局区域调度器未初始化")

    private val asyncScheduler
        get() = FoliaExecutor.ASYNC_SCHEDULER ?: error("Folia 异步调度器未初始化")

    private val regionScheduler
        get() = FoliaExecutor.REGION_SCHEDULER ?: error("Folia 区域调度器未初始化")

    private val globalScope = Scope { delay, period, task ->
        val plugin = BukkitPlugin.getInstance()
        val scheduler = globalScheduler
        // 捕获提交方插件上下文，执行线程上恢复（共享框架模式下防止串上下文）
        val contextualTask = task.withPluginContext()
        val handle = when {
            period > 0 -> scheduler.runAtFixedRate(plugin, { contextualTask.run() }, delay.coerceAtLeast(1), period)
            delay > 0 -> scheduler.runDelayed(plugin, { contextualTask.run() }, delay)
            else -> scheduler.run(plugin) { contextualTask.run() }
        }
        Task { handle.cancel() }
    }

    private val asyncScope = Scope { delay, period, task ->
        val plugin = BukkitPlugin.getInstance()
        val scheduler = asyncScheduler
        val contextualTask = task.withPluginContext()
        val handle = when {
            // Folia 的异步调度要求初始延时大于零，delay 为 0 时按最早的一毫秒处理
            period > 0 -> scheduler.runAtFixedRate(plugin, { contextualTask.run() }, millis(delay.coerceAtLeast(1)), millis(period), MILLISECONDS)
            delay > 0 -> scheduler.runDelayed(plugin, { contextualTask.run() }, millis(delay), MILLISECONDS)
            else -> scheduler.runNow(plugin) { contextualTask.run() }
        }
        Task { handle.cancel() }
    }

    override fun global(): Scope = globalScope

    override fun async(): Scope = asyncScope

    override fun isRegionized(): Boolean = true

    override fun region(location: Location): Scope {
        val target = location.requireBukkitLocation()
        return Scope { delay, period, task ->
            val plugin = BukkitPlugin.getInstance()
            val scheduler = regionScheduler
            val contextualTask = task.withPluginContext()
            val handle = when {
                period > 0 -> scheduler.runAtFixedRate(plugin, target, { contextualTask.run() }, delay.coerceAtLeast(1), period)
                delay > 0 -> scheduler.runDelayed(plugin, target, { contextualTask.run() }, delay)
                else -> scheduler.run(plugin, target) { contextualTask.run() }
            }
            Task { handle.cancel() }
        }
    }

    override fun targetOf(entity: Any): EntityTarget = bukkitTargetOf(entity)

    // 归属判断直调适配器（编译期类型安全，无反射）：已退役/已移除的实体不属于任何区域，
    // isOwnedByCurrentRegion 返回 false，调用方自然落入投递路径触发退休回调。
    override fun isOwnedByCurrentThread(target: EntityTarget): Boolean {
        return foliaAdapter().isOwnedByCurrentRegion(target.requireBukkitEntity())
    }

    override fun isOwnedByCurrentThread(location: Location): Boolean {
        return foliaAdapter().isOwnedByCurrentRegion(location.requireBukkitLocation())
    }

    override fun entity(target: EntityTarget, onRetired: Runnable?): Scope {
        val scheduler = FoliaExecutor.getEntityScheduler(target.requireBukkitEntity())
        return Scope { delay, period, task ->
            submitEntityTask(scheduler, BukkitPlugin.getInstance(), delay, period, task.withPluginContext(), onRetired)
        }
    }

    private fun millis(ticks: Long): Long = Math.multiplyExact(ticks, 50L)

    internal companion object {

        /**
         * 向实体调度器提交任务。
         *
         * 调度器已退休时 `run` / `runDelayed` / `runAtFixedRate` 返回 null 且不会触发任何回调，
         * 这里补发一次退休通知以兑现 [PlatformScheduler.entity] 的契约；实体在任务入队后才
         * 失效的正常路径由调度器自身触发退休回调，不重复通知。
         */
        internal fun submitEntityTask(scheduler: EntityScheduler, plugin: Plugin, delay: Long, period: Long, task: Runnable, onRetired: Runnable?): Task {
            val handle: ScheduledTask? = when {
                period > 0 -> scheduler.runAtFixedRate(plugin, { task.run() }, onRetired, delay.coerceAtLeast(1), period)
                delay > 0 -> scheduler.runDelayed(plugin, { task.run() }, onRetired, delay)
                else -> scheduler.run(plugin, { task.run() }, onRetired)
            }
            if (handle == null) {
                onRetired?.run()
            }
            return handle?.let { Task { it.cancel() } } ?: Task { }
        }
    }
}

/** 跨平台位置转为 Bukkit 位置快照，世界必须已加载（与区域调度的校验口径一致）。 */
private fun Location.requireBukkitLocation(): org.bukkit.Location {
    return org.bukkit.Location(requireBukkitWorld(), x, y, z, yaw, pitch)
}

/**
 * 获取 Folia 直调适配器；未就绪时抛出带明确信息的异常。
 * 后端只在 Folia 环境装配，正常不会走到这里——抛出表示探测或初始化存在缺陷。
 */
private fun foliaAdapter(): FoliaAdapter {
    return FoliaExecutor.adapter()
        ?: throw IllegalStateException(
            "Folia 适配器未就绪：当前不是 Folia 环境却走了归属调度路径，或适配器初始化失败",
            FoliaExecutor.adapterError(),
        )
}
