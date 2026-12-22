package taboolib.platform

import org.bukkit.Bukkit
import org.bukkit.World
import org.bukkit.scheduler.BukkitRunnable
import taboolib.common.Inject
import taboolib.common.platform.Awake
import taboolib.common.platform.Platform
import taboolib.common.platform.PlatformSide
import taboolib.common.platform.service.PlatformScheduler
import taboolib.common.platform.service.PlatformScheduler.EntityTarget
import taboolib.common.platform.service.PlatformScheduler.Scope
import taboolib.common.platform.service.PlatformScheduler.Task
import taboolib.common.util.Location

/** 单一注册入口；初始化时选定后端，之后只委托给它。 */
@Awake
@Inject
@PlatformSide(Platform.BUKKIT)
class BukkitPlatformScheduler : PlatformScheduler by schedulerBackend

/**
 * 全局唯一的调度后端实例。
 *
 * 所有调度通路（[BukkitPlatformScheduler] 服务、[BukkitExecutor] 兼容层、
 * util/FoliaExecutor.kt 的位置/实体扩展）共享同一实例，保证 Folia 的调度
 * 语义（tick 换算、延时下限、退休契约）只有一份实现。
 */
internal val schedulerBackend: PlatformScheduler =
    if (Folia.isFolia) FoliaSchedulerBackend() else BukkitSchedulerBackend()

// 实体调度目标的创建/校验/解包已分离到 BukkitEntityTarget.kt——
// 该层纯逻辑与后端选择（schedulerBackend，依赖 Folia 探测）无关，分离后可独立加载与测试。

internal fun Location.requireBukkitWorld(): World {
    return requireNotNull(world?.let(Bukkit::getWorld)) { "区域调度位置必须指定已加载的世界：$world" }
}

internal class BukkitSchedulerBackend : PlatformScheduler {

    private val mainScope = Scope { delay, period, task -> submit(delay, period, false, task) }
    private val asyncScope = Scope { delay, period, task -> submit(delay, period, true, task) }

    override fun global(): Scope = mainScope

    override fun async(): Scope = asyncScope

    override fun region(location: Location): Scope {
        // 普通 Bukkit 没有区域划分，位置只用于校验世界可用，任务统一交给主线程
        location.requireBukkitWorld()
        return mainScope
    }

    override fun targetOf(entity: Any): EntityTarget = bukkitTargetOf(entity)

    // 普通 Bukkit 没有区域概念，一切归属主线程：主线程拥有一切实体与位置，其余线程均不拥有。
    // 与旧 runSync 的主线程直执语义一致，与实体是否存活无关（旧语义下没有退役概念）。
    override fun isOwnedByCurrentThread(target: EntityTarget): Boolean = Bukkit.isPrimaryThread()

    override fun isOwnedByCurrentThread(location: Location): Boolean = Bukkit.isPrimaryThread()

    override fun entity(target: EntityTarget, onRetired: Runnable?): Scope {
        val entity = target.requireBukkitEntity()
        return Scope { delay, period, task ->
            val contextualTask = task.withPluginContext()
            val work = object : BukkitRunnable() {
                override fun run() {
                    if (entity.isValid) {
                        contextualTask.run()
                    } else {
                        cancel()
                        onRetired?.run()
                    }
                }
            }
            val handle = when {
                period > 0 -> work.runTaskTimer(BukkitPlugin.getInstance(), delay, period)
                delay > 0 -> work.runTaskLater(BukkitPlugin.getInstance(), delay)
                else -> work.runTask(BukkitPlugin.getInstance())
            }
            Task { handle.cancel() }
        }
    }

    private fun submit(delay: Long, period: Long, async: Boolean, task: Runnable): Task {
        // 捕获提交方插件上下文，执行线程上恢复（共享框架模式下防止串上下文）
        val contextualTask = task.withPluginContext()
        val plugin = BukkitPlugin.getInstance()
        val scheduler = plugin.server.scheduler
        val handle = if (async) {
            when {
                period > 0 -> scheduler.runTaskTimerAsynchronously(plugin, contextualTask, delay, period)
                delay > 0 -> scheduler.runTaskLaterAsynchronously(plugin, contextualTask, delay)
                else -> scheduler.runTaskAsynchronously(plugin, contextualTask)
            }
        } else {
            when {
                period > 0 -> scheduler.runTaskTimer(plugin, contextualTask, delay, period)
                delay > 0 -> scheduler.runTaskLater(plugin, contextualTask, delay)
                else -> scheduler.runTask(plugin, contextualTask)
            }
        }
        return Task { handle.cancel() }
    }
}
