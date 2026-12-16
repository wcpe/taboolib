package taboolib.common.shares

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LeafLibraryVersionTest {

    private fun cmp(a: String, b: String): Int =
        LeafLibraryVersion.parse(a).compareTo(LeafLibraryVersion.parse(b))

    @Test
    fun `数字段逐段比较`() {
        assertTrue(cmp("1.2.2", "1.2.1") > 0)
        assertTrue(cmp("1.2.10", "1.2.9") > 0)
        assertTrue(cmp("1.3.0", "1.2.9") > 0)
        assertTrue(cmp("2.0.0", "1.9.9") > 0)
        assertTrue(cmp("1.2.4", "1.2.4") == 0)
    }

    @Test
    fun `缺失段按零处理`() {
        assertTrue(cmp("1.2.4", "1.2") > 0)
        assertTrue(cmp("1.2.0", "1.2") == 0)
    }

    @Test
    fun `同数字下无后缀大于有后缀`() {
        assertTrue(cmp("1.2.6", "1.2.6-c62cfeb") > 0)
        assertTrue(cmp("1.2.6-c62cfeb", "1.2.6") < 0)
    }

    @Test
    fun `wcpe后缀按数值比较`() {
        assertTrue(cmp("1.2.5-wcpe.14", "1.2.5-wcpe.1") > 0)
        assertTrue(cmp("6.3.0-wcpe.14", "6.3.0-wcpe.6") > 0)
    }

    @Test
    fun `wcpe后缀大于散列与快照后缀`() {
        // fork 修订约定高于上游散列构建
        assertTrue(cmp("1.2.5-wcpe.1", "1.2.5-c62cfeb") > 0)
        assertTrue(cmp("6.3.0-wcpe.14", "6.3.0-0e3a911") > 0)
        assertTrue(cmp("6.2.4-wcpe.1", "6.2.4-wcpe-SNAPSHOT") > 0)
    }

    @Test
    fun `散列后缀之间稳定排序`() {
        assertTrue(cmp("6.3.0-0e3a911", "6.3.0-afd75a7") != 0)
        // 稳定性：自反相等、与字典序无关的确定性
        assertTrue(cmp("6.3.0-afd75a7", "6.3.0-afd75a7") == 0)
    }

    @Test
    fun `生产样本排序`() {
        val versions = listOf(
            "1.2.1", "1.2.2", "1.2.4", "1.2.5-wcpe.1", "1.2.6-c62cfeb"
        ).map(LeafLibraryVersion::parse)
        val sorted = versions.sorted().map { it.raw }
        assertEquals(
            listOf("1.2.1", "1.2.2", "1.2.4", "1.2.5-wcpe.1", "1.2.6-c62cfeb"),
            sorted
        )
    }

    @Test
    fun `无法解析的版本不抛异常`() {
        val v = LeafLibraryVersion.parse("not-a-version")
        assertEquals("not-a-version", v.raw)
        // 应能与正常版本比较而不抛错
        cmp("not-a-version", "1.2.1")
    }
}
