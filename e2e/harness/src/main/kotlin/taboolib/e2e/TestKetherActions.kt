package taboolib.e2e

import taboolib.common.Test
import taboolib.module.kether.Kether
import taboolib.module.kether.KetherShell
import taboolib.module.kether.ScriptOptions
import java.util.concurrent.TimeUnit

/** 启动时单个解析器注册失败不一定阻止插件启用，须在真实宿主上验证注册和执行结果。 */
object TestKetherActions : Test() {

    override fun check(): List<Result> = listOf(
        sandbox("Kether:内置动作注册") {
            val actions = listOf("tell", "match", "size", "scale", "info", "if", "round", "split", "title", "loc", "range", "check")
            val missing = actions.filterNot { Kether.scriptRegistry.getParser(it).isPresent }
            check(missing.isEmpty()) { "缺少内置动作：$missing" }
        },
        sandbox("Kether:单参数组合解析") {
            check(evaluate("round literal 1.6") == 2)
        },
        sandbox("Kether:双参数组合解析") {
            check(evaluate("split literal a,b by literal ,") == listOf("a", "b"))
        },
        sandbox("Kether:条件分支") {
            check(evaluate("if literal true then literal ok else literal no") == "ok")
            check(evaluate("if literal false then literal no else literal ok") == "ok")
        },
        sandbox("Kether:步进范围") {
            check(evaluate("range 1 to 5 step 2") == listOf(1, 3, 5))
        }
    )

    private fun evaluate(source: String): Any? {
        return KetherShell.eval(source, ScriptOptions(useCache = false, sandbox = false)).get(5, TimeUnit.SECONDS)
    }
}
