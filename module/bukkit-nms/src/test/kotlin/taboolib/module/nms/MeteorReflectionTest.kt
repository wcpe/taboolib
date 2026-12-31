package taboolib.module.nms

import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import java.net.URLClassLoader

class MeteorReflectionTest {

    class Entry

    @Test
    fun `重载后按新消费者解析同名类并保留显式加载器`() {
        val name = Entry::class.java.name
        val urls = arrayOf(Entry::class.java.protectionDomain.codeSource.location)
        val previous = URLClassLoader(urls, null).use { loader ->
            MeteorReflection.createClassFinder(loader).getClass(name, false).also {
                assertSame(loader, it.classLoader)
            }
        }
        URLClassLoader(urls, null).use { loader ->
            val finder = MeteorReflection.createClassFinder(loader)
            val current = loader.loadClass(name)
            assertNotSame(previous, current)
            assertSame(current, finder.getClass(name, false))
            assertSame(current, finder.getClass(name))
            assertSame(Entry::class.java, finder.getClass(name, false, javaClass.classLoader))
        }
    }
}
