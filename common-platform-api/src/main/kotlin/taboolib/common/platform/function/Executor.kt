package taboolib.common.platform.function

import taboolib.common.platform.PlatformFactory
import taboolib.common.platform.service.PlatformExecutor
import taboolib.common.util.unsafeLazy

val executorService by unsafeLazy { PlatformFactory.getService<PlatformExecutor>() }

/**
 * 释放在预备阶段的调度器计划
 * 这个方法只能执行一次且必须执行
 */
fun startExecutor() {
    executorService.start()
}

/**
 * 执行一个任务
 */
fun runTask(executor: Runnable): PlatformExecutor.PlatformTask {
    return executorService.submit(PlatformExecutor.PlatformRunnable(now = false, async = false, delay = 0, period = 0) { executor.run() })
}

/**
 * 注册一个调度器
 *
 * Folia 语义：`async = false` 时任务在全局区域线程执行，只能访问在线玩家名单、
 * 计分板等全局状态或纯内存逻辑；不得访问实体、方块、区块等区域状态。此类操作应使用
 * `submitEntityOwned` / `submitLocationOwned`（或 supply 变体）按目标归属执行。
 *
 * `now = true` 的历史语义为「在调用线程内联直接执行」：不做任何线程归属检查，
 * 句柄亦不可取消。在 Folia 上若调用线程不拥有任务访问的目标状态，后果由调用方承担——
 * 需要归属保证的场景应改用 `submitEntityOwned` / `submitLocationOwned`。
 *
 * @param now 是否在调用线程内联立即执行（不做归属检查，见上文）
 * @param async 是否异步执行
 * @param delay 延迟执行时间
 * @param period 重复执行时间
 * @param executor 调度器具体行为
 */
@JvmOverloads
fun submit(
    now: Boolean = false,
    async: Boolean = false,
    delay: Long = 0,
    period: Long = 0,
    executor: PlatformExecutor.PlatformTask.() -> Unit,
): PlatformExecutor.PlatformTask {
    return executorService.submit(PlatformExecutor.PlatformRunnable(now, async, delay, period, executor))
}

/**
 * 注册一个异步执行的调度器
 *
 * @param now 是否立即执行
 * @param delay 延迟执行时间
 * @param period 重复执行时间
 * @param executor 调度器具体行为
 */
@JvmOverloads
fun submitAsync(
    now: Boolean = false,
    delay: Long = 0,
    period: Long = 0,
    executor: PlatformExecutor.PlatformTask.() -> Unit,
): PlatformExecutor.PlatformTask {
    return executorService.submit(PlatformExecutor.PlatformRunnable(now, true, delay, period, executor))
}