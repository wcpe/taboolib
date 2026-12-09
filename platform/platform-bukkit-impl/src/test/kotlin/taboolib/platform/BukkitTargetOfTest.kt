package taboolib.platform

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * [taboolib.common.platform.service.PlatformScheduler.targetOf] 在 Bukkit 平台的契约。
 *
 * 说明：本测试刻意不实例化 `org.bukkit.entity.Entity`——用动态代理创建实体会触发
 * JVM 解析实体接口的全部方法签名（涉及 adventure 各子模块、bungee-chat 等一串
 * 运行期依赖），单元测试层面难以经济地满足，故仅覆盖「类型校验」这一非琐碎行为，
 * 包装/解包往返由编译契约与代码审查保证。
 */
class BukkitTargetOfTest {

    @Test
    @DisplayName("非实体类型被拒绝并抛出带清晰信息的 IllegalArgumentException")
    fun rejectsNonEntityType() {
        val exception = assertThrows(IllegalArgumentException::class.java) {
            bukkitTargetOf("不是实体")
        }
        assertEquals(
            "实体调度目标必须是 org.bukkit.entity.Entity，实际为 java.lang.String",
            exception.message,
        )
    }
}
