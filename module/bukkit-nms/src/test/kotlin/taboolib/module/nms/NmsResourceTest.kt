package taboolib.module.nms

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.tabooproject.reflex.Reflex
import org.tabooproject.reflex.ReflexRemapper
import taboolib.common.TabooLibContext
import java.util.UUID

class NmsResourceTest {

    private fun context() = TabooLibContext.of(UUID.randomUUID().toString())

    private fun reader(context: TabooLibContext): NmsIntField<ReaderEntity> {
        val previous = TabooLibContext.bind(context)
        return try {
            nmsIntField("packets")
        } finally {
            TabooLibContext.unbind(previous)
        }
    }

    @Test
    fun `共享声明类的两个插件仅复用各自的读取器`() {
        val a = context()
        val b = context()
        try {
            val first = reader(a)
            val second = reader(b)
            assertSame(first, reader(a))
            assertNotSame(first, second)
            a.releaseResources()
            assertThrows(IllegalStateException::class.java) { reader(a) }
            assertSame(second, reader(b))
            assertEquals(8, second(ReaderEntity().apply { advance() }))
        } finally {
            a.releaseResources()
            b.releaseResources()
        }
    }

    private class Remapper : ReflexRemapper {
        override fun field(name: String, field: String) = field
        override fun method(name: String, method: String, vararg parameter: Any?) = method
        override fun equals(other: Any?) = other is Remapper
        override fun hashCode() = 1
    }

    @Test
    fun `停用时按身份撤销映射器且不影响相等的其它实例`() {
        val a = context()
        val b = context()
        val first = Remapper()
        val second = Remapper()
        val before = Reflex.remapper.size
        try {
            a.resource(ReflexRegistration::class.java) { ReflexRegistration(first) }
            b.resource(ReflexRegistration::class.java) { ReflexRegistration(second) }
            b.resource(ReflexRegistration::class.java) { error("不能重复登记") }
            assertEquals(before + 2, Reflex.remapper.size)
            b.releaseResources()
            assertTrue(Reflex.remapper.any { it === first })
            assertFalse(Reflex.remapper.any { it === second })
        } finally {
            a.releaseResources()
            b.releaseResources()
        }
        assertEquals(before, Reflex.remapper.size)
    }
}
