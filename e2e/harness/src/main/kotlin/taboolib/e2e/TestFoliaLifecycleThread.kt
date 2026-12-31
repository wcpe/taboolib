package taboolib.e2e

import taboolib.common.Test
import taboolib.platform.Folia

/**
 * 生命周期线程契约回归探针。
 *
 * 修复基线：Folia 下 onActive 必须在全局 tick 线程执行（对齐普通 Bukkit 的主线程下一 tick）。
 * 回归特征：落在 Folia Async Scheduler Thread（异步线程没有全局状态所有权）。
 *
 * 注意：本探针检查 E2EPlugin 启动时已取证的线程记录——onActive 在测试运行前就已执行，
 * 这里只是断言记录值，不需要也无法重放生命周期。
 */
class TestFoliaLifecycleThread : Test() {

    override fun check(): List<Result> {
        if (!Folia.isFolia) {
            return listOf(Unsupported("onActive 线程契约探针仅在 Folia 服务器运行"))
        }
        val threadName = E2EPlugin.onActiveThreadName
            ?: return listOf(Failure.of("onActive 线程取证", "未捕获到 onActive 线程记录"))
        val globalTick = E2EPlugin.onActiveWasGlobalTick
        return listOf(
            if (globalTick == true) {
                Success.of("onActive 在全局 tick 线程执行（thread=$threadName）")
            } else {
                Failure.of(
                    "onActive 应在全局 tick 线程执行",
                    IllegalStateException("thread=$threadName isGlobalTickThread=$globalTick"),
                )
            },
        )
    }
}
