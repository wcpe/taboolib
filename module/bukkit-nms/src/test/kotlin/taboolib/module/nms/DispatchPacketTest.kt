package taboolib.module.nms

import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import taboolib.common.OpenContainer
import taboolib.common.OpenResult
import java.util.Collections
import java.util.IdentityHashMap

/**
 * 数据包派发核心逻辑 [dispatchPacket] 的回归测试。
 *
 * 背景（历史事故）：派发链把「容器返回 failed()」一律当作「取消」，
 * 但 `OpenAPI.call` 在**没有任何监听器认领该方法**时也返回 failed()。
 * 于是一个 `@Awake` 清单残缺的插件（它的 ProtocolHandler 没醒来 → OpenAPI 没有 listener）
 * 会让全服入站数据包被当成「被取消」而吞掉，玩家进不了服。
 *
 * 修复：区分 `unhandled`（没认领，放行）与非 unhandled 的 `failed`（显式取消，吞包）。
 */
class DispatchPacketTest {

    /** 可控返回值的假容器。 */
    private class FakeContainer(
        private val containerName: String = "fake",
        private val result: OpenResult,
        private val valid: Boolean = true,
        private val onCall: (() -> Unit)? = null,
    ) : OpenContainer {
        override fun isValid(): Boolean = valid

        override fun getName(): String = containerName

        override fun call(name: String, args: Array<out Any>?): OpenResult {
            onCall?.invoke()
            return result
        }
    }

    private fun ejectedSet(): MutableSet<OpenContainer> =
        Collections.newSetFromMap(IdentityHashMap<OpenContainer, Boolean>())

    private fun dispatch(containers: List<OpenContainer>, packet: Any = "packet"): Pair<Any?, MutableSet<OpenContainer>> {
        val ejected = ejectedSet()
        val out = dispatchPacket(
            containers = containers,
            ejectedContainers = ejected,
            method = "packet_receive/v1",
            args = { current -> arrayOf(null, null, current) },
            onContainerEjected = { _, _ -> },
            packet = packet,
        )
        return out to ejected
    }

    @Test
    @DisplayName("跳过已停用的缓存容器，后续有效容器仍收到一次派发")
    fun invalidCachedContainerIsSkipped() {
        var stoppedCalls = 0
        var activeCalls = 0
        val stopped = FakeContainer("stopped", OpenResult.unhandled(), valid = false) { stoppedCalls++ }
        val active = FakeContainer("active", OpenResult.unhandled()) { activeCalls++ }

        val (out, ejected) = dispatch(listOf(stopped, active))

        assertEquals(0, stoppedCalls, "停用容器不应被调用")
        assertEquals(1, activeCalls, "跳过停用容器后必须继续派发")
        assertEquals(0, ejected.size, "跳过停用容器不应触发异常逐出")
        assertEquals("packet", out)
    }

    @Test
    @DisplayName("容器返回 unhandled（没认领）→ 包原样放行，不被吞")
    fun unhandledDoesNotSwallowPacket() {
        val (out, _) = dispatch(listOf(FakeContainer("a", OpenResult.unhandled())))
        assertEquals("packet", out, "没人认领的包必须放行，不能被当作取消吞掉")
    }

    @Test
    @DisplayName("容器返回 failed（显式取消）→ 返回 null，包被拦截")
    fun failedCancelsPacket() {
        val (out, _) = dispatch(listOf(FakeContainer("a", OpenResult.failed())))
        assertNull(out, "显式取消必须仍然吞包（取消语义不能丢）")
    }

    @Test
    @DisplayName("successful 携带新值 → 用新值替换当前包")
    fun successfulReplacement() {
        val replacement = Any()
        val (out, _) = dispatch(listOf(FakeContainer("a", OpenResult.successful(replacement))))
        assertSame(replacement, out, "容器返回的成功值应替换当前包")
    }

    @Test
    @DisplayName("unhandled 与 failed 混合：只要有一个显式取消就吞包")
    fun cancelledWinsOverUnhandled() {
        val (out, _) = dispatch(
            listOf(
                FakeContainer("a", OpenResult.unhandled()),
                FakeContainer("b", OpenResult.failed()),
                FakeContainer("c", OpenResult.unhandled()),
            )
        )
        assertNull(out, "只要有一个容器显式取消，最终必须吞包")
    }

    @Test
    @DisplayName("容器抛异常 → 逐出该容器，包继续放行（不毒杀全服管线）")
    fun throwingContainerIsEjectedNotSwallowing() {
        val bad = FakeContainer("bad", OpenResult.successful()) { throw IllegalStateException("dead") }
        val good = FakeContainer("good", OpenResult.unhandled())
        val ejected = ejectedSet()
        val out = dispatchPacket(
            containers = listOf(bad, good),
            ejectedContainers = ejected,
            method = "packet_receive/v1",
            args = { current -> arrayOf(null, null, current) },
            onContainerEjected = { _, _ -> },
            packet = "packet",
        )
        assertEquals("packet", out, "抛异常的容器必须被逐出，而不是让包被吞")
        assertEquals(1, ejected.size, "抛异常的容器应进逐出集合")
    }

    @Test
    @DisplayName("已逐出的容器不再参与派发")
    fun ejectedContainerIsSkipped() {
        val bad = FakeContainer("bad", OpenResult.failed())
        val ejected = ejectedSet()
        ejected += bad
        val out = dispatchPacket(
            containers = listOf(bad),
            ejectedContainers = ejected,
            method = "packet_receive/v1",
            args = { current -> arrayOf(null, null, current) },
            onContainerEjected = { _, _ -> },
            packet = "packet",
        )
        assertEquals("packet", out, "已逐出的容器不应再有机会取消数据包")
    }
}
