package taboolib.expansion

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Test

class CustomTypeTest {

    @Test
    fun `默认自定义类型按声明的类型还原无空构造器的实例`() {
        val codec = object : CustomType {
            override val type = ItemData::class.java
        }
        val original = ItemData("物品\"甲\"\n第二行", 42)
        val restored = codec.deserialize(codec.serialize(original))
        assertEquals(original, restored)
        assertNotSame(original, restored)
    }
}
