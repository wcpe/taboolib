package taboolib.e2e

import org.bukkit.Bukkit
import taboolib.common.Test
import taboolib.common.platform.function.adaptCommandSender
import taboolib.common.platform.function.schedulerService
import taboolib.module.kether.ScriptContext
import taboolib.module.kether.ScriptService
import taboolib.module.kether.parseKetherScript
import taboolib.platform.Folia
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * Kether wait 归属续体回归探针。
 *
 * 修复基线：区域化平台上 sender 为实体时，wait 的延迟任务按实体归属调度，
 * 续体（future 完成方/后续动作执行线程）仍在该实体的归属区域，而不是全局车道。
 * 回归特征：旧实现在区域线程把 wait 投到全局车道，isOwnedByCurrentThread(实体)=false。
 *
 * 用在线玩家做脚本 sender：wait 续体发生在哪个线程由 future.thenApply 的
 * 同步延续捕获——CompletableFuture 的同步延续在完成线程内就地执行，
 * 因此 thenApply 里的所有权断言等价于「wait 任务体所在车道」。
 */
class TestFoliaKetherWait : Test() {

    override fun check(): List<Result> {
        if (!Folia.isFolia) {
            return listOf(Unsupported("Kether wait 归属续体探针仅在 Folia 服务器运行"))
        }
        if (!E2EMcTestkitVerdict.requiresPlayer()) {
            return listOf(Unsupported("Kether 续体检查需要在线玩家"))
        }
        val scheduler = schedulerService
            ?: return listOf(Failure.of("Kether wait 归属续体探针", "PlatformScheduler 服务缺失"))
        if (Bukkit.getWorlds().isEmpty()) {
            return listOf(Failure.of("Kether wait 归属续体探针", "无已加载世界"))
        }
        val results = ArrayList<Result>()

        results += probe("wait 续体在 sender 实体归属线程执行") {
            // wait 动作自带「玩家离线即终止脚本」的语义，
            // 非玩家实体的 isOnline 恒为 false，无法用作 sender——本探针必须基于真实玩家。
            val player = Bukkit.getOnlinePlayers().firstOrNull()
                ?: error("Folia 场景需要 bot 玩家在线")
            val ownerTarget = scheduler.targetOf(player)
            val observations = runKetherWaitProbe(player, ownerTarget)
            check(observations.first) {
                "wait 续体线程不拥有 sender 实体（observations=${observations.second}）"
            }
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

    /**
     * 以实体为 sender 执行 `wait` 脚本，返回（续体线程是否拥有实体, 观测细节）。
     * 每次调用重建独立 context：context 不可复用（runActions 只允许启动一次）。
     */
    private fun runKetherWaitProbe(entity: org.bukkit.entity.Entity, ownerTarget: taboolib.common.platform.service.PlatformScheduler.EntityTarget): Pair<Boolean, String> {
        val scheduler = schedulerService ?: error("PlatformScheduler 服务缺失")
        val script = "def main = { wait 0.05s }".parseKetherScript()
        val context = ScriptContext(ScriptService, script)
        context.sender = adaptCommandSender(entity)
        val owned = CompletableFuture<Boolean>()
        val lane = CompletableFuture<String>()
        val quest = ScriptService.mainspace.runScript("e2e_wait_probe_${System.nanoTime()}", context)
        quest.thenApply {
            // 同步延续在完成线程内就地执行：此处即 wait 续体所在车道
            lane.complete(Thread.currentThread().name)
            owned.complete(runCatching { scheduler.isOwnedByCurrentThread(ownerTarget) }.getOrDefault(false))
        }
        owned.get(10, TimeUnit.SECONDS)
        return owned.get() to "lane=${lane.get(1, TimeUnit.SECONDS)}"
    }
}
