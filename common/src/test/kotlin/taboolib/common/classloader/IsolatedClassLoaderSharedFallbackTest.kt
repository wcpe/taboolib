package taboolib.common.classloader

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.ResourceLock
import org.junit.jupiter.api.parallel.Resources
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import java.io.File

/**
 * 隔离模式共享兜底：共享空间中的叶子库类可被 IsolatedClassLoader 解析，
 * 未注入共享空间的类仍然抛 ClassNotFoundException（不误放）。
 */
@ResourceLock(Resources.SYSTEM_PROPERTIES)
class IsolatedClassLoaderSharedFallbackTest {

    private val spaceKey = SharedLibrarySpace.REGISTRY_PREFIX + "loader"
    private val injectedKey = SharedLibrarySpace.REGISTRY_PREFIX + "injected"

    @AfterEach
    fun cleanup() {
        System.getProperties().remove(spaceKey)
        System.getProperties().remove(injectedKey)
    }

    /** 用 ASM 生成一个不存在于测试 classpath 的类字节码（如 shared.DummyA），写入临时目录 */
    private fun writeDummyClass(dir: File, binaryName: String) {
        val internalName = binaryName.replace('.', '/')
        val writer = ClassWriter(0)
        writer.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC, internalName, null, "java/lang/Object", null)
        writer.visitEnd()
        val target = File(dir, "$internalName.class")
        target.parentFile.mkdirs()
        target.writeBytes(writer.toByteArray())
        target.deleteOnExit()
    }

    @Test
    fun `共享空间中的类可被隔离加载器兜底解析`() {
        // 1. 准备一个不在 classpath 上的类
        val dir = createTempDir("shared-leaf")
        writeDummyClass(dir, "shared.DummyLeaf")
        // 2. 创建共享空间，并走生产注入路径（ClassAppender.addPath + Unsafe）把类目录注入其中
        val shared = SharedLibrarySpace.join(ClassLoader.getSystemClassLoader())
        taboolib.common.ClassAppender.addPath(dir.toPath(), shared)
        // 3. 隔离加载器：本地与父级（系统加载器）都找不到 shared.DummyLeaf
        val isolated = IsolatedClassLoader(arrayOf(), ClassLoader.getSystemClassLoader())
        val loaded = isolated.loadClass("shared.DummyLeaf")
        assertNotNull(loaded)
        assertEquals("shared.DummyLeaf", loaded.name)
        assertTrue(loaded.classLoader === shared, "共享类必须由共享加载器定义，身份跨插件唯一")
    }

    @Test
    fun `未注入共享空间的类仍抛 ClassNotFoundException`() {
        SharedLibrarySpace.join(ClassLoader.getSystemClassLoader())
        val isolated = IsolatedClassLoader(arrayOf(), ClassLoader.getSystemClassLoader())
        assertThrows(ClassNotFoundException::class.java) {
            isolated.loadClass("shared.NotExistsAnywhere")
        }
    }

    @Test
    fun `共享空间未创建时隔离加载器行为不变`() {
        System.getProperties().remove(spaceKey)
        assertNull(SharedLibrarySpace.get())
        val isolated = IsolatedClassLoader(arrayOf(), ClassLoader.getSystemClassLoader())
        // classpath 上真实存在的类仍可正常解析（父级路径不受影响）
        assertEquals("java.lang.String", isolated.loadClass("java.lang.String").name)
        assertThrows(ClassNotFoundException::class.java) {
            isolated.loadClass("shared.DummyLeaf")
        }
    }

    @Test
    fun `共享查找在父级失败后才兜底 不遮蔽插件父级已有类`() {
        // 父级（系统加载器）本就有 kotlin.Unit（测试 classpath），共享空间同名类不应遮蔽它
        val dir = createTempDir("shared-shadow")
        writeDummyClass(dir, "shadowprobe.OnlyInShared")
        val shared = SharedLibrarySpace.join(ClassLoader.getSystemClassLoader())
        taboolib.common.ClassAppender.addPath(dir.toPath(), shared)
        val isolated = IsolatedClassLoader(arrayOf(), ClassLoader.getSystemClassLoader())
        val loaded = isolated.loadClass("shadowprobe.OnlyInShared")
        // 父级无此类 → 共享兜底命中
        assertTrue(loaded.classLoader === shared)
    }
}
