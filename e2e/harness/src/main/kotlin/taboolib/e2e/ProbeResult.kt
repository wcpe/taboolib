package taboolib.e2e

import taboolib.common.Test
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** 在测试线程等待客户端确认，不依赖日志、异常文本或单纯的玩家在线状态。 */
internal fun finishChecks(results: List<Test.Result>, receipt: CompletableFuture<Boolean>?): List<Test.Result> {
    val checked = results.toMutableList()
    if (results.none { it is Test.Success }) {
        checked += Test.Failure.of("实机测试", "没有任何成功的服务端断言")
    }
    if (receipt != null) {
        checked += Test.sandbox("客户端动作栏回执与快捷栏切换") {
            check(receipt.get(15, TimeUnit.SECONDS)) { "原生机器人未切换到指定槽位" }
        }
    }
    return checked
}
