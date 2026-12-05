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
import java.util.concurrent.atomic.AtomicReference

// ============================================
// isOwnedByCurrentRegion —— 经 FoliaAdapter 直调
// ============================================

/**
 * 区域归属判断统一走 [FoliaExecutor] 持有的直调适配器，编译期类型安全，无反射。
 * 非 Folia 环境在外层已按 [Folia.isFolia] 短路返回 true，不会触及适配器；
 * 适配器未就绪（非 Folia 误用）时按 true 降级，保持与原实现一致的宽容行为。
 */
private object RegionOwnership {

    fun isOwnedByCurrentRegion(location: Location): Boolean {
        val adapter = FoliaExecutor.adapter() ?: return true
        return adapter.isOwnedByCurrentRegion(location)
    }

    fun isOwnedByCurrentRegion(entity: Entity): Boolean {
        val adapter = FoliaExecutor.adapter() ?: return true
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

    // 延迟或定时执行；用户回调收到的句柄取消的就是本次调度本身（与原实现一致）。
    // handle 由调用线程写入、区域/实体调度线程读取，必须经 AtomicReference 保证跨线程
    // 可见性（任务在 schedule 返回后才触发，回调内读取时引用必然已发布）。
    val self = AtomicReference<PlatformScheduler.Task?>()
    val handle = schedulerBackend.region(toCommonLocation()).schedule(delay, period, Runnable {
        executor(BukkitExecutor.BukkitPlatformTask { self.get()?.cancel() ?: Unit })
    })
    self.set(handle)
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
    val self = AtomicReference<PlatformScheduler.Task?>()
    val handle = schedulerBackend.entity(asSchedulerTarget()).schedule(delay, period, Runnable {
        executor(BukkitExecutor.BukkitPlatformTask { self.get()?.cancel() ?: Unit })
    })
    self.set(handle)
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
