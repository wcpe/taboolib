package taboolib.common.io

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.tabooproject.reflex.ReflexClass
import taboolib.common.util.CompositeClassMap
import kotlin.collections.AbstractMap
import kotlin.collections.AbstractSet
import kotlin.collections.LinkedHashMap

class ProjectScanStateTest {

    @Test
    fun `全量框架提供者复用原惰性映射`() {
        val source = lazyClassMap(
            "taboolib.alpha.First",
            "taboolib.beta.Second",
        )

        val filtered = filterFrameworkClasses(source, "taboolib")

        assertSame(source, filtered)
        assertEquals(2, filtered.size)
        assertEquals(setOf("taboolib.alpha.First", "taboolib.beta.Second"), filtered.keys)
        assertTrue(source.reads.isEmpty())
    }

    @Test
    fun `混合提供者只遍历键并按需读取命中类`() {
        val source = lazyClassMap(
            "taboolib.alpha.First",
            "taboolib.beta.Second",
            "taboolib.gamma.Third",
            "taboolib2.foreign.NotFramework",
            "taboolib",
            "business.ProviderClass",
        )

        val filtered = filterFrameworkClasses(source, "taboolib")

        assertNotSame(source, filtered)
        assertTrue(source.reads.isEmpty())
        assertEquals(3, filtered.size)
        assertEquals(
            setOf("taboolib.alpha.First", "taboolib.beta.Second", "taboolib.gamma.Third"),
            filtered.keys,
        )
        assertTrue(filtered.containsKey("taboolib.alpha.First"))
        assertFalse(filtered.containsKey("taboolib2.foreign.NotFramework"))
        assertFalse(filtered.containsKey("taboolib"))
        assertFalse(filtered.containsKey("business.ProviderClass"))
        assertEquals(null, filtered["taboolib2.foreign.NotFramework"])
        assertEquals(null, filtered["business.ProviderClass"])
        assertTrue(source.reads.isEmpty())

        val entryKeys = filtered.entries.asSequence().map { it.key }.toSet()
        assertEquals(
            setOf("taboolib.alpha.First", "taboolib.beta.Second", "taboolib.gamma.Third"),
            entryKeys,
        )
        assertTrue(source.reads.isEmpty())

        val selectedEntry = filtered.entries.first { it.key == "taboolib.beta.Second" }
        assertTrue(source.reads.isEmpty())
        assertSame(source.value, selectedEntry.value)
        assertEquals(mapOf("taboolib.beta.Second" to 1), source.reads)

        val selected = filtered.getValue("taboolib.gamma.Third")
        assertSame(source.value, selected)
        assertEquals(
            mapOf("taboolib.beta.Second" to 1, "taboolib.gamma.Third" to 1),
            source.reads,
        )

        val extra = lazyClassMap("taboolib.delta.Combined", "business.ExtraClass")
        val combined = CompositeClassMap(listOf(filtered, extra))
        val combinedKeys = combined.entries.asSequence().map { it.key }.toSet()
        assertEquals(
            setOf(
                "taboolib.alpha.First",
                "taboolib.beta.Second",
                "taboolib.gamma.Third",
                "taboolib.delta.Combined",
                "business.ExtraClass",
            ),
            combinedKeys,
        )
        assertTrue(extra.reads.isEmpty())
        assertEquals(
            mapOf("taboolib.beta.Second" to 1, "taboolib.gamma.Third" to 1),
            source.reads,
        )
    }

    private fun lazyClassMap(vararg keys: String): CountingLazyClassMap {
        return CountingLazyClassMap(keys)
    }

    private class CountingLazyClassMap(
        keys: Array<out String>,
    ) : AbstractMap<String, ReflexClass>() {

        val value: ReflexClass = ReflexClass.of(Stub::class.java, true)
        private val backing = LinkedHashMap(keys.associateWith { value })
        val reads = LinkedHashMap<String, Int>()

        override val size: Int
            get() = backing.size

        override fun containsKey(key: String): Boolean {
            return backing.containsKey(key)
        }

        override fun get(key: String): ReflexClass? {
            if (!backing.containsKey(key)) {
                return null
            }
            reads[key] = (reads[key] ?: 0) + 1
            return backing.getValue(key)
        }

        override val entries: Set<Map.Entry<String, ReflexClass>>
            get() = object : AbstractSet<Map.Entry<String, ReflexClass>>() {

                override val size: Int
                    get() = backing.size

                override fun iterator(): Iterator<Map.Entry<String, ReflexClass>> {
                    val keys = backing.keys.iterator()
                    return object : Iterator<Map.Entry<String, ReflexClass>> {

                        override fun hasNext(): Boolean {
                            return keys.hasNext()
                        }

                        override fun next(): Map.Entry<String, ReflexClass> {
                            val key = keys.next()
                            return object : Map.Entry<String, ReflexClass> {

                                override val key: String = key

                                override val value: ReflexClass
                                    get() {
                                        reads[key] = (reads[key] ?: 0) + 1
                                        return backing.getValue(key)
                                    }
                            }
                        }
                    }
                }
            }
    }

    private class Stub
}
