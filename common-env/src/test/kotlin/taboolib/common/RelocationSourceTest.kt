package taboolib.common

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.api.parallel.Isolated
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import taboolib.common.classloader.IsolatedClassLoader
import taboolib.common.env.DependencyScope
import taboolib.common.env.JarRelocation
import taboolib.common.env.aether.AetherResolver
import taboolib.common.env.legacy.Dependency
import taboolib.common.env.legacy.DependencyDownloader
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.attribute.PosixFileAttributeView
import java.nio.file.attribute.PosixFilePermissions
import java.util.jar.JarEntry
import java.util.jar.JarFile
import java.util.jar.JarOutputStream

@Isolated
class RelocationSourceTest {

    @TempDir
    lateinit var root: File

    private val rules = listOf(arrayOf("original.", "relocated."))
    private val relocations = listOf(JarRelocation("original.", "relocated."))
    private val previousPackage = PrimitiveLoader.projectPackageName
    private lateinit var cache: File

    @BeforeEach
    fun createCache() {
        cache = Files.createTempDirectory(PrimitiveLoader.getCacheFile().parentFile.toPath(), "relocation-").toFile()
        PrimitiveLoader.projectPackageName = cache.name
    }

    @AfterEach
    fun removeCache() {
        PrimitiveLoader.projectPackageName = previousPackage
        if (::cache.isInitialized) {
            assertTrue(cache.deleteRecursively())
        }
    }

    private fun source(dependency: Dependency): File {
        val file = dependency.findFile(root, "jar")
        file.parentFile.mkdirs()
        val writer = ClassWriter(0)
        writer.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC, "original/Example", null, "java/lang/Object", null)
        writer.visitEnd()
        JarOutputStream(file.outputStream()).use {
            it.putNextEntry(JarEntry("original/Example.class"))
            it.write(writer.toByteArray())
            it.closeEntry()
        }
        return file
    }

    // 只检查本用例生成的唯一文件名前缀，避免把其他测试的临时文件算进来。
    private fun assertNoCopy(file: File) {
        val tmp = File(System.getProperty("java.io.tmpdir"))
        val copies = tmp.listFiles { f -> f.name.startsWith(file.name) && f.name.endsWith(".jar") }
        assertEquals(0, checkNotNull(copies).size, "重定位遗留了源文件副本")
    }

    private fun verify(load: (File, Dependency, IsolatedClassLoader) -> File) {
        val dependency = Dependency("example", root.name, "1", DependencyScope.RUNTIME)
        val file = source(dependency)
        val before = file.readBytes()
        val previous = IsolatedClassLoader.INSTANCE
        val isolated = PrimitiveSettings.IS_ISOLATED_MODE
        IsolatedClassLoader(emptyArray(), javaClass.classLoader).use { loader ->
            try {
                IsolatedClassLoader.INSTANCE = loader
                PrimitiveSettings.IS_ISOLATED_MODE = true
                val output = load(file, dependency, loader)
                assertArrayEquals(before, file.readBytes())
                JarFile(output).use { jar ->
                    assertNotNull(jar.getJarEntry("relocated/Example.class"))
                    assertNull(jar.getJarEntry("original/Example.class"))
                }
                assertSame(loader, loader.loadClass("relocated.Example").classLoader)
                assertTrue(output.parentFile.listFiles()!!.none { it.name.endsWith(".part") })
                assertNoCopy(file)
            } finally {
                PrimitiveSettings.IS_ISOLATED_MODE = isolated
                IsolatedClassLoader.INSTANCE = previous
            }
        }
    }

    @Test
    fun `共享库生成缓存并复用时不遗留源副本`() = verify { file, _, loader ->
        val jar = checkNotNull(PrimitiveLoader.relocateJar(file, rules))
        assertTrue(PrimitiveLoader.cacheMarkerFile(jar).isFile)
        assertTrue(jar.setLastModified(1_000_000_000_000L))
        val modified = jar.lastModified()
        assertEquals(jar, PrimitiveLoader.relocateJar(file, rules))
        assertEquals(modified, jar.lastModified(), "命中缓存时不应重新写入")
        loader.addURL(jar.toURI().toURL())
        jar
    }

    @Test
    fun `强制重建框架缓存时不遗留源副本`() = verify { file, _, loader ->
        PrimitiveLoader.loadFile(file, true, true, rules, false)
        PrimitiveLoader.loadFile(file, true, true, rules, true)
        val jar = File(loader.getURLs().single().toURI())
        assertTrue(PrimitiveLoader.cacheMarkerFile(jar).isFile)
        jar
    }

    @Test
    fun `同坐标重发时丢弃旧指纹下的半成品并使用新指纹重试`() {
        val input = root.resolve("demo.jar").apply { writeText("初版") }
        val initial = PrimitiveIO.getHash(input)
        var attempts = 0
        val result = RuntimeCache.relocate("demo-", { PrimitiveIO.getHash(input) }, false) { output ->
            if (++attempts == 1) input.writeText("重发版")
            output.writeBytes(input.readBytes())
        }
        assertEquals(2, attempts)
        assertEquals("重发版", result.readText())
        assertTrue(PrimitiveLoader.isCacheUsable(result, PrimitiveIO.getHash(input)))
        assertFalse(PrimitiveLoader.relocationFile("demo-", initial).exists())
        assertEquals(setOf(result, PrimitiveLoader.cacheMarkerFile(result)), cache.listFiles()!!.toSet())
    }

    @Test
    fun `源文件连续变化时终止重试且不发布半成品`() {
        val input = root.resolve("demo.jar").apply { writeText("初版") }
        var attempts = 0
        assertThrows(IOException::class.java) {
            RuntimeCache.relocate("demo-", { PrimitiveIO.getHash(input) }, false) { output ->
                input.writeText("重发版${++attempts}")
                output.writeBytes(input.readBytes())
            }
        }
        assertEquals(2, attempts)
        assertTrue(cache.listFiles()!!.isEmpty())
    }

    @Test
    fun `首次写入时半成品和新缓存仅允许所有者读写`() {
        assumeTrue(Files.getFileStore(cache.toPath()).supportsFileAttributeView(PosixFileAttributeView::class.java))
        val target = File(cache, "private.jar")
        val ownerOnly = PosixFilePermissions.fromString("rw-------")
        RelocationOutput(target).use { output ->
            assertEquals(ownerOnly, Files.getPosixFilePermissions(output.file().toPath()))
            output.file().writeText("新缓存")
            output.commit()
        }
        assertEquals(ownerOnly, Files.getPosixFilePermissions(target.toPath()))
    }

    @Test
    fun `重建共享库缓存保留私有只读及组共享权限`() {
        assumeTrue(Files.getFileStore(cache.toPath()).supportsFileAttributeView(PosixFileAttributeView::class.java))
        val file = source(Dependency("example", root.name, "1", DependencyScope.RUNTIME))
        val jar = checkNotNull(PrimitiveLoader.relocateJar(file, rules))
        val marker = PrimitiveLoader.cacheMarkerFile(jar)
        for (mode in listOf("rw-------", "r--------", "rw-r-----", "rw-rw----")) {
            val permissions = PosixFilePermissions.fromString(mode)
            Files.setPosixFilePermissions(jar.toPath(), permissions)
            Files.delete(marker.toPath())
            assertEquals(jar, PrimitiveLoader.relocateJar(file, rules))
            assertTrue(marker.isFile)
            assertEquals(permissions, Files.getPosixFilePermissions(jar.toPath()))
        }
    }

    @Test
    fun `重建缓存不继承符号链接或其指向文件的权限`() {
        assumeTrue(Files.getFileStore(cache.toPath()).supportsFileAttributeView(PosixFileAttributeView::class.java))
        val original = File(cache, "original.jar").apply { writeText("原有文件") }
        val shared = PosixFilePermissions.fromString("rw-r-----")
        Files.setPosixFilePermissions(original.toPath(), shared)
        val link = Files.createSymbolicLink(cache.toPath().resolve("link.jar"), original.toPath().fileName)
        RelocationOutput(link.toFile()).use { output ->
            output.file().writeText("新缓存")
            output.commit()
        }
        assertEquals("原有文件", original.readText())
        assertEquals(shared, Files.getPosixFilePermissions(original.toPath()))
        assertEquals("新缓存", link.toFile().readText())
        assertEquals(PosixFilePermissions.fromString("rw-------"), Files.getPosixFilePermissions(link))
    }

    private fun verifyRetry(inject: (File, Dependency) -> Unit) = verify { file, dependency, loader ->
        val original = file.readBytes()
        file.writeText("损坏的归档")
        assertThrows(IllegalStateException::class.java) { inject(file, dependency) }
        assertEquals(listOf(file), file.parentFile.listFiles()!!.toList())
        assertTrue(loader.getURLs().isEmpty())
        assertNoCopy(file)
        file.writeBytes(original)
        inject(file, dependency)
        File(loader.getURLs().single().toURI())
    }

    @Test
    fun `解析器失败不留半成品且可用同一加载器重试`() = verifyRetry { file, _ ->
        AetherResolver.inject(file, relocations, true)
    }

    @Test
    fun `旧版下载器失败不留半成品且可用同一加载器重试`() = verifyRetry { _, dependency ->
        DependencyDownloader(root, relocations).injectClasspath(setOf(dependency))
    }

    @Test
    fun `损坏的源文件重定位失败时也不遗留副本`() {
        val file = File(root, "broken-${root.name}.jar")
        file.writeText("损坏的归档")
        val before = file.readBytes()
        assertNull(PrimitiveLoader.relocateJar(file, rules))
        assertThrows(RuntimeException::class.java) {
            PrimitiveLoader.loadFile(file, true, true, rules, true)
        }
        assertArrayEquals(before, file.readBytes())
        assertTrue(cache.listFiles()!!.isEmpty())
        assertNoCopy(file)
    }

    @Test
    fun `中途失败不覆盖已有缓存也不留下半成品`() {
        val file = source(Dependency("example", root.name, "1", DependencyScope.RUNTIME))
        val jar = checkNotNull(PrimitiveLoader.relocateJar(file, rules))
        val before = jar.readBytes()
        val files = cache.listFiles()!!.toSet()
        assertThrows(IllegalStateException::class.java) {
            RelocationOutput(jar).use { output ->
                output.file().writeText("未写完")
                error("模拟重定位中断")
            }
        }
        assertArrayEquals(before, jar.readBytes())
        assertEquals(files, cache.listFiles()!!.toSet())
    }

    @Test
    fun `替换目标失败也只清理本次写入的半成品`() {
        val occupied = File(cache, "occupied.jar")
        assertTrue(occupied.mkdir())
        val other = File(occupied, "other")
        other.writeText("已有文件")
        assertThrows(IOException::class.java) {
            RelocationOutput(occupied).use { output ->
                output.file().writeText("新内容")
                output.commit()
            }
        }
        assertEquals("已有文件", other.readText())
        assertEquals(listOf(occupied), cache.listFiles()!!.toList())
    }
}
