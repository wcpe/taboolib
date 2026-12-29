package taboolib.platform

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.InputStream

class VelocityResourceTest {

    @TempDir
    lateinit var folder: File

    private fun resources(vararg entries: Pair<String, String>) = object : ClassLoader(null) {
        private val contents = entries.toMap()

        override fun getResourceAsStream(name: String): InputStream? = contents[name]?.byteInputStream()
    }

    @Test
    fun consumerOverridesProviderAndKeepsLocalChanges() {
        val file = File(folder, "目录/配置")
        val provider = resources("配置" to "框架")
        val consumer = resources("配置" to "插件甲")
        releaseVelocityResource(file, "配置", false, consumer, provider)
        assertEquals("插件甲", file.readText())
        file.writeText("服主修改")
        releaseVelocityResource(file, "配置", false, consumer, provider)
        assertEquals("服主修改", file.readText())
        releaseVelocityResource(file, "配置", true, resources("配置" to "插件乙"), provider)
        assertEquals("插件乙", file.readText())
    }

    @Test
    fun missingResourceFallsBackWithoutLeavingEmptyFile() {
        val file = File(folder, "默认资源")
        val provider = resources("框架默认" to "默认内容")
        assertThrows(IllegalStateException::class.java) {
            releaseVelocityResource(file, "缺失", false, resources(), provider)
        }
        assertFalse(file.exists())
        releaseVelocityResource(file, "框架默认", false, resources(), provider)
        assertEquals("默认内容", file.readText())
        assertThrows(IllegalStateException::class.java) {
            releaseVelocityResource(file, "缺失", true, null, provider)
        }
        assertEquals("默认内容", file.readText())
    }
}
