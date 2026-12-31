package taboolib.module.nms

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import taboolib.common.util.CompositeClassMap

class NmsProxyInnerClassesTest {

    /** 模拟延迟反序列化的类图，读取任何值都会让测试失败。 */
    private fun lazyClasses(names: List<String>) = object : AbstractMap<String, Nothing>() {
        override val entries: Set<Map.Entry<String, Nothing>> = names.mapTo(LinkedHashSet()) { name ->
            object : Map.Entry<String, Nothing> {
                override val key = name
                override val value: Nothing get() = error("不应反序列化 $key")
            }
        }
    }

    @Test
    fun onlyNamesAreReadAndDuplicateInnerClassesKeepTheirOrder() {
        val bind = "taboolib.module.nms.NMSItemTagImpl"
        val first = "$bind\$Companion"
        val nested = "$bind\$Companion\$1"
        val anonymous = "$bind\$1"
        val framework = lazyClasses(List(10000) { "taboolib.module.other.Unrelated$it" } +
            listOf(bind, first, "${bind}Other\$1", nested))
        val consumer = lazyClasses(listOf(first, anonymous, "plugin.Other\$1"))
        val combined = CompositeClassMap(listOf(framework, consumer))

        assertEquals(listOf(first, nested, anonymous), nmsProxyInnerClasses(combined, bind, "taboolib").toList())
        assertTrue(nmsProxyInnerClasses(combined, "taboolib.Absent", "taboolib").isEmpty())
    }

    @Test
    fun relocatedGroupsAndLibraryExclusionsMatchThePreviousFilter() {
        for (bind in listOf("plugin.nms.Proxy", "plugin.library.Proxy", "plugin.libs.Proxy", "other.nms.Proxy")) {
            val classes = linkedMapOf(bind to 1, "$bind\$1" to 2, "$bind\$Companion" to 3, "${bind}Other\$1" to 4)
            val expected = classes.filterKeys { ".library." !in it && ".libs." !in it && it.startsWith("plugin") }
                .filterKeys { it.startsWith("$bind\$") }.keys
            assertEquals(expected, nmsProxyInnerClasses(classes, bind, "plugin"))
        }
    }
}
