package taboolib.common

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

class SharedOpenContainerTest {

    @Test
    @DisplayName("同一提供者内的调用按插件实例切换上下文，异常后也恢复调用方")
    fun dispatchesToTargetAndRestoresCaller() {
        val caller = TabooLibContext.current()
        val target = TabooLibContext.of("代理插件乙-1.0")
        val owner = Any()
        target.owner = owner
        val remote = SharedOpenContainer("代理插件乙", owner)
        val previous = TabooLibContext.bind(caller)
        try {
            target.awakenedClasses["回调"] = OpenListener { name, _ ->
                assertSame(target, TabooLibContext.current())
                if (name == "异常") throw IllegalArgumentException("模拟回调异常")
                OpenResult.successful(TabooLibContext.current().owner)
            }
            assertTrue(remote.isValid)
            assertSame(owner, remote.call("查询", arrayOf("参数")).value)
            assertSame(caller, TabooLibContext.getBound())
            assertThrows(IllegalArgumentException::class.java) { remote.call("异常", emptyArray()) }
            assertSame(caller, TabooLibContext.getBound())
        } finally {
            TabooLibContext.unbind(previous)
            target.releaseResources()
        }
        assertFalse(remote.isValid)
        assertThrows(IllegalStateException::class.java) { remote.call("查询", emptyArray()) }
    }

    @Test
    @DisplayName("代理插件重载后原有容器不能误调同名的新实例")
    fun staleContainerCannotCallReloadedOwner() {
        TabooLibContext.current()
        val name = "代理插件重载"
        val instance = Any()
        val old = TabooLibContext.of(name)
        old.owner = instance
        val remote = SharedOpenContainer(name, instance)
        old.releaseResources()

        val current = TabooLibContext.of(name)
        current.owner = Any()
        try {
            assertFalse(remote.isValid)
            assertTrue(SharedOpenContainer(name, current.owner!!).isValid)
            assertThrows(IllegalStateException::class.java) { remote.call("查询", emptyArray()) }
        } finally {
            current.releaseResources()
        }
    }
}
