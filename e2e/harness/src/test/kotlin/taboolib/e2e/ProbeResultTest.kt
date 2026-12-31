package taboolib.e2e

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import taboolib.common.Test as Probe
import java.util.concurrent.CompletableFuture

class ProbeResultTest {

    private val passed = Probe.Success.of("服务端通过")

    @Test
    fun 无人服场景不会吞掉与玩家相关的真实失败() {
        val failure = Probe.Failure.of("玩家状态", "在线状态异常")
        assertEquals(listOf(passed, failure), finishChecks(listOf(passed, failure), null))
    }

    @Test
    fun 只有跳过或没有任何断言都应失败() {
        for (checks in listOf(emptyList(), listOf(Probe.Unsupported("当前版本不适用")))) {
            val results = finishChecks(checks, CompletableFuture.completedFuture(true))
            assertEquals(1, results.filterIsInstance<Probe.Failure>().size)
        }
    }

    @Test
    fun 客户端确认失败或中断时不能通过() {
        val stopped = CompletableFuture<Boolean>()
        stopped.completeExceptionally(IllegalStateException("客户端提前退出"))
        for (receipt in listOf(CompletableFuture.completedFuture(false), stopped)) {
            val results = finishChecks(listOf(passed), receipt)
            assertSame(passed, results.first())
            assertEquals(1, results.filterIsInstance<Probe.Failure>().size)
        }
        assertEquals(2, finishChecks(listOf(passed), CompletableFuture.completedFuture(true)).filterIsInstance<Probe.Success>().size)
    }
}
