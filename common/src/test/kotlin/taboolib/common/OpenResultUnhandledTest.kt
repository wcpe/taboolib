package taboolib.common

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * `OpenResult` 的「无人认领」语义回归测试。
 *
 * 背景：`failed()` 历史上同时表达「有监听器且显式取消」与「根本没有监听器处理这个方法」，
 * 派发方（`ProtocolHandler.handlePacket`）只能一律按取消论处。于是某个插件的
 * `@Awake` 清单残缺（如 TabooLib 模块缓存不完整导致它的 `ProtocolHandler` 没有醒来）时，
 * 它的 `OpenAPI.call` 会走到尾部返回 `failed()`，被当成「取消」吞掉全服入站数据包。
 *
 * 这里把两者的区分钉住：
 * 1. `unhandled()` → `isSuccessful()==false`、`isFailed()==true`、`isUnhandled()==true`；
 * 2. `failed()` → `isUnhandled()==false`（取消语义，行为与历史一致）；
 * 3. 跨版本 `cast` 对缺少 `unhandled` 字段的旧版 OpenResult 按「非 unhandled」处理（退回旧行为）。
 */
class OpenResultUnhandledTest {

    @Test
    @DisplayName("unhandled 与 failed 在取值上同一档，但语义可区分")
    fun unhandledIsDistinguishableFromFailed() {
        val unhandled = OpenResult.unhandled()
        assertFalse(unhandled.isSuccessful, "无人认领不能算成功")
        assertTrue(unhandled.isFailed, "无人认领在 isFailed 上保持与 failed() 一致，避免调用方误判")
        assertTrue(unhandled.isUnhandled, "必须能分辨出这是『没有监听器认领』")

        val failed = OpenResult.failed()
        assertFalse(failed.isSuccessful)
        assertTrue(failed.isFailed)
        assertFalse(failed.isUnhandled, "显式取消不能被误标成『无人认领』，否则取消语义丢了")
    }

    @Test
    @DisplayName("successful 不是 unhandled")
    fun successfulIsNotUnhandled() {
        assertFalse(OpenResult.successful().isUnhandled)
        assertFalse(OpenResult.successful("payload").isUnhandled)
        assertTrue(OpenResult.successful("payload").isSuccessful)
    }

    /** 模拟旧版（没有 unhandled 字段）的 OpenResult 结构，用于验证跨版本 cast 兼容。 */
    class LegacyOpenResult(private val successful: Boolean, private val value: Any?) {
        fun isSuccessful(): Boolean = successful

        fun getValue(): Any? = value
    }

    @Test
    @DisplayName("cast 兼容缺少 unhandled 字段的旧版 OpenResult（按非 unhandled 处理）")
    fun castOfLegacyResultFallsBackToNotUnhandled() {
        val legacy = LegacyOpenResult(false, null)
        val casted = OpenResult.cast(legacy)
        assertFalse(casted.isSuccessful)
        assertFalse(casted.isUnhandled, "旧版没有该字段，只能按旧语义（非 unhandled）处理")

        val legacySuccess = LegacyOpenResult(true, "v")
        val castedSuccess = OpenResult.cast(legacySuccess)
        assertTrue(castedSuccess.isSuccessful)
        assertFalse(castedSuccess.isUnhandled)
    }

    @Test
    @DisplayName("cast 对同版本 OpenResult 原样透传 unhandled")
    fun castOfSameVersionKeepsUnhandled() {
        assertTrue(OpenResult.cast(OpenResult.unhandled()).isUnhandled)
        assertTrue(OpenResult.cast(OpenResult.unhandled()).isFailed)
        assertFalse(OpenResult.cast(OpenResult.failed()).isUnhandled)
    }
}
