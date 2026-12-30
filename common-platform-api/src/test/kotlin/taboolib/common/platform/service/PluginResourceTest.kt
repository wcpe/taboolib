package taboolib.common.platform.service

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.InputStream

class PluginResourceTest {

    @TempDir
    lateinit var folder: File

    private fun resources(vararg entries: Pair<String, String>) = object : ClassLoader(null) {
        private val contents = entries.toMap()

        override fun getResourceAsStream(name: String): InputStream? = contents[name]?.byteInputStream()
    }

    @Test
    @DisplayName("消费者资源优先，非覆盖模式保留本地修改")
    fun consumerOverridesProviderAndKeepsLocalChanges() {
        val file = File(folder, "目录/配置")
        val provider = resources("配置" to "框架")
        val consumer = resources("配置" to "插件甲")
        releasePluginResource(file, "配置", false, consumer, provider)
        assertEquals("插件甲", file.readText())
        file.writeText("服主修改")
        releasePluginResource(file, "配置", false, consumer, provider)
        assertEquals("服主修改", file.readText())
        releasePluginResource(file, "配置", true, resources("配置" to "插件乙"), provider)
        assertEquals("插件乙", file.readText())
    }

    @Test
    @DisplayName("资源缺失时回退到提供者，不生成空文件")
    fun missingResourceFallsBackWithoutLeavingEmptyFile() {
        val file = File(folder, "默认资源")
        val provider = resources("框架默认" to "默认内容")
        assertThrows(IllegalStateException::class.java) {
            releasePluginResource(file, "缺失", false, resources(), provider)
        }
        assertFalse(file.exists())
        releasePluginResource(file, "框架默认", false, resources(), provider)
        assertEquals("默认内容", file.readText())
        assertThrows(IllegalStateException::class.java) {
            releasePluginResource(file, "缺失", true, null, provider)
        }
        assertEquals("默认内容", file.readText())
    }
}
