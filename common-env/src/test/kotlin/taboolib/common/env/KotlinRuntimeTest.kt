package taboolib.common.env

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class KotlinRuntimeTest {

    private val stdlib = listOf("org.jetbrains.kotlin:kotlin-stdlib:2.3.21", "org.jetbrains.kotlin:kotlin-stdlib-jdk8:2.3.21")
    private val coroutines = "org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm:1.7.3"

    @Test
    fun `共享标准库可见时独立插件仍补齐自己的协程`() {
        val dependencies = KotlinRuntime.dependencies("2.3.21", "1.7.3", false, false, { true }, { false })
        assertEquals(listOf(coroutines), dependencies)
    }

    @Test
    fun `标准库和协程分别判断且先加载标准库`() {
        fun resolve(kotlin: Boolean, coroutine: Boolean) =
            KotlinRuntime.dependencies("2.3.21", "1.7.3", false, false, { kotlin }, { coroutine })

        assertEquals(stdlib + coroutines, resolve(false, false))
        assertEquals(stdlib, resolve(false, true))
        assertTrue(resolve(true, true).isEmpty())
    }

    @Test
    fun `共享瘦包跳过下载且停用协程的独立包不请求协程`() {
        for (isolated in listOf(true, false)) {
            val disabled = KotlinRuntime.dependencies(
                "2.3.21", "1.8.1", true, isolated,
                { error("已关闭下载，不应探测标准库") }, { error("已关闭下载，不应探测协程") }
            )
            assertTrue(disabled.isEmpty())
            assertTrue(KotlinRuntime.dependencies("null", "1.7.3", false, isolated, { false }, { false }).isEmpty())
        }
        assertEquals(stdlib, KotlinRuntime.dependencies("2.3.21", "null", false, false, { false }, { error("协程已停用") }))
    }

    @Test
    fun `隔离模式不探测外部类加载器`() {
        val dependencies = KotlinRuntime.dependencies(
            "2.3.21", "1.7.3", false, true,
            { error("不应探测共享标准库") }, { error("不应探测共享协程") }
        )
        assertEquals(stdlib + coroutines, dependencies)
    }
}
