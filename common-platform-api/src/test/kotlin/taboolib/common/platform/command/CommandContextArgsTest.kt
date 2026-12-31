package taboolib.common.platform.command

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import taboolib.common.platform.command.component.CommandBase
import taboolib.common.platform.command.component.CommandComponentDynamic

/**
 * 新/旧解析器下 args()、get(id) 对末尾 dynamic 的合并行为
 *
 * @author sky
 */
class CommandContextArgsTest {

    private fun command(newParser: Boolean) = CommandStructure(
        "test",
        emptyList(),
        "",
        "",
        "",
        "",
        PermissionDefault.OP,
        emptyMap(),
        newParser,
    )

    private fun context(newParser: Boolean, rawArgs: Array<String>, index: Int, dynamicComment: String): CommandContext<Any?> {
        val base = CommandBase()
        val dynamic = CommandComponentDynamic(dynamicComment, "", index, false, "")
        dynamic.parent = base
        return CommandContext(
            sender = null,
            command = command(newParser),
            name = "test",
            commandCompound = base,
            newParser = newParser,
            rawArgs = rawArgs,
            index = index,
            currentComponent = dynamic,
        )
    }

    @Test
    fun `new parser merges trailing tokens for last dynamic like legacy`() {
        val ctx = context(true, arrayOf("api", "eval", "tell", "1"), 2, "script")
        assertEquals("tell 1", ctx.self())
        assertEquals("tell 1", ctx.get("script"))
    }

    @Test
    fun `legacy parser merges trailing tokens`() {
        val ctx = context(false, arrayOf("api", "eval", "tell", "1"), 2, "script")
        assertEquals("tell 1", ctx.self())
        assertEquals("tell 1", ctx.get("script"))
    }

    // 直接验证旧插件仍能按相对偏移和绝对位置取值。
    @Suppress("DEPRECATION")
    @Test
    fun `旧位置接口保留参数合并及布尔解析差异`() {
        for (parser in listOf(true, false)) {
            val ctx = context(parser, arrayOf("7", "1.5", "TRUE", "tell", "1"), 3, "script")
            assertEquals(7, ctx.int(-3))
            assertEquals(7, ctx.intAt(0))
            assertEquals(1.5, ctx.double(-2))
            assertEquals(1.5, ctx.doubleAt(1))
            assertEquals(true, ctx.boolAt(2))
            assertThrows(IllegalArgumentException::class.java) { ctx.bool(-1) }
            assertEquals("tell 1", ctx.argumentOrNull(0))
            assertEquals("tell 1", ctx.getOrNull(3))
            assertNull(ctx.argumentOrNull(1))
            assertNull(ctx.getOrNull(-1))
        }
    }
}