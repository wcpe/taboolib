package taboolib.common.io

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.api.parallel.Isolated
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes.*
import org.tabooproject.reflex.ClassAnalyser
import org.tabooproject.reflex.ReflexClass
import org.tabooproject.reflex.ReflexClassMap
import taboolib.common.BinaryCache
import java.io.File
import java.net.URLClassLoader
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import java.util.jar.Manifest

@Isolated
class ScanCacheTest {
    @TempDir lateinit var root: File
    private val name = "taboolib.example.Duplicate"
    private val finder = ClassAnalyser.ClassFinder { null }
    private val cache get() = root.resolve("binary/scan-v2")
    private fun files(ext: String) = cache.listFiles().orEmpty().filter { it.extension == ext }

    private fun fixture(file: File, tag: String, multi: Boolean = false, inject: Boolean = true): File {
        val manifest = Manifest()
        manifest.mainAttributes.putValue("Manifest-Version", "1.0")
        if (multi) manifest.mainAttributes.putValue("Multi-Release", "true")
        JarOutputStream(file.outputStream(), manifest).use { out ->
            fun add(suffix: String, field: String, prefix: String = "") {
                val path = "taboolib/example/$suffix"
                val writer = ClassWriter(0)
                writer.visit(V1_8, ACC_PUBLIC, path, null, "java/lang/Object", null)
                writer.visitField(ACC_PUBLIC, field, "L$path;", null, null).visitEnd()
                writer.visitAnnotation("Lkotlin/Metadata;", true).apply {
                    visitArray("d2").apply { visit(null, field); visitEnd() }
                    visitEnd()
                }
                if (inject) writer.visitAnnotation("Ltaboolib/common/Inject;", true).visitEnd()
                writer.visitEnd()
                out.putNextEntry(JarEntry("$prefix$path.class").apply { time = 0 })
                out.write(writer.toByteArray())
                out.closeEntry()
            }
            add("Zulu", "Z")
            add("Duplicate", tag)
            add("Alpha", "A")
            if (multi) {
                add("Duplicate", "current", "META-INF/versions/9/")
                add("Duplicate", "future", "META-INF/versions/999/")
            }
        }
        return file
    }

    @Test
    fun 同名类与签名按当前输入及加载器隔离() {
        val a = fixture(root.resolve("a.jar"), "left")
        val b = fixture(root.resolve("b.jar"), "right")
        URLClassLoader(arrayOf(a.toURI().toURL()), null).use { left ->
            URLClassLoader(arrayOf(b.toURI().toURL()), null).use { right ->
                val shared = ReflexClass.of(left.loadClass(name))
                try {
                    listOf(b, a, a, b).parallelStream().forEach { file ->
                        val loader = if (file == a) left else right
                        val lookup = ClassAnalyser.ClassFinder { loader.loadClass(it) }
                        val scan = scanJar(file, lookup, root)
                        val type = scan.classes.getValue(name).structure
                        assertEquals(if (file == a) "left" else "right", type.fields.single().name)
                        val metadata = type.annotations.single { it.source.name == "kotlin.Metadata" }
                        assertEquals(listOf(if (file == a) "left" else "right"), metadata.property<List<String>>("d2"))
                        assertSame(loader, type.owner.instance!!.classLoader)
                        assertSame(loader, type.fields.single().fieldType.classLoader)
                    }
                    assertSame(shared, ReflexClass.of(left.loadClass(name)))
                    assertEquals(2, files("manifest").size)
                    assertTrue(files("part").isEmpty())
                } finally {
                    ReflexClass.clearReflexClassCache()
                }
            }
        }
    }

    @Test
    fun 主表按自然序写盘且冷热注册顺序一致() {
        val jar = fixture(root.resolve("first.jar"), "first")
        val original = scanJar(jar, finder, root)
        val alias = jar.copyTo(root.resolve("alias.jar"))
        var reads = 0
        val warm = scanJar(alias, finder, root) { reads++; ScanCache.fingerprint(it) }
        assertEquals(1, reads)
        val order = listOf("taboolib.example.Zulu", name, "taboolib.example.Alpha")
        assertEquals(order, original.classes.keys.toList())
        assertEquals(order, warm.classes.entries.map { it.key })
        assertEquals(order, warm.classes.values.map { it.name })
        assertEquals(order.sorted(), ReflexClassMap.deserializeFromFile(files("cache").single(), finder).keys.toList())
        assertEquals(order.sorted().joinToString("\n"), files("inject").single().readText())
        fixture(jar, "second")
        assertEquals("second", scanJar(jar, finder, root).classes.getValue(name).structure.fields.single().name)
        assertEquals("first", original.classes.getValue(name).structure.fields.single().name)
    }

    @Test
    fun 半写损坏与空名单不混淆() {
        val jar = fixture(root.resolve("test.jar"), "expected", inject = false)
        val digest = ScanCache.fingerprint(jar)!!
        val identity = ScanCache.open(digest, root)!!
        val cold = scanJar(jar, finder, root)
        assertTrue(identity.read(finder)!!.inject.isEmpty())
        assertEquals(0L, files("inject").single().length())
        assertNull(identity.publish(cold, finder) { false })
        assertNotNull(identity.read(finder))
        files("inject").single().renameTo(root.resolve("lost"))
        assertNull(identity.read(finder))
        scanJar(jar, finder, root)
        for (suffix in listOf("inject", "cache", "manifest")) {
            files(suffix).single().writeText("broken")
            assertNull(identity.read(finder))
            assertTrue(scanJar(jar, finder, root).inject.isEmpty())
            assertNotNull(identity.read(finder))
        }
    }

    @Test
    fun 摘要不可用或中途换包不得发布() {
        val jar = fixture(root.resolve("test.jar"), "expected")
        assertNotNull(scanJar(jar, finder, root) { null }.classes[name])
        assertNull(ScanCache.open("unknown", root))
        var calls = 0
        scanJar(jar, finder, root) { if (++calls == 1) ScanCache.fingerprint(it) else null }
        assertTrue(files("manifest").isEmpty())
        var called = false
        BinaryCache.save("test", "v:unknown:abc") { called = true; byteArrayOf() }
        assertNull(BinaryCache.read("test", "unknown") { true })
        BinaryCache.save("inject/platform-unknown", "ok") { called = true; byteArrayOf() }
        assertFalse(called)
    }

    @Test
    fun 不同类加载器可以复用同一份字节但不能共用类型() {
        val jar = fixture(root.resolve("same.jar"), "same")
        URLClassLoader(arrayOf(jar.toURI().toURL()), null).use { left ->
            URLClassLoader(arrayOf(jar.toURI().toURL()), null).use { right ->
                val views = listOf(left, right).map { loader ->
                    scanJar(jar, ClassAnalyser.ClassFinder { loader.loadClass(it) }, root).classes.getValue(name).structure
                }
                assertSame(left, views[0].fields.single().fieldType.classLoader)
                assertSame(right, views[1].owner.instance!!.classLoader)
                assertNotSame(views[0].owner.instance, views[1].owner.instance)
                assertEquals(1, files("manifest").size)
            }
        }
    }

    @Test
    fun 同优先级的类名冲突不能污染缓存() {
        val jar = root.resolve("collision.jar")
        JarOutputStream(jar.outputStream()).use { out ->
            for (path in listOf("fixture/Duplicate.class", "fixture.Duplicate.class")) {
                out.putNextEntry(JarEntry(path))
                out.closeEntry()
            }
        }
        assertThrows(IllegalArgumentException::class.java) { scanJar(jar, finder, root) }
        assertTrue(files("manifest").isEmpty())
    }

    @Test
    fun 换包后平台索引也会失效() {
        val jar = fixture(root.resolve("plugin.jar"), "left")
        val context = taboolib.common.TabooLibContext.of(javaClass.name)
        val previous = taboolib.common.TabooLibContext.bind(context)
        val old = context.sourceFile
        try {
            context.sourceFile = jar
            val first = BinaryCache.primarySrcVersion
            fixture(jar, "right")
            assertNotEquals(first, BinaryCache.primarySrcVersion)
        } finally {
            context.sourceFile = old
            taboolib.common.TabooLibContext.unbind(previous)
        }
    }

    @Test
    fun 复用索引仍检查同长度损坏且旧时间戳不能伪装命中() {
        val jar = fixture(root.resolve("large.jar"), "original")
        val sample = scanJar(jar, finder, root).classes.getValue(name)
        val cache = ScanCache.open("c".repeat(64), root)!!
        val many = (1..6000).associate { "sample.C$it" to sample }
        val original = ScanResult(many, setOf("sample.C1", "sample.C3"))
        assertNotNull(cache.publish(original, finder) { true })
        val large = files("cache").maxBy { it.length() }
        assertTrue(large.length() in 1048576..8388608)
        val first = cache.read(finder)!!
        val second = cache.read(finder)!!
        assertEquals(many.keys.toList(), second.classes.keys.toList())
        assertNotSame(first.classes.getValue("sample.C1"), second.classes.getValue("sample.C1"))
        val stamp = large.lastModified()
        java.io.RandomAccessFile(large, "rw").use {
            val offset = it.length() - 3
            it.seek(offset)
            val previous = it.read()
            it.seek(offset)
            it.write(previous xor 1)
        }
        assertTrue(large.setLastModified(stamp))
        assertNull(cache.read(finder))
        assertNotNull(cache.publish(original, finder) { true })
        assertNotNull(cache.read(finder))
        val side = files("inject").single { it.readText().startsWith("sample.") }
        side.writeText("sample.C1\nsample.C2")
        assertNull(cache.read(finder))
    }

    @Test
    fun 多版本只选择当前虚拟机可用的覆盖项() {
        val jar = fixture(root.resolve("multi.jar"), "base", multi = true)
        val table = scanJar(jar, finder, root).classes
        assertEquals(3, table.size)
        assertEquals(if (ScanCache.runtimeVersion >= 9) "current" else "base", table.getValue(name).structure.fields.single().name)
    }
}
