package taboolib.e2e

import taboolib.common.Inject
import taboolib.common.platform.Awake
import taboolib.common.platform.Plugin
import taboolib.common.platform.function.info
import taboolib.common.platform.function.submit
import taboolib.common.platform.function.warning
import taboolib.platform.FoliaExecutor

/**
 * E2E 测试 Harness 插件主入口（mc-testkit 消费方）。
 *
 * - smoke-*：ACTIVE 后执行全量 Test，不等待玩家
 * - full-* / folia-thread-model：等待真实协议玩家（bot）入服后再执行
 * - serve：空闲不判定、不关服
 */
@Inject
@Awake
object E2EPlugin : Plugin() {

    /** full 场景等待 bot 入服的 tick 上限（默认 120s）。 */
    private const val PLAYER_WAIT_TIMEOUT_TICKS = 2400

    private val started = java.util.concurrent.atomic.AtomicBoolean()

    /** onActive 执行时的线程取证：Folia 上必须落在全局 tick 线程（由回归探针断言）。 */
    @Volatile
    var onActiveThreadName: String? = null
        private set

    @Volatile
    var onActiveWasGlobalTick: Boolean? = null
        private set


    override fun onLoad() {
        info("[E2E] TabooLib E2E Harness 加载完成 scenario=${E2EMcTestkitVerdict.scenarioId() ?: "(none)"}")
    }

    override fun onEnable() {
        info("[E2E] TabooLib E2E Harness 启动完成")
    }

    override fun onActive() {
        // 生命周期线程取证：ACTIVE 回调当前落在哪个线程。
        // Folia 下若为异步调度线程而非全局 tick 线程，即可直接证明 onActive 语义漂移。
        val thread = Thread.currentThread()
        onActiveThreadName = thread.name
        onActiveWasGlobalTick = runCatching { FoliaExecutor.adapter()?.isGlobalTickThread() }.getOrNull()
        info("[E2E] onActive 线程: ${Thread.currentThread().name}")
        if (E2EMcTestkitVerdict.isServeScenario()) {
            info("[E2E] serve 场景，空闲待手测")
            return
        }
        if (E2EMcTestkitVerdict.resultFile() == null) return
        if (!E2EMcTestkitVerdict.requiresPlayer() && started.compareAndSet(false, true)) {
            info("[E2E] smoke/auto 模式，准备执行测试...")
            E2ERunner.runTestsAsync("auto:ACTIVE")
            return
        }
        if (E2EMcTestkitVerdict.requiresPlayer()) {
            info("[E2E] full 场景等待 bot 入服，超时 ${PLAYER_WAIT_TIMEOUT_TICKS / 20}s")
            submit(delay = PLAYER_WAIT_TIMEOUT_TICKS.toLong()) {
                if (started.compareAndSet(false, true)) {
                    warning("[E2E] 等待玩家超时，写 FAIL 并关服")
                    E2EMcTestkitVerdict.report(
                        ok = false,
                        message = "等待原生机器人入服超时",
                    )
                    E2EMcTestkitVerdict.shutdownServer()
                }
            }
        }
    }

    override fun onDisable() {
        info("[E2E] TabooLib E2E Harness 已卸载")
    }

    /** 玩家（bot）入服后触发；供 [E2EPlayerListener] 调用。 */
    fun markPlayerReady() {
        if (!E2EMcTestkitVerdict.requiresPlayer() || !started.compareAndSet(false, true)) return
        E2ERunner.runTestsAsync("mcbot", delayTicks = 40L)
    }
}
