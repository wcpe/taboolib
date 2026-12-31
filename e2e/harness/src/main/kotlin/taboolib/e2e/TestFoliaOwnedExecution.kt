package taboolib.e2e

import org.bukkit.Bukkit
import org.bukkit.entity.EntityType
import taboolib.common.Test
import taboolib.common.platform.function.schedulerService
import taboolib.common.platform.function.submit
import taboolib.common.platform.function.submitEntityOwned
import taboolib.common.platform.function.supplyEntityOwned
import taboolib.common.platform.function.supplyLocationOwned
import taboolib.common.util.Location
import taboolib.common.util.runSync
import taboolib.common.util.sync
import taboolib.platform.BukkitPlugin
import taboolib.platform.Folia
import taboolib.platform.FoliaExecutor
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Folia 归属执行与全局线程语义的端到端探针。
 *
 * 这些断言必须在真实 Folia 服务端运行：Paper 没有区域线程，无法暴露
 * 「区域线程被误认为主线程」和「实体/位置归属任务被投递到全局线程」两类回归。
 */
class TestFoliaOwnedExecution : Test() {

    override fun check(): List<Result> {
        if (!Folia.isFolia) {
            return listOf(Unsupported("Folia 归属执行探针仅在 Folia 服务器运行"))
        }
        val scheduler = schedulerService
            ?: return listOf(Failure.of("Folia 归属执行探针", "PlatformScheduler 服务缺失"))
        // 世界名单与在线玩家名单属于全局状态；这里只取对象快照，实体/世界访问仍放到归属线程。
        val snapshot = try {
            supplyGlobal {
                val world = Bukkit.getWorlds().firstOrNull() ?: error("无已加载世界")
                val spawn = world.spawnLocation
                Triple(world, Location(world.name, spawn.x, spawn.y, spawn.z), Bukkit.getOnlinePlayers().firstOrNull())
            }
        } catch (ex: Throwable) {
            return listOf(Failure.of("Folia 归属执行探针", ex))
        }
        val world = snapshot.first
        val location = snapshot.second
        val onlinePlayer = snapshot.third
        val results = ArrayList<Result>()

        results += probe("PlatformScheduler:isRegionized 在 Folia 为 true") {
            check(scheduler.isRegionized()) { "isRegionized 应为 true" }
        }

        results += probe("submit 默认任务进入全局区域线程") {
            val globalThread = captureGlobalThread()
            val submitThread = captureSubmitThread()
            check(submitThread == globalThread) {
                "submit 线程 ${threadName(submitThread)} 不是全局区域线程 ${threadName(globalThread)}"
            }
        }

        results += probe("位置归属任务在拥有该位置的线程执行") {
            val result = supplyLocationOwned(location) {
                Thread.currentThread() to scheduler.isOwnedByCurrentThread(location)
            }.await()
            check(result.second) { "位置任务线程不拥有目标位置: ${threadName(result.first)}" }
        }

        results += probe("位置归属嵌套调用在已拥有线程内联完成") {
            val nestedInline = supplyLocationOwned(location) {
                val current = Thread.currentThread()
                val inner = supplyLocationOwned(location) { Thread.currentThread() }
                inner.isDone && inner.get(1, TimeUnit.SECONDS) == current
            }.await()
            check(nestedInline) { "已拥有位置时的嵌套 supplyLocationOwned 未同步完成" }
        }

        if (!E2EMcTestkitVerdict.requiresPlayer()) {
            results += Unsupported("实体调度的玩家场景需要在线玩家")
        } else {
            results += probe("实体归属任务在拥有该实体的线程执行") {
                val player = checkNotNull(onlinePlayer) { "Folia 场景需要机器人在线" }
                val result = supplyEntityOwned(player) {
                    Thread.currentThread() to scheduler.isOwnedByCurrentThread(scheduler.targetOf(player))
                }.await()
                check(result.second) { "实体任务线程不拥有目标实体: ${threadName(result.first)}" }
            }

            results += probe("实体归属嵌套调用在已拥有线程内联完成") {
                val player = checkNotNull(onlinePlayer) { "Folia 场景需要机器人在线" }
                val nestedInline = supplyEntityOwned(player) {
                    val current = Thread.currentThread()
                    val inner = supplyEntityOwned(player) { Thread.currentThread() }
                    inner.isDone && inner.get(1, TimeUnit.SECONDS) == current
                }.await()
                check(nestedInline) { "已拥有实体时的嵌套 supplyEntityOwned 未同步完成" }
            }
        }

        results += probe("退役实体归属任务触发 onRetired") {
            val entity = supplyLocationOwned(location) {
                world.spawnEntity(world.spawnLocation, EntityType.ZOMBIE)
            }.await()
            try {
                supplyLocationOwned(location) {
                    entity.remove()
                }.await()
                val retired = CountDownLatch(1)
                submitEntityOwned(entity, onRetired = { retired.countDown() }) {
                    error("退役实体任务不应执行")
                }
                check(retired.await(10, TimeUnit.SECONDS)) { "退役实体 onRetired 10s 内未触发" }
            } finally {
                runCatching {
                    supplyLocationOwned(location) {
                        entity.remove()
                    }.await()
                }
            }
        }

        results += probe("异步线程调用 sync 调度到全局线程") {
            val globalThread = captureGlobalThread()
            val syncThread = sync { Thread.currentThread() }
            check(syncThread == globalThread) {
                "sync 线程 ${threadName(syncThread)} 不是全局区域线程 ${threadName(globalThread)}"
            }
        }

        results += probe("区域线程调用 sync 超时后明确失败") {
            // 确定性构造超时：先用闩锁任务占住全局车道，区域车道内的 sync 必然等不到执行。
            // （多线程 Folia 下全局车道空闲时 sync 可能侥幸成功，环境概率不构成本探针的语义。）
            val blockerEntered = java.util.concurrent.CountDownLatch(1)
            val blockerRelease = java.util.concurrent.CountDownLatch(1)
            taboolib.common.platform.function.submit {
                blockerEntered.countDown()
                blockerRelease.await(10, java.util.concurrent.TimeUnit.SECONDS)
            }
            check(blockerEntered.await(10, java.util.concurrent.TimeUnit.SECONDS)) { "全局车道阻塞任务未进入" }
            try {
                val failure = supplyLocationOwned(location) {
                    runCatching { sync { Thread.currentThread() } }.exceptionOrNull()
                }.await()
                check(failure is IllegalStateException && failure.message?.contains("等待同步任务执行超时") == true) {
                    "区域线程误用 sync 未给出超时诊断: $failure"
                }
            } finally {
                blockerRelease.countDown()
            }
        }

        results += probe("sync 在全局线程明确失败") {
            val failed = CompletableFuture<Boolean>()
            submit {
                failed.complete(runCatching { sync { } }.isFailure)
            }
            check(failed.await()) { "sync 在全局线程未抛出异常" }
        }

        results += probe("runSync 在全局线程直接执行") {
            val direct = CompletableFuture<Boolean>()
            submit {
                val current = Thread.currentThread()
                direct.complete(runSync { Thread.currentThread() } == current)
            }
            check(direct.await()) { "runSync 在全局线程未直接执行" }
        }

        return results
    }

    private fun captureGlobalThread(): Thread {
        return supplyGlobal { Thread.currentThread() }
    }

    private fun <T> supplyGlobal(block: () -> T): T {
        val scheduler = FoliaExecutor.GLOBAL_REGION_SCHEDULER ?: error("GLOBAL_REGION_SCHEDULER 为 null")
        val future = CompletableFuture<T>()
        scheduler.run(BukkitPlugin.getInstance()) {
            try {
                future.complete(block())
            } catch (ex: Throwable) {
                future.completeExceptionally(ex)
            }
        }
        return future.await()
    }

    private fun captureSubmitThread(): Thread {
        val future = CompletableFuture<Thread>()
        submit {
            future.complete(Thread.currentThread())
        }
        return future.await()
    }

    private fun threadName(thread: Thread): String {
        return "${thread.name}@${System.identityHashCode(thread)}"
    }

    private fun <T> CompletableFuture<T>.await(): T {
        return get(10, TimeUnit.SECONDS)
    }

    private fun probe(reason: String, block: () -> Unit): Result {
        return try {
            block()
            Success.of(reason)
        } catch (ex: Throwable) {
            Failure.of(reason, ex)
        }
    }
}
