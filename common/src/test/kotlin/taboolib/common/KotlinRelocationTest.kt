package taboolib.common

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties

class KotlinRelocationTest {

    @TempDir
    lateinit var root: Path

    private fun targets(kotlin: String, coroutines: String, shared: Boolean): Pair<String, String> {
        val dir = Files.createTempDirectory(root, "runtime")
        val file = dir.resolve("META-INF/taboolib/version.properties")
        Files.createDirectories(file.parent)
        val version = Properties().apply {
            setProperty("kotlin", kotlin)
            setProperty("kotlin-coroutines", coroutines)
            // 回退包同样可以保留框架原包名，不能据此认定使用共享运行库。
            setProperty("skip-taboolib-relocate", "true")
            if (shared) setProperty("kotlin-relocation", "shared")
        }
        Files.newOutputStream(file).use { version.store(it, null) }
        val type = PrimitiveSettings::class.java
        val urls = arrayOf(dir.toUri().toURL(), type.protectionDomain.codeSource.location)
        return URLClassLoader(urls, null).use { loader ->
            val settings = loader.loadClass(type.name)
            fun call(method: String) = settings.getMethod(method).invoke(null) as String
            assertEquals(kotlin, settings.getField("KOTLIN_VERSION").get(null))
            assertEquals(coroutines, settings.getField("KOTLIN_COROUTINES_VERSION").get(null))
            call("getRelocatedKotlinVersion") to call("getRelocatedKotlinCoroutinesVersion")
        }
    }

    @Test
    fun `共享运行库升级不改变标准库和协程的包名`() {
        val expected = "taboolib.kotlin" to "taboolib.kotlinx.coroutines"
        assertEquals(expected, targets("2.1.0", "1.7.3", true))
        assertEquals(expected, targets("2.3.21", "1.8.1", true))
    }

    @Test
    fun `无共享标记的旧引导独立包和回退包仍使用版本包名`() {
        assertEquals("kotlin210" to "kotlin210x.coroutines173", targets("2.1.0", "1.7.3", false))
        assertEquals("kotlin2321" to "kotlin2321x.coroutines181", targets("2.3.21", "1.8.1", false))
    }
}
