package taboolib.platform

import taboolib.common.Inject
import taboolib.common.LifeCycle
import taboolib.common.PrimitiveSettings
import taboolib.common.platform.Awake
import taboolib.common.platform.Platform
import taboolib.common.platform.PlatformSide
import taboolib.common.platform.function.pluginId
import taboolib.common.platform.service.PlatformExecutor
import taboolib.common.platform.service.PlatformScheduler
import java.io.Closeable

/**
 * TabooLib
 * taboolib.platform.BukkitExecutor
 *
 * @author sky
 * @since 2021/6/15 11:17 下午
 *
 * 兼容层：保留 [PlatformExecutor] 的 `now`/ENABLE 前队列/`PlatformTask.() -> Unit` 回调语义，
 * 实际调度统一委托给 [schedulerBackend]（Folia 或普通 Bukkit 后端），
 * 不再自带平台分支的调度实现。
 */
@Awake
@Inject
@PlatformSide(Platform.BUKKIT)
class BukkitExecutor : PlatformExecutor {

    private val lock = Any()
    private val pending = ArrayList<PendingTask>()
    private var started = false

    val plugin: BukkitPlugin
        get() = BukkitPlugin.getInstance()

    @Awake(LifeCycle.ENABLE)
    override fun start() {
        val flush: List<PendingTask>
        synchronized(lock) {
            started = true
            flush = ArrayList(pending)
            pending.clear()
        }
        // 提交队列中的任务
        flush.forEach(PendingTask::execute)
        // 启动插件统计
        runCatching {
            val metrics = BukkitMetrics(plugin, "TabooLib-6", 21108, PrimitiveSettings.TABOOLIB_VERSION)
            metrics.addCustomChart(BukkitMetrics.SimplePie("project") { pluginId })
            metrics.addCustomChart(BukkitMetrics.SimplePie("kotlin_version") { PrimitiveSettings.KOTLIN_VERSION })
            metrics.addCustomChart(BukkitMetrics.SimplePie("taboolib_version") { PrimitiveSettings.TABOOLIB_VERSION })
            metrics.addCustomChart(BukkitMetrics.AdvancedPie("install_module") { PrimitiveSettings.INSTALL_MODULES.associateWith { 1 } })
        }
    }

    override fun submit(runnable: PlatformExecutor.PlatformRunnable): PlatformExecutor.PlatformTask {
        val pending = PendingTask(runnable)
        var runNow = false
        synchronized(lock) {
            if (started) {
                runNow = true
            } else {
                this.pending += pending
            }
        }
        if (runNow) {
            pending.execute()
        }
        return pending
    }

    /**
     * 延迟调度的任务载体，同时作为返回给调用方的取消句柄。
     *
     * 取消语义与原实现一致：
     * - 未 ENABLE 时被取消 → 从队列移除，任务永不执行；
     * - 已调度后被取消 → 取消底层调度任务；
     * - `now` 任务是内联执行的，取消为空操作。
     */
    private inner class PendingTask(val runnable: PlatformExecutor.PlatformRunnable) : PlatformExecutor.PlatformTask {

        /** 底层调度任务；now 任务为 null（内联执行，不可取消） */
        @Volatile
        private var liveTask: PlatformScheduler.Task? = null

        @Volatile
        private var cancelled = false

        fun execute() {
            if (runnable.now) {
                // now 语义：在调用线程内联执行，句柄不可取消
                synchronized(this) {
                    if (cancelled) return
                }
                runnable.executor(BukkitPlatformTask { })
                return
            }
            scheduleWith { delay, period, task ->
                val scope = if (runnable.async) schedulerBackend.async() else schedulerBackend.global()
                scope.schedule(delay, period, task)
            }
        }

        /**
         * 通过后端调度任务，并维持原 BukkitRunnable 的自取消语义：
         * 用户回调收到的 [PlatformExecutor.PlatformTask] 取消的就是本次调度本身。
         *
         * 自取消句柄直接引用本 [PendingTask]：回调内取消自己等价于外部取消，
         * 避免了「任务先于句柄发布执行」时周期任务首轮无法自取消的竞态。
         */
        private inline fun scheduleWith(schedule: (Long, Long, Runnable) -> PlatformScheduler.Task) {
            // 旧入口的历史语义：负延时按 0 tick、负周期按单次执行；
            // PlatformScheduler 新契约拒绝负数，兼容层必须先归一化。
            val delay = runnable.delay.coerceAtLeast(0)
            val period = runnable.period.coerceAtLeast(0)
            val handle = schedule(delay, period, Runnable {
                runnable.executor(BukkitPlatformTask { this@PendingTask.cancel() })
            })
            var cancelNow = false
            synchronized(this) {
                if (cancelled) {
                    // 在调度入队之前已被取消（例如 ENABLE 前入队、flush 前取消）
                    cancelNow = true
                } else {
                    liveTask = handle
                }
            }
            if (cancelNow) {
                handle.cancel()
            }
        }

        override fun cancel() {
            synchronized(this) {
                if (cancelled) return
                cancelled = true
                liveTask?.cancel()
            }
        }
    }

    class BukkitPlatformTask(val runnable: Closeable) : PlatformExecutor.PlatformTask {

        override fun cancel() {
            runnable.close()
        }
    }
}
