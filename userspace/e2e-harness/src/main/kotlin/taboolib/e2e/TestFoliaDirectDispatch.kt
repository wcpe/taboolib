package taboolib.e2e

import org.bukkit.Bukkit
import taboolib.common.Test
import taboolib.platform.Folia
import taboolib.platform.FoliaExecutor
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Folia 直调适配的端到端探针。
 *
 * 只在真实 Folia 服务器上有意义；在 Paper/其他环境全部返回 Unsupported（跳过），
 * 不污染 Paper 矩阵。验证的正是独立源码集直调改动引入的核心风险点：
 *
 * 1. [FoliaExecutor] 静态块能通过 Class.forName 加载 FoliaAdapterImpl 并实例化（类加载链路）；
 * 2. 三个全局/区域/异步调度器字段被填入真实实例（非 null）；
 * 3. 实体/区域归属等公开 API 直调可用（编译期类型安全在运行时的兑现）；
 * 4. 区域调度端到端可提交并执行（直调结果确实连接到真实调度器）。
 */
class TestFoliaDirectDispatch : Test() {

    override fun check(): List<Result> {
        if (!Folia.isFolia) {
            return listOf(Unsupported("Folia 直调探针仅在 Folia 服务器运行"))
        }
        val results = ArrayList<Result>()

        // 1. 调度器字段非空 —— 证明 FoliaAdapterImpl 已被 Class.forName 加载、实例化并执行了直调，
        //    否则静态块捕获后字段保持 null。
        results += probe("FoliaExecutor:asyncScheduler 非空（适配器直调成功）") {
            checkNotNull(FoliaExecutor.ASYNC_SCHEDULER) { "ASYNC_SCHEDULER 为 null，适配器加载或直调失败" }
        }
        results += probe("FoliaExecutor:regionScheduler 非空（适配器直调成功）") {
            checkNotNull(FoliaExecutor.REGION_SCHEDULER) { "REGION_SCHEDULER 为 null" }
        }
        results += probe("FoliaExecutor:globalRegionScheduler 非空（适配器直调成功）") {
            checkNotNull(FoliaExecutor.GLOBAL_REGION_SCHEDULER) { "GLOBAL_REGION_SCHEDULER 为 null" }
        }

        // 2. 适配器本身可达 —— adapter() 返回非空实现
        results += probe("FoliaExecutor:adapter() 返回直调实现") {
            val adapter = FoliaExecutor.adapter()
                ?: error("adapter() 为 null，FoliaAdapterImpl 未被实例化")
            check(adapter.javaClass.name == "taboolib.platform.folia.FoliaAdapterImpl") {
                "适配器实现类型不符: ${adapter.javaClass.name}"
            }
        }

        // 3. 区域归属直调 —— 对当前主线程所在世界的一次直调，不应抛异常。
        //    用控制台所处的全局区域判断世界出生点归属，返回 boolean 即算直调成功。
        results += probe("FoliaAdapter:isOwnedByCurrentRegion(Location) 直调不抛异常") {
            val world = Bukkit.getWorlds().firstOrNull() ?: error("无已加载世界")
            val loc = world.spawnLocation
            // 只是验证调用链可用，不断言具体布尔值（取决于调用线程）
            val adapter = requireNotNull(FoliaExecutor.adapter()) { "Folia 适配器未就绪" }
            adapter.isOwnedByCurrentRegion(loc)
        }

        // 4. 区域调度端到端 —— 经 RegionScheduler 提交一个任务到主世界出生点所属区域，
        //    在倒计时内被执行即证明直调结果连接到了真实调度器。
        results += probe("RegionScheduler 端到端提交并执行") {
            val world = Bukkit.getWorlds().firstOrNull() ?: error("无已加载世界")
            val loc = world.spawnLocation
            val latch = CountDownLatch(1)
            val scheduler = FoliaExecutor.REGION_SCHEDULER ?: error("REGION_SCHEDULER 为 null")
            val plugin = taboolib.platform.BukkitPlugin.getInstance()
            scheduler.run(plugin, loc, { latch.countDown() })
            check(latch.await(10, TimeUnit.SECONDS)) { "区域任务 10s 内未执行" }
        }

        // 5. 全局区域调度端到端
        results += probe("GlobalRegionScheduler 端到端提交并执行") {
            val latch = CountDownLatch(1)
            val scheduler = FoliaExecutor.GLOBAL_REGION_SCHEDULER ?: error("GLOBAL_REGION_SCHEDULER 为 null")
            val plugin = taboolib.platform.BukkitPlugin.getInstance()
            scheduler.run(plugin) { latch.countDown() }
            check(latch.await(10, TimeUnit.SECONDS)) { "全局区域任务 10s 内未执行" }
        }

        // 6. 异步调度端到端（AsyncScheduler 用毫秒，runNow 立即入队）
        results += probe("AsyncScheduler 端到端提交并执行") {
            val latch = CountDownLatch(1)
            val scheduler = FoliaExecutor.ASYNC_SCHEDULER ?: error("ASYNC_SCHEDULER 为 null")
            val plugin = taboolib.platform.BukkitPlugin.getInstance()
            scheduler.runNow(plugin) { latch.countDown() }
            check(latch.await(10, TimeUnit.SECONDS)) { "异步任务 10s 内未执行" }
        }

        return results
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
