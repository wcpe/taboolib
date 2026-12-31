# Kether、JavaScript 与 Jexl

本页只讲 TabooLib 6.5.1 已实现的脚本入口。先从 [模块索引](modules.md) 选择模块；脚本执行往往会读配置或访问玩家，命令/事件入口仍应遵守 [调度](scheduling.md) 的线程规则。

## 先选哪一种

| 需求 | 推荐 | 需要安装 | 备注 |
| --- | --- | --- | --- |
| 配置驱动动作、等待、变量、玩家上下文 | Kether | `Kether` | 有动作注册表、缓存和异步 `CompletableFuture` |
| 已经有 JavaScript 代码或只需 Nashorn 语法 | JavaScript | `JavaScript` | 提供 `compileJS`，没有安全沙盒 |
| 只做算术、条件和对象属性表达式 | Jexl | `Jexl` | `compileToExpression`/`compileToScript`，可调严格和安全选项 |
| Kether 内计算表达式 | Kether 自带 `calc`/`invoke` | `Kether` | 内部使用 Jexl 3.2.1，不等同于独立 `JexlCompiler` 配置 |

三个模块都应使用构建插件 **3.1.0**、框架 **6.5.1**。`Kether` 的模块定义还包含聊天、国际化、Bukkit NMS 和配置等前置；`JavaScript`、`Jexl` 需要显式 `install(JavaScript)`、`install(Jexl)`。运行时声明的版本为 Nashorn Core **15.4**、Commons JEXL **3.2.1**；构建插件会按模块的运行时依赖规则处理，不要把未重定位的同名库手工塞进最终插件。

```kotlin
import io.izzel.taboolib.gradle.*

taboolib {
    env {
        install(Bukkit, Kether, JavaScript, Jexl)
        sharedTabooLib = true
    }
    version { taboolib = "6.5.1"; coroutines = "1.8.1" }
}
```

## Kether：动作脚本

`KetherShell.eval` 返回 `CompletableFuture<Any?>`，脚本默认包装为 `def main = { ... }` 并使用 `KetherShell.mainCache`。`ScriptOptions` 可设置发送者、变量、命名空间、缓存和沙盒。

```kotlin
import taboolib.common.platform.ProxyCommandSender
import taboolib.module.kether.KetherShell
import taboolib.module.kether.ScriptOptions
import java.util.concurrent.CompletableFuture

fun runInternal(sender: ProxyCommandSender): CompletableFuture<Any?> {
    return KetherShell.eval(
        "seq [ literal one literal two ]",
        ScriptOptions.builder()
            .sender(sender)
            .set("source", "internal")
            .build()
    )
}
```

上例的结果是 `two`。如果不需要异步动作且只想把语言文本中的 `{{...}}` 展开，可以用 `KetherFunction.parse`；它会等待不到异步结果时使用 `getNow(null)`，所以不适合数据库、网络或 `wait` 等异步动作。

```kotlin
import taboolib.common.platform.ProxyCommandSender
import taboolib.module.kether.KetherFunction
import taboolib.module.kether.ScriptOptions

fun interpolate(sender: ProxyCommandSender): String {
    return KetherFunction.parse(
        "玩家={{get who}}",
        ScriptOptions.builder().sender(sender).set("who", sender.name).build()
    )
}
```

在 `Kether` 内可使用 `get name`、`literal value`、`seq [...]` 等动作。动作是全局注册表的一部分，但脚本缓存按当前插件上下文隔离；修改或卸载自定义动作后应避免继续复用旧缓存。需要将脚本结果回传玩家时，不要在 `whenComplete` 中直接跨线程操作实体；使用 `submitEntityOwned`，见 [调度](scheduling.md)。

### Kether 中嵌入 JavaScript/Jexl

Kether 提供 `$`、`js`、`javascript` 动作，脚本绑定包含 `sender`、`server` 和当前 Frame 的变量；执行异常会打印堆栈并完成一个空结果。Kether 还提供 `calc`/`calculate`（Jexl 表达式）和 `invoke`（Jexl 脚本），自动上下文默认包含 `script`、`sender`、`console`。

```text
# 仅示意受信任的配置内容
calc "1 + 2"
invoke "var x = 1; x + 2"
```

如果脚本来源是玩家输入，不能让它直接走 `js`、`invoke` 或任意 Kether 动作；动作和底层表达式都不是面向不可信代码的权限沙盒。

## 异常和沙盒

正常模式下，`KetherShell.eval` 的 Future 可能以异常完成；用 `whenComplete` 记录或转换错误，不要静默丢弃。`ScriptOptions.sandbox = true` 会调用 `runKether`：解析/运行异常被捕获并打印 Kether 错误，`eval` 返回完成值为 `null` 的 Future，`KetherFunction.parse` 返回 `"ERROR"`。`detailError = true` 才会输出完整堆栈。

```kotlin
import taboolib.module.kether.KetherShell
import taboolib.module.kether.ScriptOptions

fun safeEval(source: String) = KetherShell.eval(
    source,
    ScriptOptions.builder().sandbox(true).detailError(false).build()
).whenComplete { value, error ->
    if (error != null) {
        // 只记录业务可读信息；不要把脚本源码和玩家输入直接拼到日志。
        println("Kether 失败：${error.message}")
    }
}
```

沙盒只负责把 Kether 异常变成可处理结果，**不是** JavaScript/Jexl 的安全隔离。脚本可以访问由动作暴露的对象；Nashorn 还具备 JavaScript 与宿主对象互操作能力。只允许管理员维护的 JAR/YAML 脚本，加载前做来源、权限和长度校验；不可信文本应改为白名单命令或数据表达式。

## JavaScript：只编译受信任代码

`script-javascript` 暴露 `String.compileJS()` 和 `Reader.compileJS()`，底层是 JDK Nashorn 或自动加载的 Nashorn Core 15.4。编译失败可能返回 `null`，执行失败抛出脚本异常。

```kotlin
import taboolib.common5.compileJS

fun calculateByJs(): Any? {
    val compiled = "1 + 2".compileJS() ?: error("JavaScript 编译失败")
    return compiled.eval()
}
```

`CompiledScript` 可以缓存，但不要把配置值直接拼成代码；把数据作为绑定变量传入并限制可调用 API。TabooLib 没有为 `compileJS` 提供权限白名单，`try/catch` 只能改善故障处理，不能把不可信脚本变安全。

## Jexl：表达式优先

独立 `script-jexl` 提供 `JexlCompiler`。默认编译器使用非严格模式、256 条缓存和关闭变量收集；可显式打开 `strict`、`silent`、`safe` 或调整缓存。

```kotlin
import taboolib.expansion.compileToExpression

fun calculate(price: Int, count: Int): Any? {
    val expression = "price * count".compileToExpression()
    return expression.eval(mapOf("price" to price, "count" to count))
}
```

需要多语句脚本时改用 `compileToScript()`；编译和 `eval` 都可能抛出异常，调用方应在配置加载或管理命令中捕获，而不是在每个玩家事件里重新编译。

```kotlin
import taboolib.expansion.JexlCompiler

val compiler = JexlCompiler.new()
    .strict(true)
    .safe(true)
    .cache(128)
val rule = compiler.compileToExpression("amount > limit")
val allowed = rule.eval(mapOf("amount" to 10, "limit" to 5)) == true
```

`safe(true)` 是 Jexl 引擎选项，不是通用的进程级安全边界；仍然只对受信任表达式开放命名空间、对象和方法。

## 验证与排错

1. 构建后确认 `META-INF/taboolib/version.properties` 为 `taboolib=6.5.1`，并确认所用入口对应的模块已安装。
2. Kether 先用 `seq [ literal one literal two ]` 验证解析器，再用变量 `get who` 验证 `ScriptOptions` 绑定。
3. JavaScript 若 `compileJS()` 为 `null`，检查 `JavaScript` 模块和运行时 Nashorn 依赖；执行异常看调用栈而不是把返回值当作成功。
4. Jexl 若属性访问结果为 `null`，检查变量名、`strict` 设置和传入 `Map`；表达式应在低频路径预编译并缓存。
5. Kether 语言文本中的 `{{...}}` 不生效时，确认安装的是 `Kether` 而非只有 `I18n`，并检查发送者是否传入 `ScriptOptions.sender`。
6. 不要在主线程 `join`/`get` 脚本 Future，也不要在脚本回调中直接操作 Folia 实体；异步结果回到实体归属调度器。

相关页面： [模块索引](modules.md) · [语言与聊天](chat-i18n.md) · [调度](scheduling.md) · [命令与事件](commands-events.md)。
