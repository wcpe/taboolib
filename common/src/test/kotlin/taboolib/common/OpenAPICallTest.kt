package taboolib.common

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * `OpenAPI.call` 的「无人认领」语义回归测试。
 *
 * 历史事故：某插件的 `@Awake` 清单残缺（TabooLib 模块未落地时写坏了注入缓存）→
 * 它的 `awakenedClasses` 里没有任何 `OpenListener` → `OpenAPI.call("packet_receive/v1", ...)`
 * 循环一遍没人处理，落到尾部返回 `failed()` → 派发方当成「取消」→ 全服入站包被吞、没人能进服。
 *
 * 现在 `OpenAPI.call` 区分两种结果：
 * - 有监听器处理并成功 → `successful`
 * - 有监听器明确给出「取消 / 处理失败」（非 unhandled 的 failed）→ 透传 `failed`
 * - 全部监听器都不认领该方法（返回 unhandled）→ `unhandled`
 */
class OpenAPICallTest {

    private val addedKeys = mutableListOf<String>()

    private fun register(key: String, instance: OpenListener) {
        TabooLib.getAwakenedClasses()[key] = instance
        addedKeys += key
    }

    @BeforeEach
    fun setUp() {
        addedKeys.clear()
    }

    @AfterEach
    fun tearDown() {
        addedKeys.forEach { TabooLib.getAwakenedClasses().remove(it) }
        addedKeys.clear()
    }

    /** 认领并返回成功。 */
    private class OkListener : OpenListener {
        override fun call(name: String, data: Array<Any?>?): OpenResult =
            if (name == "known") OpenResult.successful("value") else OpenResult.unhandled()
    }

    /** 认领并显式取消（非 unhandled 的 failed）。 */
    private class CancelListener : OpenListener {
        override fun call(name: String, data: Array<Any?>?): OpenResult =
            if (name == "cancel_me") OpenResult.failed() else OpenResult.unhandled()
    }

    @Test
    @DisplayName("没有任何监听器认领 → unhandled（不是取消）")
    fun noListenerClaimingYieldsUnhandled() {
        val result = OpenAPI.call("packet_receive/v1", arrayOf(null, null))
        assertFalse(result.isSuccessful)
        assertTrue(result.isUnhandled, "没人认领不能被当作取消，否则会吞掉全服数据包")
    }

    @Test
    @DisplayName("有监听器认领并成功 → successful")
    fun handledSuccessfully() {
        register("test.ok", OkListener())
        val result = OpenAPI.call("known", arrayOf())
        assertTrue(result.isSuccessful)
        assertFalse(result.isUnhandled)
        assertTrue(result.value == "value")
    }

    @Test
    @DisplayName("有监听器明确取消 → failed 且不是 unhandled（取消语义保留）")
    fun explicitCancelStaysFailed() {
        register("test.cancel", CancelListener())
        val result = OpenAPI.call("cancel_me", arrayOf())
        assertFalse(result.isSuccessful, "取消不是成功")
        assertFalse(result.isUnhandled, "显式取消绝不能被当成无人认领，否则拦截功能失效")
    }

    @Test
    @DisplayName("多个监听器都不认领 → unhandled")
    fun multipleListenersAllUnhandled() {
        register("test.ok", OkListener())
        register("test.cancel", CancelListener())
        val result = OpenAPI.call("nobody_handles_this", arrayOf())
        assertTrue(result.isUnhandled)
    }

    @Test
    @DisplayName("取消监听器排在成功监听器之后，取消仍能生效")
    fun cancelWinsEvenAfterUnhandled() {
        register("test.cancel", CancelListener())
        register("test.ok", OkListener())
        val result = OpenAPI.call("cancel_me", arrayOf())
        assertFalse(result.isUnhandled, "任意一个监听器明确取消就足以定调，不能被后面的 unhandled 覆盖")
    }
}
