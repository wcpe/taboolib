import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import taboolib.common5.Coerce
import taboolib.common5.format
import taboolib.common5.util.gzip
import taboolib.common5.util.ungzipToString

class CoerceFormatTest {

    @Test
    fun `默认四舍五入保留两位且支持显式精度`() {
        assertEquals(1.13, Coerce.format(1.125))
        assertEquals(-1.13, Coerce.format(-1.125, 2))
        assertEquals(1.125, Coerce.format(1.125, 3))
        assertEquals(130.0, Coerce.format(125.0, -1))
        assertEquals(1.13, 1.125.format())
        assertEquals(-1.13f, (-1.125f).format())
    }

    @Test
    fun `保留旧版整数舍入模式和转换失败的回退值`() {
        assertEquals(1.12, Coerce.format(1.125, 2, 6))
        assertEquals(-1.12f, Coerce.format(-1.125f, 2, 1))
        assertThrows(IllegalArgumentException::class.java) { Coerce.format(1.125, 2, 8) }
        assertEquals(0.0, 1.125.format(2, 8))
        assertEquals(0f, 1.125f.format(2, 8))
    }

    @Test
    fun `压缩支持指定缓冲区并兼容旧调用的非正值`() {
        val text = "压缩兼容性".repeat(64)
        for (size in listOf(1, 7, 1024, 0, -1)) {
            assertEquals(text, text.gzip(size).ungzipToString())
        }
    }
}
