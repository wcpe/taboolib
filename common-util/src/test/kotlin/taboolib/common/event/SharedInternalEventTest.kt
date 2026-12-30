package taboolib.common.event

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import taboolib.common.TabooLibContext

class SharedInternalEventTest {

    private class Delivery : CancelableInternalEvent()
    private class Nested : InternalEvent()

    @Test
    @DisplayName("内部事件按订阅方运行，嵌套派发、主动撤销和卸载不会污染其他插件")
    fun isolatesListeners() {
        val bootstrap = TabooLibContext.current()
        if (!bootstrap.isClaimed) TabooLibContext.claim(bootstrap.name, bootstrap.sourceFile, bootstrap.owner)
        val first = TabooLibContext.claim("内部事件甲", null, Any())
        val second = TabooLibContext.claim("内部事件乙", null, Any())
        val previous = TabooLibContext.bind(first)
        val calls = arrayListOf<String>()
        try {
            InternalEventBus.listen<Delivery>(priority = -1) {
                assertSame(first, TabooLibContext.current())
                calls += "甲"
                it.isCancelled = true
            }
            InternalEventBus.listen<Nested> {
                assertSame(first, TabooLibContext.current())
                calls += "嵌套"
                throw IllegalArgumentException()
            }
            TabooLibContext.bind(second)
            val canceled = InternalEventBus.listen<Delivery> { error("已撤销的监听被调用") }
            canceled.cancel()
            canceled.cancel()
            InternalEventBus.listen<Delivery>(ignoreCancelled = true) { error("应忽略已取消的事件") }
            InternalEventBus.listen<Delivery> {
                assertSame(second, TabooLibContext.current())
                calls += "乙"
                assertThrows(IllegalArgumentException::class.java) { Nested().call() }
                assertSame(second, TabooLibContext.getBound())
            }
            TabooLibContext.bind(bootstrap)
            assertFalse(Delivery().callIf())
            assertSame(bootstrap, TabooLibContext.getBound())
            second.releaseResources()
            assertFalse(Delivery().callIf())
            assertEquals(listOf("甲", "乙", "嵌套", "甲"), calls)
        } finally {
            TabooLibContext.unbind(previous)
            second.releaseResources()
            first.releaseResources()
        }
        assertFalse(InternalEventBus.isListening(Delivery::class.java))
        assertFalse(InternalEventBus.isListening(Nested::class.java))
    }
}
