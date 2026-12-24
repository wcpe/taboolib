package taboolib.common

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * 共享框架版本校验的「向前兼容」回归测试。
 *
 * 背景：`SharedFrameworkCheck` 原本对 `version.properties` 里的 `taboolib` 键做**严格字符串相等**
 * 比较（`6.3.0-wcpe.14-local` 与 `6.4.0` 一字不差才放行）。后果是只要提供者升了版，
 * 所有按旧版构建的瘦消费者插件都会被拒载——实际运维里「提供者 6.4、插件按 6.3 构建」
 * 是完全应该能跑的。现在 `taboolib` 键改为向前兼容：
 * 主版相同且运行版本不低于声明版本即放行；Kotlin 重定位命名空间那两项仍然严格（见 SharedFrameworkCheck）。
 *
 * 这里把规则钉住，避免以后又回到字符串严格比较。
 */
class SharedFrameworkVersionCompatTest {

    private fun ok(declared: String, running: String): Boolean =
        SharedFrameworkCheck.isTaboolibVersionCompatible(declared, running)

    @Test
    @DisplayName("同版本相等当然兼容")
    fun sameVersionCompatible() {
        assertTrue(ok("6.4.0", "6.4.0"), "同一版本必须兼容")
        assertTrue(ok("6.3.0-wcpe.14-local", "6.3.0-wcpe.14-local"))
    }

    @Test
    @DisplayName("提供者比插件新且同主版：向前兼容放行（就是这次的真实场景）")
    fun providerNewerSameMajorCompatible() {
        assertTrue(ok("6.3.0-wcpe.14-local", "6.4.0"), "插件按 6.3 构建、提供者 6.4 必须放行")
        assertTrue(ok("6.4.0-SNAPSHOT", "6.4.0"), "SNAPSHOT 与正式版视为同版（数字段相同，只是后缀差异）")
        assertTrue(ok("6.4.0", "6.4.1"), "补丁版更新应放行")
        assertTrue(ok("6.4.0", "6.5.0"), "次版更新应放行（同主版）")
    }

    @Test
    @DisplayName("提供者比插件旧：仍然拒绝（不允许降级兼容）")
    fun providerOlderRejected() {
        assertFalse(ok("6.4.0", "6.3.0"), "提供者比插件旧不能放行")
        assertFalse(ok("6.4.1", "6.4.0"), "补丁版回退不能放行")
    }

    @Test
    @DisplayName("跨主版一律拒绝")
    fun crossMajorRejected() {
        assertFalse(ok("6.4.0", "7.0.0"), "主版不同不能当向前兼容")
        assertFalse(ok("5.9.0", "6.0.0"), "主版不同不能当向前兼容")
    }

    @Test
    @DisplayName("无法解析的版本退回严格比较：不相等即拒绝")
    fun unparseableRejected() {
        assertFalse(ok("weird-version", "6.4.0"), "无法解析的声明版本不能乱放行")
        assertFalse(ok("6.4.0", "not-a-version"), "无法解析的运行版本不能乱放行")
        // 但两侧是同一个无法解析的串时，仍按字符串相等放行
        assertTrue(ok("weird-version", "weird-version"))
    }

    @Test
    @DisplayName("null 声明不放行")
    fun nullDeclaredRejected() {
        assertFalse(SharedFrameworkCheck.isTaboolibVersionCompatible(null, "6.4.0"))
        assertFalse(SharedFrameworkCheck.isTaboolibVersionCompatible("6.4.0", null))
    }
}
