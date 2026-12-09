package taboolib.e2e

import org.bukkit.Bukkit
import org.bukkit.entity.EntityType
import taboolib.common.Test
import taboolib.common.platform.function.schedulerService
import taboolib.common.platform.function.submitEntityOwned
import taboolib.common.platform.function.supplyEntityOwned
import taboolib.common.platform.function.supplyLocationOwned
import taboolib.common.util.Location
import taboolib.platform.BukkitPlugin
import taboolib.platform.Folia
import taboolib.platform.FoliaExecutor
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Folia 多区域真实竞争端到端探针。
 *
 * 单区域环境下「归属正确」可能只是因为全服只有一个区域线程而偶然成立；
 * 本套件强制构造双区域（出生点附近为 A，+8192 方块处为 B，中间不加载区块使两区域独立），
 * 验证：双区域线程真实存在且并发、归属分发在竞争下不串区、跨区实体迁移后归属跟随。
 *
 * 必须在真实 Folia 服务端运行：Paper 没有区域线程，无法形成多区域。
 */
class TestFoliaMultiRegion : Test() {

    override fun check(): List<Result> {
        if (!Folia.isFolia) {
            return listOf(Unsupported("Folia 多区域竞争探针仅在 Folia 服务器运行"))
        }
        val scheduler = schedulerService
            ?: return listOf(Failure.of("Folia 多区域竞争探针", "PlatformScheduler 服务缺失"))
        val snapshot = try {
            supplyGlobal {
                val world = Bukkit.getWorlds().firstOrNull() ?: error("无已加载世界")
                world to world.spawnLocation
            }
        } catch (ex: Throwable) {
            return listOf(Failure.of("Folia 多区域竞争探针", ex))
        }
        val world = snapshot.first
        val spawn = snapshot.second
        val spawnX = spawn.x
        val spawnZ = spawn.z
        // A 在出生点附近（出生点区块常驻加载）；B 在 +8192 处，中间不加载区块保证区域独立。
        // 坐标全部取自 spawn 数据快照：归属探针不要求实体落地，避免在车道外直读世界状态。
        val y = spawn.y
        val locA = Location(world.name, spawnX, y, spawnZ)
        val locB = Location(world.name, spawnX + 8192, y, spawnZ + 8192)
        val results = ArrayList<Result>()

        // 预备：区块加载必须在归属区域车道；forceLoaded 标记在 Folia 是全局状态操作
        // （服务端直接抛 IllegalStateException 实证），必须在全局车道设置。
        try {
            val chunkAX = spawnX.toInt() shr 4
            val chunkAZ = spawnZ.toInt() shr 4
            val chunkBX = (spawnX + 8192).toInt() shr 4
            val chunkBZ = (spawnZ + 8192).toInt() shr 4
            supplyLocationOwned(locB) {
                world.getChunkAt(chunkBX, chunkBZ)
            }.await()
            supplyLocationOwned(locA) {
                world.getChunkAt(chunkAX, chunkAZ)
            }.await()
            supplyGlobal {
                world.setChunkForceLoaded(chunkBX, chunkBZ, true)
                world.setChunkForceLoaded(chunkAX, chunkAZ, true)
            }
            // 等区域归属在 ticks 中成型
            Thread.sleep(1500)
        } catch (ex: Throwable) {
            return listOf(Failure.of("多区域预备（区块加载）", ex))
        }

        // 区域不等于线程：spottedleaf 调度池每 tick 把区域分发到任意空闲线程，
        // 「同一区域永远同一线程」不成立。多区域成立的正确判据是归属互斥：
        // 在 A 车道内 owns(A)=true 且 owns(B)=false，反之亦然——同区域则互相拥有。
        results += probe("A/B 属于不同区域（归属互斥，多区域成型）") {
            val inA = supplyLocationOwned(locA) {
                scheduler.isOwnedByCurrentThread(locA) to scheduler.isOwnedByCurrentThread(locB)
            }.await()
            val inB = supplyLocationOwned(locB) {
                scheduler.isOwnedByCurrentThread(locB) to scheduler.isOwnedByCurrentThread(locA)
            }.await()
            check(inA.first) { "A 车道不拥有 A 位置" }
            check(inB.first) { "B 车道不拥有 B 位置" }
            check(!inA.second) { "A 车道同时拥有 B 位置：A/B 同属一个区域，多区域未成型" }
            check(!inB.second) { "B 车道同时拥有 A 位置：A/B 同属一个区域，多区域未成型" }
        }

        results += probe("全局车道不拥有任何区域状态") {
            val ownsInGlobal = supplyGlobal {
                scheduler.isOwnedByCurrentThread(locA) || scheduler.isOwnedByCurrentThread(locB)
            }
            check(!ownsInGlobal) { "全局车道不应拥有 A/B 区域位置" }
        }

        results += probe("双区域并发屏障互等（真并发证据）") {
            // 单线程环境下：先入车道的任务阻塞唯一区域线程等待另一路信号，
            // 另一路任务永远排不进，5s 超时失败——故本探针通过即证明真并行。
            val latchA = CountDownLatch(1)
            val latchB = CountDownLatch(1)
            val passA = supplyLocationOwned(locA) {
                latchA.countDown()
                latchB.await(5, TimeUnit.SECONDS)
            }
            val passB = supplyLocationOwned(locB) {
                latchB.countDown()
                latchA.await(5, TimeUnit.SECONDS)
            }
            check(passA.await() && passB.await()) {
                "屏障互等超时：两区域未表现出真并发"
            }
        }

        results += probe("竞争下 200 个混合归属任务全部落在正确区域") {
            val ownershipFailures = AtomicInteger(0)
            val crossOwnership = AtomicInteger(0)
            val futures = (1..200).map { i ->
                val target = if (i % 2 == 0) locA else locB
                val other = if (i % 2 == 0) locB else locA
                supplyLocationOwned(target) {
                    if (!scheduler.isOwnedByCurrentThread(target)) {
                        ownershipFailures.incrementAndGet()
                    }
                    if (scheduler.isOwnedByCurrentThread(other)) {
                        crossOwnership.incrementAndGet()
                    }
                }
            }
            futures.forEach { it.await() }
            check(ownershipFailures.get() == 0) { "存在 ${ownershipFailures.get()} 个任务线程不拥有目标位置" }
            check(crossOwnership.get() == 0) { "存在 ${crossOwnership.get()} 个任务同时拥有对面区域位置（串区）" }
        }

        results += probe("跨区实体传送后归属跟随到 B 区域") {
            // 在 A 车道生成实体，传送至 B 后，实体归属任务必须在 B 区域线程执行
            val entity = supplyLocationOwned(locA) {
                world.spawnEntity(
                    org.bukkit.Location(world, locA.x, locA.y, locA.z),
                    EntityType.ARMOR_STAND,
                )
            }.await()
            try {
                // Folia 区域线程内禁止同步传送（服务端硬性抛错），跨区传送必须 teleportAsync
                supplyEntityOwned(entity) {
                    entity.teleportAsync(org.bukkit.Location(world, locB.x, locB.y, locB.z)).get(10, TimeUnit.SECONDS)
                }.await()
                // 等待归属迁移在 ticks 中完成
                Thread.sleep(1500)
                val migrated = supplyEntityOwned(entity) {
                    scheduler.isOwnedByCurrentThread(locB) && !scheduler.isOwnedByCurrentThread(locA)
                }.await()
                check(migrated) {
                    "跨区迁移后实体归属任务未落在 B 区域（或不拥有 B/仍拥有 A）"
                }
            } finally {
                runCatching {
                    supplyEntityOwned(entity) { entity.remove() }.await()
                }
            }
        }

        results += probe("退役路径在多区域下仍触发 onRetired") {
            val entity = supplyLocationOwned(locB) {
                world.spawnEntity(
                    org.bukkit.Location(world, locB.x, locB.y, locB.z),
                    EntityType.ARMOR_STAND,
                )
            }.await()
            try {
                supplyLocationOwned(locB) { entity.remove() }.await()
                val retired = CountDownLatch(1)
                submitEntityOwned(entity, onRetired = { retired.countDown() }) {
                    error("退役实体任务不应执行")
                }
                check(retired.await(10, TimeUnit.SECONDS)) { "多区域退役实体 onRetired 10s 内未触发" }
            } finally {
                runCatching { supplyEntityOwned(entity) { entity.remove() }.await() }
            }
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

    private fun <T> CompletableFuture<T>.await(): T {
        return get(15, TimeUnit.SECONDS)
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
