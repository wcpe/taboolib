package taboolib.common

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream

class LocalArtifactCacheTest {

    @TempDir
    lateinit var home: File

    private val maven get() = home.resolve(".m2/repository")
    private val gradle get() = home.resolve(".gradle/caches/modules-2/files-2.1")
    private val path = "org/example/demo/1/demo-1.jar"

    private fun find(relative: String = path) = LocalArtifactCache.find(relative, maven, gradle)

    private fun jar(file: File, content: String): File {
        file.parentFile.mkdirs()
        JarOutputStream(file.outputStream()).use {
            it.putNextEntry(JarEntry("demo.txt"))
            it.write(content.toByteArray())
            it.closeEntry()
        }
        return file
    }

    private fun gradleJar(content: String, name: String = "demo-1.jar"): File {
        val source = jar(home.resolve("source.jar"), content)
        val hash = PrimitiveIO.getHash(source).trimStart('0')
        return source.copyTo(gradle.resolve("org.example/demo/1/$hash/$name"))
    }

    @Test
    fun `空仓库探测不创建目录`() {
        assertNull(find())
        assertEquals(0, home.listFiles()!!.size)
    }

    @Test
    fun `优先直接读取本地安装的 Maven 构件且不补写校验文件`() {
        val file = jar(maven.resolve(path), "本地安装")
        val fallback = gradleJar("另一个仓库")
        val checksum = File(file.path + ".sha1")
        assertEquals("org.example:demo", LocalArtifactCache.moduleId(file, maven, gradle))
        assertEquals("org.example:demo", LocalArtifactCache.moduleId(fallback, maven, gradle))
        assertNull(LocalArtifactCache.moduleId(home.resolve("demo.jar"), maven, gradle))
        assertEquals(file, find())
        assertFalse(checksum.exists())
        checksum.writeText(PrimitiveIO.getHash(file).uppercase() + "  " + file.name)
        assertEquals(file, find())
        checksum.writeText("不正确的摘要")
        assertEquals(fallback, find())
        assertEquals("不正确的摘要", checksum.readText())
        file.writeText("损坏的归档")
        checksum.writeText(PrimitiveIO.getHash(file))
        assertEquals(fallback, find())
    }

    @Test
    fun `按分类器精确命中且拒绝损坏或来源不明确的 Gradle 构件`() {
        val classifier = gradleJar("分类构件", "demo-1-universal.jar")
        assertNull(find())
        assertEquals(classifier, find("org/example/demo/1/demo-1-universal.jar"))
        val first = gradleJar("版本一")
        assertEquals(first, find())
        val second = gradleJar("版本二")
        assertNull(find())
        jar(first, "文件内容已改变")
        assertEquals(second, find())
        second.writeBytes(byteArrayOf())
        assertNull(find())
    }

    @Test
    fun `识别省略摘要前导零的 Gradle 描述文件`() {
        val pom = "<project><name>13</name></project>"
        val hash = PrimitiveIO.getHash(pom).trimStart('0')
        assertEquals(39, hash.length)
        val file = gradle.resolve("org.example/demo/1/$hash/demo-1.pom")
        file.parentFile.mkdirs()
        file.writeText(pom)
        val relative = path.removeSuffix("jar") + "pom"
        val invalid = maven.resolve(relative)
        invalid.parentFile.mkdirs()
        invalid.writeText("<html>非描述文件</html>")
        assertEquals(file, find(relative))
        invalid.writeText("<project/>")
        assertEquals(invalid, find(relative))
    }

    @Test
    fun `跳过未解析的快照动态版本和越界路径`() {
        for (version in listOf("1-SNAPSHOT", "LATEST", "RELEASE", "latest.release", "1.+", "[1,2)")) {
            val relative = "org/example/demo/$version/demo-$version.jar"
            jar(maven.resolve(relative), "未固定版本")
            assertNull(find(relative))
        }
        jar(maven.resolve(path), "普通构件")
        assertNull(find("org/../$path"))
        assertNull(find("/$path"))
    }

    @Test
    fun `遵循仓库位置优先级且只解析 Maven 根节点配置`() {
        val settings = home.resolve(".m2/settings.xml")
        settings.parentFile.mkdirs()
        settings.writeText(
            """
            <settings xmlns="http://maven.apache.org/SETTINGS/1.0.0">
              <profiles><profile><localRepository>忽略</localRepository></profile></profiles>
              <localRepository>${'$'}{user.home}/custom</localRepository>
            </settings>
            """.trimIndent()
        )
        val property = home.resolve("property")
        val environment = home.resolve("environment")
        assertEquals(property, LocalArtifactCache.mavenRepository(home, property.path, environment.path, null, null))
        assertEquals(environment, LocalArtifactCache.mavenRepository(home, "", environment.path, null, null))
        assertEquals(home.resolve("custom"), LocalArtifactCache.mavenRepository(home, null, null, null, null))
        settings.writeText("<!DOCTYPE settings [<!ENTITY repo '${property.path}'>]><settings><localRepository>&repo;</localRepository></settings>")
        assertEquals(maven, LocalArtifactCache.mavenRepository(home, null, null, null, null))
        assertEquals(gradle, LocalArtifactCache.gradleCache(home, null, null))
        val suffix = "caches/modules-2/files-2.1"
        assertEquals(property.resolve(suffix), LocalArtifactCache.gradleCache(home, property.path, environment.path))
        assertEquals(environment.resolve(suffix), LocalArtifactCache.gradleCache(home, null, environment.path))
    }
}
