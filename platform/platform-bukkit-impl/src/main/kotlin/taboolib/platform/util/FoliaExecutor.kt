package taboolib.platform.util

import org.bukkit.Chunk
import org.bukkit.Location
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.entity.Entity
import taboolib.common.platform.function.submit as submitPlatform
import taboolib.common.platform.service.PlatformExecutor
import taboolib.common.platform.service.PlatformScheduler
import taboolib.platform.BukkitExecutor
import taboolib.platform.Folia
import taboolib.platform.FoliaExecutor
import taboolib.platform.asSchedulerTarget
import taboolib.platform.schedulerBackend
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException

// ============================================
// isOwnedByCurrentRegion —— 经 FoliaAdapter 直调
// ============================================

/**
 * 区域归属判断统一走 [FoliaExecutor] 持有的直调适配器，编译期类型安全，无反射。
 * 非 Folia 环境在外层已按 [Folia.isFolia] 短路返回 true，不会触及适配器。
 * 真 Folia 环境下适配器缺失说明打包或类加载链已损坏；此时必须失败留声，
 * 不能误判为「当前线程拥有区域」而在错误线程直接执行。
 */
private object RegionOwnership {

    fun isOwnedByCurrentRegion(location: Location): Boolean {
        val adapter = FoliaExecutor.adapter()
            ?: throw IllegalStateException("Folia 适配器未就绪：无法判断区域归属，可能是打包缺失或类加载失败", FoliaExecutor.adapterError())
        return adapter.isOwnedByCurrentRegion(location)
    }

    fun isOwnedByCurrentRegion(entity: Entity): Boolean {
        val adapter = FoliaExecutor.adapter()
            ?: throw IllegalStateException("Folia 适配器未就绪：无法判断区域归属，可能是打包缺失或类加载失败", FoliaExecutor.adapterError())
        return adapter.isOwnedByCurrentRegion(entity)
    }
}

// ============================================
// Location 扩展函数
// ============================================

/**
 * 在指定位置所属的 Folia 区域线程中执行回调并返回结果。
 */
fun <T> Location.callRegion(executor: () -> T): T {
    if (isOwnedByCurrentRegion()) {
        return callDirect(executor)
    }
    val future = CompletableFuture<T>()
    schedulerBackend.region(toCommonLocation()).schedule(0, 0, Runnable {
        future.completeWith(executor)
    })
    return future.awaitResult()
}

/**
 * 在指定位置执行一个任务（支持 Folia 区域调度）
 *
 * @param executor 任务
 * @param useScheduler 在非 Folia 环境下是否使用调度器（默认 true）
 */
@JvmOverloads
fun Location.runTask(executor: Runnable, useScheduler: Boolean = true): PlatformExecutor.PlatformTask {
    // 如果不是 Folia 环境
    if (!Folia.isFolia) {
        return if (useScheduler) {
            submitPlatform(now = false, async = false, delay = 0, period = 0) { executor.run() }
        } else {
            executor.run()
            BukkitExecutor.BukkitPlatformTask { }
        }
    }

    // Folia 环境下，通过区域调度后端在指定位置执行
    val task = schedulerBackend.region(toCommonLocation()).schedule(0, 0, Runnable { executor.run() })
    return BukkitExecutor.BukkitPlatformTask { task.cancel() }
}

/**
 * 在指定位置注册一个调度器（支持 Folia 区域调度）
 *
 * @param now 是否立即执行
 * @param async 是否异步执行（如果为 true，将使用全局调度器）
 * @param delay 延迟执行时间（tick）
 * @param period 重复执行时间（tick）
 * @param useScheduler 在非 Folia 环境下是否使用调度器（默认 true）
 * @param executor 调度器具体行为
 */
@JvmOverloads
fun Location.submit(
    now: Boolean = false,
    async: Boolean = false,
    delay: Long = 0,
    period: Long = 0,
    useScheduler: Boolean = true,
    executor: PlatformExecutor.PlatformTask.() -> Unit,
): PlatformExecutor.PlatformTask {
    // 如果不是 Folia 环境
    if (!Folia.isFolia) {
        return if (useScheduler || async) {
            submitPlatform(now, async, delay, period, executor)
        } else {
            val task = BukkitExecutor.BukkitPlatformTask { }
            if (now) {
                executor(task)
            }
            task
        }
    }

    // 如果是异步执行，使用原来的 submit
    if (async) {
        return submitPlatform(now, async, delay, period, executor)
    }

    // Folia 环境下，通过区域调度后端在指定位置执行
    if (now) {
        // 立即执行
        val task = BukkitExecutor.BukkitPlatformTask { }
        executor(task)
        return task
    }

    // 延迟或定时执行；用户回调收到的句柄取消的就是本次调度本身（与原实现一致）
    val handle = scheduleWithSelfCancel(schedulerBackend.region(toCommonLocation()), delay, period, executor)
    return BukkitExecutor.BukkitPlatformTask { handle.cancel() }
}

// ============================================
// Entity 扩展函数
// ============================================

/**
 * 在实体所属的 Folia 实体线程中执行回调并返回结果。
 */
fun <T> Entity.callRegion(executor: () -> T): T {
    if (isOwnedByCurrentRegion()) {
        return callDirect(executor)
    }
    val future = CompletableFuture<T>()
    schedulerBackend.entity(asSchedulerTarget(), {
        future.completeExceptionally(IllegalStateException("Entity scheduler retired."))
    }).schedule(0, 0, Runnable {
        future.completeWith(executor)
    })
    return future.awaitResult()
}

/**
 * 在实体所在位置执行一个任务（Folia 安全）
 *
 * @param executor 任务
 * @param useScheduler 在非 Folia 环境下是否使用调度器（默认 true）
 */
@JvmOverloads
fun Entity.runTask(executor: Runnable, useScheduler: Boolean = true): PlatformExecutor.PlatformTask {
    // 如果不是 Folia 环境
    if (!Folia.isFolia) {
        return if (useScheduler) {
            submitPlatform(now = false, async = false, delay = 0, period = 0) { executor.run() }
        } else {
            executor.run()
            BukkitExecutor.BukkitPlatformTask { }
        }
    }

    // Folia 环境下，通过实体调度后端执行
    val task = schedulerBackend.entity(asSchedulerTarget()).schedule(0, 0, Runnable { executor.run() })
    return BukkitExecutor.BukkitPlatformTask { task.cancel() }
}

/**
 * 在实体所在位置注册一个调度器（Folia 安全）
 *
 * @param now 是否立即执行
 * @param async 是否异步执行
 * @param delay 延迟执行时间（tick）
 * @param period 重复执行时间（tick）
 * @param useScheduler 在非 Folia 环境下是否使用调度器（默认 true）
 * @param executor 调度器具体行为
 */
@JvmOverloads
fun Entity.submit(
    now: Boolean = false,
    async: Boolean = false,
    delay: Long = 0,
    period: Long = 0,
    useScheduler: Boolean = true,
    executor: PlatformExecutor.PlatformTask.() -> Unit,
): PlatformExecutor.PlatformTask {
    // 如果不是 Folia 环境
    if (!Folia.isFolia) {
        return if (useScheduler || async) {
            submitPlatform(now, async, delay, period, executor)
        } else {
            val task = BukkitExecutor.BukkitPlatformTask { }
            if (now) {
                executor(task)
            }
            task
        }
    }

    // 如果是异步执行，使用原来的 submit
    if (async) {
        return submitPlatform(now, async, delay, period, executor)
    }

    // Folia 环境下，通过实体调度后端执行
    if (now) {
        // 立即执行
        val task = BukkitExecutor.BukkitPlatformTask { }
        executor(task)
        return task
    }

    // 延迟或定时执行；用户回调收到的句柄取消的就是本次调度本身（与原实现一致）
    val handle = scheduleWithSelfCancel(schedulerBackend.entity(asSchedulerTarget()), delay, period, executor)
    return BukkitExecutor.BukkitPlatformTask { handle.cancel() }
}

// ============================================
// Block 扩展函数
// ============================================

/**
 * 在方块所属的 Folia 区域线程中执行回调并返回结果。
 */
fun <T> Block.callRegion(executor: () -> T): T {
    return location.callRegion(executor)
}

/**
 * 在方块所在位置执行一个任务（Folia 安全）
 *
 * @param executor 任务
 * @param useScheduler 在非 Folia 环境下是否使用调度器（默认 true）
 */
@JvmOverloads
fun Block.runTask(executor: Runnable, useScheduler: Boolean = true): PlatformExecutor.PlatformTask {
    return location.runTask(executor, useScheduler)
}

/**
 * 在方块所在位置注册一个调度器（Folia 安全）
 *
 * @param now 是否立即执行
 * @param async 是否异步执行
 * @param delay 延迟执行时间（tick）
 * @param period 重复执行时间（tick）
 * @param useScheduler 在非 Folia 环境下是否使用调度器（默认 true）
 * @param executor 调度器具体行为
 */
@JvmOverloads
fun Block.submit(
    now: Boolean = false,
    async: Boolean = false,
    delay: Long = 0,
    period: Long = 0,
    useScheduler: Boolean = true,
    executor: PlatformExecutor.PlatformTask.() -> Unit,
): PlatformExecutor.PlatformTask {
    return location.submit(now, async, delay, period, useScheduler, executor)
}

// ============================================
// Chunk 扩展函数
// ============================================

/**
 * 在区块中心所属的 Folia 区域线程中执行回调并返回结果。
 */
fun <T> Chunk.callRegion(executor: () -> T): T {
    return Location(world, (x shl 4) + 8.0, 64.0, (z shl 4) + 8.0).callRegion(executor)
}

/**
 * 在区块中心位置执行一个任务（Folia 安全）
 *
 * @param executor 任务
 * @param useScheduler 在非 Folia 环境下是否使用调度器（默认 true）
 */
@JvmOverloads
fun Chunk.runTask(executor: Runnable, useScheduler: Boolean = true): PlatformExecutor.PlatformTask {
    val location = Location(world, (x shl 4) + 8.0, 64.0, (z shl 4) + 8.0)
    return location.runTask(executor, useScheduler)
}

/**
 * 在区块中心位置注册一个调度器（Folia 安全）
 *
 * @param now 是否立即执行
 * @param async 是否异步执行
 * @param delay 延迟执行时间（tick）
 * @param period 重复执行时间（tick）
 * @param useScheduler 在非 Folia 环境下是否使用调度器（默认 true）
 * @param executor 调度器具体行为
 */
@JvmOverloads
fun Chunk.submit(
    now: Boolean = false,
    async: Boolean = false,
    delay: Long = 0,
    period: Long = 0,
    useScheduler: Boolean = true,
    executor: PlatformExecutor.PlatformTask.() -> Unit,
): PlatformExecutor.PlatformTask {
    val location = Location(world, (x shl 4) + 8.0, 64.0, (z shl 4) + 8.0)
    return location.submit(now, async, delay, period, useScheduler, executor)
}

// ============================================
// World 扩展函数（坐标）
// ============================================

/**
 * 在指定世界坐标所属的 Folia 区域线程中执行回调并返回结果。
 */
fun <T> World.callRegion(x: Double, z: Double, executor: () -> T): T {
    return Location(this, x, 64.0, z).callRegion(executor)
}

/**
 * 在指定世界方块坐标所属的 Folia 区域线程中执行回调并返回结果。
 */
fun <T> World.callRegion(x: Int, y: Int, z: Int, executor: () -> T): T {
    return Location(this, x.toDouble(), y.toDouble(), z.toDouble()).callRegion(executor)
}

/**
 * 在指定世界坐标执行一个任务（Folia 安全）
 *
 * @param x X 坐标
 * @param z Z 坐标
 * @param executor 任务
 * @param useScheduler 在非 Folia 环境下是否使用调度器（默认 true）
 */
@JvmOverloads
fun World.runTask(x: Double, z: Double, executor: Runnable, useScheduler: Boolean = true): PlatformExecutor.PlatformTask {
    val location = Location(this, x, 64.0, z)
    return location.runTask(executor, useScheduler)
}

/**
 * 在指定世界坐标注册一个调度器（Folia 安全）
 *
 * @param x X 坐标
 * @param z Z 坐标
 * @param now 是否立即执行
 * @param async 是否异步执行
 * @param delay 延迟执行时间（tick）
 * @param period 重复执行时间（tick）
 * @param useScheduler 在非 Folia 环境下是否使用调度器（默认 true）
 * @param executor 调度器具体行为
 */
@JvmOverloads
fun World.submit(
    x: Double,
    z: Double,
    now: Boolean = false,
    async: Boolean = false,
    delay: Long = 0,
    period: Long = 0,
    useScheduler: Boolean = true,
    executor: PlatformExecutor.PlatformTask.() -> Unit,
): PlatformExecutor.PlatformTask {
    val location = Location(this, x, 64.0, z)
    return location.submit(now, async, delay, period, useScheduler, executor)
}

// ============================================
// 内部工具
// ============================================

private fun <T> callDirect(executor: () -> T): T {
    return executor()
}

/**
 * 以旧入口语义提交任务并提供一个可在回调内安全自取消的句柄。
 *
 * 负数在这里归一化：负延时按 0 tick、负周期按单次执行（与原 Folia 分支一致）；
 * 回调可能早于 schedule 返回在别的线程触发，因此不能依赖「先拿到返回值再写引用」
 * 的竞态假设，统一经 [SelfCancellingTask] 在 attach 后补取消。
 */
private fun scheduleWithSelfCancel(
    scope: PlatformScheduler.Scope,
    delay: Long,
    period: Long,
    executor: PlatformExecutor.PlatformTask.() -> Unit,
): PlatformScheduler.Task {
    val self = SelfCancellingTask()
    val handle = scope.schedule(delay.coerceAtLeast(0), period.coerceAtLeast(0), Runnable {
        executor(BukkitExecutor.BukkitPlatformTask { self.cancel() })
    })
    self.attach(handle)
    return self
}

private class SelfCancellingTask : PlatformScheduler.Task {

    private val lock = Any()
    private var delegate: PlatformScheduler.Task? = null
    private var cancelled = false

    fun attach(task: PlatformScheduler.Task) {
        var cancelNow = false
        synchronized(lock) {
            if (cancelled) {
                cancelNow = true
            } else {
                delegate = task
            }
        }
        if (cancelNow) {
            task.cancel()
        }
    }

    override fun cancel() {
        val task: PlatformScheduler.Task?
        synchronized(lock) {
            if (cancelled) return
            cancelled = true
            task = delegate
        }
        task?.cancel()
    }
}

private fun Location.isOwnedByCurrentRegion(): Boolean {
    if (!Folia.isFolia) {
        return true
    }
    return RegionOwnership.isOwnedByCurrentRegion(this)
}

private fun Entity.isOwnedByCurrentRegion(): Boolean {
    if (!Folia.isFolia) {
        return true
    }
    return RegionOwnership.isOwnedByCurrentRegion(this)
}

/** 把 Bukkit Location 转成后端调度服务使用的通用 Location（世界名 + 坐标 + 朝向）。 */
private fun Location.toCommonLocation(): taboolib.common.util.Location {
    return taboolib.common.util.Location(world?.name, x, y, z, yaw, pitch)
}

private fun <T> CompletableFuture<T>.completeWith(executor: () -> T) {
    try {
        complete(executor())
    } catch (throwable: Throwable) {
        completeExceptionally(throwable)
    }
}

private fun <T> CompletableFuture<T>.awaitResult(): T {
    try {
        return get()
    } catch (exception: InterruptedException) {
        Thread.currentThread().interrupt()
        throw RuntimeException(exception)
    } catch (exception: ExecutionException) {
        val cause = exception.cause
        if (cause is RuntimeException) {
            throw cause
        }
        if (cause is Error) {
            throw cause
        }
        throw RuntimeException(cause)
    }
}
