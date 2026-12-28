package taboolib.common.classloader

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.ResourceLock
import org.junit.jupiter.api.parallel.Resources
import java.net.URLClassLoader

/**
 * 共享空间的注册表行为：进程级唯一、并发登记幂等、键污染隔离。
 */
@ResourceLock(Resources.SYSTEM_PROPERTIES)
class SharedLibrarySpaceTest {

    private val spaceKey = SharedLibrarySpace.REGISTRY_PREFIX + "loader"
    private val injectedKey = SharedLibrarySpace.REGISTRY_PREFIX + "injected"

    @AfterEach
    fun cleanup() {
        System.getProperties().remove(spaceKey)
        System.getProperties().remove(injectedKey)
    }

    @Test
    fun `共享加载器的定义不依赖首个插件且回落时忽略已退出的参与者`() {
        val key = SharedLibrarySpace.REGISTRY_PREFIX + "participants"
        val previous = System.getProperties().remove(key)
        val parent = ClassLoader.getSystemClassLoader()
        val shared = SharedLibrarySpace.join(parent)
        val first = IsolatedClassLoader(emptyArray(), javaClass.classLoader)
        val second = IsolatedClassLoader(emptyArray(), javaClass.classLoader)
        try {
            assertSame(parent, shared.parent)
            assertNull(shared.javaClass.classLoader.parent)
            assertNull(shared.javaClass.classLoader.javaClass.classLoader)
            SharedLibrarySpace.registerParticipant(first)
            SharedLibrarySpace.registerParticipant(second)
            SharedLibrarySpace.registerParticipant(second)
            SharedLibrarySpace.unregisterParticipant(first)
            val participants = System.getProperties()[key] as List<*>
            assertSame(second, (participants.single() as java.lang.ref.WeakReference<*>).get())
            SharedLibrarySpace.unregisterParticipant(second)
            assertTrue(participants.isEmpty())
        } finally {
            first.close()
            second.close()
            shared.close()
            System.getProperties().remove(key)
            if (previous != null) System.getProperties()[key] = previous
        }
    }

    @Test
    fun `join 幂等返回同一实例`() {
        val parent = SharedLibrarySpaceTest::class.java.classLoader
        val first = SharedLibrarySpace.join(parent)
        val second = SharedLibrarySpace.join(parent)
        assertNotNull(first)
        assertSame(first, second, "并发/重复 join 必须返回进程级同一共享加载器")
        assertSame(first, SharedLibrarySpace.get())
    }

    @Test
    fun `join 的父加载器跳过插件加载器`() {
        // 构造一个名字含 PluginClassLoader 的模拟插件加载器链
        val root = URLClassLoader(arrayOf(), ClassLoader.getSystemClassLoader())
        val fakePlugin = FakePluginClassLoader(arrayOf(), root)
        val resolved = SharedLibrarySpace.findSharedParent(fakePlugin, false)
        assertSame(root, resolved, "共享空间父链必须跳过插件加载器，避免跨插件错误解析")
    }

    @Test
    fun `findSharedParent 跳过 IsolatedClassLoader 与插件加载器`() {
        val root = URLClassLoader(arrayOf(), ClassLoader.getSystemClassLoader())
        val fakePlugin = FakePluginClassLoader(arrayOf(), root)
        val isolated = IsolatedClassLoader(arrayOf(), fakePlugin)
        val resolved = SharedLibrarySpace.findSharedParent(isolated, false)
        assertSame(root, resolved, "IsolatedClassLoader 与其插件父级都应被跳过")
    }

    @Test
    fun `forceSystem 直接返回系统加载器`() {
        val resolved = SharedLibrarySpace.findSharedParent(SharedLibrarySpaceTest::class.java.classLoader, true)
        assertSame(ClassLoader.getSystemClassLoader(), resolved)
    }

    @Test
    fun `isPluginLoader 识别命名`() {
        val root = URLClassLoader(arrayOf(), ClassLoader.getSystemClassLoader())
        assertTrue(SharedLibrarySpace.isPluginLoader(FakePluginClassLoader(arrayOf(), root)))
        assertFalse(SharedLibrarySpace.isPluginLoader(root))
    }

    @Test
    fun `markInjected 首次返回 true 重复返回 false`() {
        assertTrue(SharedLibrarySpace.markInjected("reflex:test_a"))
        assertFalse(SharedLibrarySpace.markInjected("reflex:test_a"))
        assertTrue(SharedLibrarySpace.isInjected("reflex:test_a"))
        assertFalse(SharedLibrarySpace.isInjected("reflex:test_b"))
    }

    @Test
    fun `isInjected 不做子串误匹配`() {
        SharedLibrarySpace.markInjected("reflex:v1_2_6")
        assertFalse(SharedLibrarySpace.isInjected("reflex:v1_2"),
            "逗号分隔登记必须整键匹配，避免 v1_2 被 v1_2_6 误命中")
        assertFalse(SharedLibrarySpace.isInjected("v1_2_6"))
    }

    @Test
    fun `get 未创建时返回 null`() {
        System.getProperties().remove(spaceKey)
        assertNull(SharedLibrarySpace.get())
    }

    /** 模拟服务端插件类加载器命名（Bukkit/Paper 均以 PluginClassLoader 结尾） */
    private class FakePluginClassLoader(urls: Array<java.net.URL>, parent: ClassLoader) : URLClassLoader(urls, parent)
}
