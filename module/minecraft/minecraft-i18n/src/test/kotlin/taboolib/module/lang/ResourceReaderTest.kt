package taboolib.module.lang

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import taboolib.module.configuration.Configuration

class ResourceReaderTest {

    private val reader = ResourceReader(ResourceReaderTest::class.java, migrate = false)

    private fun load(source: Configuration): HashMap<String, Type> {
        return hashMapOf<String, Type>().also { reader.loadNodes(source, it, "zh_CN") }
    }

    private fun parse(yaml: String) = Configuration.loadFromString(yaml.trimIndent())

    @Test
    fun nestedAndDottedPaths() {
        val nodes = load(parse("""
            messages:
              activity:
                none: 没有活动
            gui:
              admin:
                title: 管理面板
            command.help-header: 任务视图
            command.reload.done: 重载成功
            command-permission-denied: 没有权限
        """))
        assertEquals(setOf("messages.activity.none", "gui.admin.title", "command.help-header",
            "command.reload.done", "command-permission-denied"), nodes.keys)
        assertEquals("管理面板", (nodes["gui.admin.title"] as TypeText).text)
        assertEquals("任务视图", (nodes["command.help-header"] as TypeText).text)
    }

    @Test
    fun typedNodesAndListsStayIntact() {
        val nodes = load(parse("""
            gui:
              button:
                type: text
                text: 按钮
              hint:
                '==': text
                text: 提示
              lines:
                - 第一行
                - type: text
                  text: 第二行
                - '==': text
                  text: 第三行
            empty: []
        """))
        assertEquals(setOf("gui.button", "gui.hint", "gui.lines", "empty"), nodes.keys)
        assertEquals("按钮", (nodes["gui.button"] as TypeText).text)
        assertEquals("提示", (nodes["gui.hint"] as TypeText).text)
        assertEquals(listOf("第一行", "第二行", "第三行"), (nodes["gui.lines"] as TypeList).list.map { (it as TypeText).text })
        assertTrue((nodes["empty"] as TypeList).list.isEmpty())
    }

    @Test
    fun migrationKeepsLocalSiblingsAndCanReload() {
        val source = parse("""
            gui:
              admin:
                title: 默认标题
                hint:
                  type: text
                  text: 提示
                lines:
                  - 一
                  - 二
                body: |-
                  上
                  下
            command.help: 默认帮助
            command.reload: 已重载
            normal: 普通文本
        """)
        val local = """
            # 本地自定义
            gui:
              admin:
                title: 本地标题
            command.help: 本地帮助
        """.trimIndent()
        val base = load(source)
        val existing = load(parse(local))
        val missing = reader.missingNodes(base.keys, existing.keys)
        assertFalse("gui.admin.title" in missing)
        val append = missing.joinToString("\n") { reader.dumpNode(it, source[it]!!) }
        val reloaded = load(parse(local + "\n" + append))
        assertEquals(base.keys, reloaded.keys)
        assertEquals("本地标题", (reloaded["gui.admin.title"] as TypeText).text)
        assertEquals("本地帮助", (reloaded["command.help"] as TypeText).text)
        assertEquals("提示", (reloaded["gui.admin.hint"] as TypeText).text)
        assertEquals("上\n下", (reloaded["gui.admin.body"] as TypeText).text)
        assertEquals(2, (reloaded["gui.admin.lines"] as TypeList).list.size)
        assertTrue(reader.missingNodes(base.keys, reloaded.keys).isEmpty())
    }

    @Test
    fun migrationDoesNotOverwriteConflictingTypes() {
        val missing = reader.missingNodes(setOf("gui.title", "command", "gui2.title"), setOf("gui", "command.help"))
        assertEquals(listOf("gui2.title"), missing)
    }
}
