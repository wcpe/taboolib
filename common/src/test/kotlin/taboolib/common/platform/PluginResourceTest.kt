package taboolib.common.platform

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.ResourceLock
import org.junit.jupiter.api.parallel.Resources
import org.tabooproject.reflex.Reflex
import org.tabooproject.reflex.ReflexClass
import taboolib.common.LifeCycle
import taboolib.common.PrimitiveSettings
import taboolib.common.TabooLib
import taboolib.common.TabooLibContext
import taboolib.common.classloader.IsolatedClassLoader
import java.util.UUID

@ResourceLock(Resources.SYSTEM_PROPERTIES)
class PluginResourceTest {

    private fun context() = TabooLibContext.of(UUID.randomUUID().toString())

    private class First(private val calls: MutableList<Int>) : AutoCloseable {
        override fun close() { calls += 1 }
    }

    private class Second(private val calls: MutableList<Int>) : AutoCloseable {
        override fun close() {
            calls += 2
            error("关闭失败")
        }
    }

    @Test
    fun `生命周期中断时仍逆序关闭本插件的资源且保留首个异常`() {
        val a = context()
        val b = context()
        val previous = TabooLibContext.bind(a)
        val closed = mutableListOf<Int>()
        try {
            val first = a.resource(First::class.java) { First(closed) }
            assertSame(first, a.resource(First::class.java) { error("不重复创建") })
            assertNotSame(first, b.resource(First::class.java) { First(closed) })
            a.resource(Second::class.java) { Second(closed) }
            TabooLib.registerLifeCycleTask(LifeCycle.DISABLE, 0) { error("生命周期中断") }
            val failure = assertThrows(IllegalStateException::class.java) { PluginLifecycle.disable() }
            assertEquals("生命周期中断", failure.message)
            assertEquals("关闭失败", failure.suppressed.single().message)
            a.releaseResources()
            assertEquals(listOf(2, 1), closed)
            assertThrows(IllegalStateException::class.java) { a.resource(First::class.java) { First(closed) } }
            b.releaseResources()
            assertEquals(listOf(2, 1, 1), closed)
        } finally {
            TabooLibContext.unbind(previous)
        }
    }

    @Test
    fun `消费者同名重新加载不继承旧上下文`() {
        TabooLibContext.current()
        val name = UUID.randomUUID().toString()
        val consumer = TabooLibContext.of(name)
        consumer.releaseResources()
        val reloaded = TabooLibContext.of(name)
        try {
            assertNotSame(consumer, reloaded)
            reloaded.resource(First::class.java) { First(mutableListOf()) }
        } finally {
            reloaded.releaseResources()
        }
    }

    @Test
    fun `兜底清理从实际隔离入口查找反射库`() {
        val old = IsolatedClassLoader.INSTANCE
        val mode = PrimitiveSettings.IS_ISOLATED_MODE
        val ctx = context()
        val previous = TabooLibContext.bind(ctx)
        var resolved = false
        val isolated = object : IsolatedClassLoader(emptyArray(), javaClass.classLoader) {
            override fun loadClass(name: String, resolve: Boolean): Class<*> {
                if (name == Reflex::class.java.name) resolved = true
                return super.loadClass(name, resolve)
            }
        }
        try {
            PrimitiveSettings.IS_ISOLATED_MODE = true
            IsolatedClassLoader.INSTANCE = isolated
            ReflexClass.of(PluginResourceTest::class.java)
            ctx.stopped = true
            PluginLifecycle.disable()
            assertTrue(resolved)
            assertEquals(0, ReflexClass.reflexClassCacheMap.size())
        } finally {
            TabooLibContext.unbind(previous)
            IsolatedClassLoader.INSTANCE = old
            PrimitiveSettings.IS_ISOLATED_MODE = mode
            isolated.close()
        }
    }
}
