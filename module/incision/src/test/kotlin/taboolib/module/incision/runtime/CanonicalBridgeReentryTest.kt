package taboolib.module.incision.runtime

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

class CanonicalBridgeReentryTest {

    @Test
    fun 桥接期间的嵌套调用不重复分发且后续调用正常() {
        val input = byteArrayOf(1)
        val binding = CanonicalBridge::class.java.getDeclaredField("bridgeClass").apply { isAccessible = true }
        val previous = binding.get(null)
        CountingBridge.calls = 0
        CanonicalBridge.bind(CountingBridge::class.java)
        try {
            repeat(2) {
                assertSame(input, CanonicalBridge.transformNative(null, "outer", input))
            }
            assertEquals(2, CountingBridge.calls)
        } finally {
            binding.set(null, previous)
        }
    }

    object CountingBridge {
        var calls = 0

        @JvmStatic
        fun transformNative(loader: ClassLoader?, name: String, bytes: ByteArray): ByteArray {
            calls++
            if (name == "outer") CanonicalBridge.transformNative(loader, "nested", bytes)
            return bytes
        }
    }
}
