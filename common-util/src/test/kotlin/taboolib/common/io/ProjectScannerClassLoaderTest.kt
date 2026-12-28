package taboolib.common.io

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.api.parallel.Isolated
import org.tabooproject.reflex.Reflex
import taboolib.common.PrimitiveSettings
import taboolib.common.TabooLibContext
import taboolib.common.classloader.IsolatedClassLoader
import java.io.File
import java.net.URL
import java.net.URLClassLoader
import java.util.function.Supplier

/** 与平台启动一样，插件入口在父子两侧可见，运行期模块只在隔离加载器中可见。 */
@Isolated
class ProjectScannerClassLoaderTest {

    @TempDir
    lateinit var root: File

    @Test
    fun `独立插件的业务入口能直接调用隔离模块`() = withLoaders { url, _, isolated ->
        val entry = url.getClasses().getValue(Entry::class.java.name).newInstance() as Supplier<*>
        assertEquals("已调用模块", entry.get())
        assertSame(isolated, entry.javaClass.classLoader)
    }

    @Test
    fun `共享框架的消费者保留自己的同名业务类`() = withLoaders { url, _, _ ->
        URLClassLoader(arrayOf(url), null).use { consumer ->
            TabooLibContext.current().pluginClassLoader = consumer
            val entry = url.getClasses().getValue(Entry::class.java.name).newInstance() as Supplier<*>
            assertSame(consumer, entry.javaClass.classLoader)
        }
    }

    @Test
    fun `关闭隔离时不使用引导时创建的隔离加载器`() = withLoaders { url, plugin, _ ->
        PrimitiveSettings.IS_ISOLATED_MODE = false
        val entry = url.getClasses().getValue(Entry::class.java.name).newInstance() as Supplier<*>
        assertSame(plugin, entry.javaClass.classLoader)
    }

    @Test
    fun `显式传入的模块加载器优先于扫描默认值`() = withLoaders { url, plugin, _ ->
        val entry = url.getClasses(plugin).getValue(Entry::class.java.name).newInstance() as Supplier<*>
        assertSame(plugin, entry.javaClass.classLoader)
    }

    private fun withLoaders(test: (URL, ClassLoader, IsolatedClassLoader) -> Unit) {
        val pluginUrl = copyClass("plugin", Entry::class.java)
        val moduleUrl = copyClass("module", Module::class.java)
        URLClassLoader(arrayOf(pluginUrl), null).use { plugin ->
            IsolatedClassLoader(arrayOf(pluginUrl, moduleUrl), plugin).use { isolated ->
                val context = TabooLibContext.of(javaClass.name)
                val previous = TabooLibContext.bind(context)
                val oldPlugin = context.pluginClassLoader
                val oldLoader = IsolatedClassLoader.INSTANCE
                val oldMode = PrimitiveSettings.IS_ISOLATED_MODE
                try {
                    context.pluginClassLoader = plugin
                    IsolatedClassLoader.INSTANCE = isolated
                    PrimitiveSettings.IS_ISOLATED_MODE = true
                    test(pluginUrl, plugin, isolated)
                } finally {
                    // 各用例使用相同的业务类名，不能复用上一个加载器的解析结果。
                    Reflex.clearCaches()
                    PrimitiveSettings.IS_ISOLATED_MODE = oldMode
                    IsolatedClassLoader.INSTANCE = oldLoader
                    context.pluginClassLoader = oldPlugin
                    TabooLibContext.unbind(previous)
                }
            }
        }
    }

    private fun copyClass(directory: String, type: Class<*>): URL {
        val dir = root.resolve(directory)
        val path = type.name.replace('.', '/') + ".class"
        val file = dir.resolve(path)
        file.parentFile.mkdirs()
        checkNotNull(type.classLoader.getResourceAsStream(path)).use { file.writeBytes(it.readBytes()) }
        return dir.toURI().toURL()
    }

    class Entry : Supplier<String> {
        override fun get() = Module().read()
    }

    class Module {
        fun read() = "已调用模块"
    }
}
