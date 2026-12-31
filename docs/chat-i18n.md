# 文本组件与国际化

本页覆盖 6.5.1 的 `minecraft-chat` 与 `minecraft-i18n`。模块入口、版本和组合见 [模块索引](modules.md)；命令/事件中的发送者处理见 [命令与事件](commands-events.md)。

## 前提与安装

使用构建插件 **3.1.0**，框架版本 **6.5.1**，在业务工程的 `taboolib { env { ... } }` 中安装模块：

```kotlin
import io.izzel.taboolib.gradle.*

taboolib {
    env {
        install(Bukkit, I18n) // I18n 已包含 minecraft-chat 与 basic-configuration
        sharedTabooLib = true
    }
    version { taboolib = "6.5.1"; coroutines = "1.8.1" }
}
```

只做组件而不做语言文件时可安装 `MinecraftChat`；不要为了同一组依赖同时安装 `MinecraftChat` 和 `I18n`。`I18n` 适用于 Bukkit、BungeeCord、Velocity 等提供 `ProxyCommandSender` 的平台；组件的旧版实现依赖运行时的 BungeeCord chat，Adventure 后端则由 `Components.useAdventure` 选择。

## 语言资源

默认从插件 JAR 的 `src/main/resources/lang/` 读取语言文件。文件名的主干就是语言代码，例如 `lang/zh_CN.yml`、`lang/en_US.yml`。首次加载会释放到 `plugins/<插件 id>/lang/<原文件名>`，之后以释放文件为准；这便于服主修改文本，但更新时应检查新增节点是否被自动迁移。

```yaml
# src/main/resources/lang/zh_CN.yml
welcome: "&a欢迎 {0}，当前语言是 {locale}!"

menu:
  title:
    type: text
    text: "&b设置"
  lines:
    - "&7第一行"
    - "&e第二行"

button:
  type: simpletext
  text: "[打开设置](command=/myplugin settings;hover=&e点击打开)"
```

资源读取器支持点路径：上面的 `menu.title` 和 `menu.lines` 是有效节点，类型节点必须包含 `type`（也接受 `==`）。普通标量会按文本节点读取，列表会成为 `TypeList`；因此不要把带 `type` 的节点再写成同级子节点。若要改根目录，可在初始化阶段调用 `Language.setRoot("i18n")`，此时释放路径变为 `i18n/<语言代码>/<文件名>`。

```kotlin
import taboolib.common.LifeCycle
import taboolib.common.platform.Awake
import taboolib.module.lang.Language

@Awake(LifeCycle.CONST)
fun configureLanguage() {
    Language.default = "zh_CN"
    // 只有需要显式声明代码或自定义映射时才调用；资源扫描通常已自动发现文件名。
    Language.addLanguage("zh_CN", "en_US")
    Language.enableFileWatcher = false
}
```

`Language.default` 只决定找不到玩家语言时的回退文件。玩家语言取自平台的 locale，并经过 `Language.languageCodeTransfer` 归一化；控制台使用 JVM 默认 locale。找不到对应文件时会依次回退到默认语言和第一个已加载文件。

## 发送和取值

`sendLang` 按发送者的语言发送节点；`asLangText` 取已经完成语言转换和参数替换的纯文本。缺失节点时，发送会显示 `{node}`，`asLangTextOrNull` 返回 `null`，不要把缺失当作空字符串吞掉。

```kotlin
import taboolib.common.platform.ProxyPlayer
import taboolib.module.lang.asLangText
import taboolib.module.lang.asLangTextList
import taboolib.module.lang.sendLang

fun sendWelcome(player: ProxyPlayer) {
    player.sendLang("welcome", player.name, "zh_CN" to "locale")
    val title = player.asLangText("menu.title")
    val lines = player.asLangTextList("menu.lines")
    player.sendMessage("标题=$title，行数=${lines.size}")
}
```

占位符由 `replaceWithOrder` 处理：`{0}`、`{1}` 使用参数位置；命名占位符可传 `Pair`，例如 `"{name}"` 配合 `"Alex" to "name"`。缺少参数时原样保留 `{n}`，所以不要依赖它自动变成空值。

```kotlin
import taboolib.module.lang.asLangText

val text = player.asLangText("welcome", "Alex", "Alex" to "locale")
```

文本在发送前会经过 `TextTransfer`。`minecraft-chat` 提供 `&a`、`&#RRGGBB` 等颜色转换；颜色模块不可用时会保留原字符串。若安装 `Kether`，`{{...}}` 形式还会交给 Kether 解释，例如语言文本里的 `"你好，{{player name}}"`，执行者就是当前发送者。动态脚本只应来自你控制的资源文件，详见 [脚本](scripts.md)。

## 组件、悬浮和点击

`Components.text` 创建 `ComponentText`，可追加翻译键、悬浮物品、点击命令，并发送给跨平台发送者。`sendTo` 对玩家发送 RawMessage，对控制台回退为带颜色纯文本。

```kotlin
import taboolib.common.platform.ProxyPlayer
import taboolib.module.chat.Components
import taboolib.module.chat.StandardColors

fun sendButton(player: ProxyPlayer) {
    Components.text("打开设置")
        .color(StandardColors.AQUA)
        .bold()
        .hoverText("点击后执行 /myplugin settings")
        .clickRunCommand("/myplugin settings")
        .sendTo(player)
}
```

还可使用 `clickSuggestCommand`、`clickCopyToClipboard`、`clickOpenURL`、`hoverItem`、`appendTranslation`。`toRawMessage()` 适合跨平台或保存 JSON，`toLegacyText()` 适合日志/控制台，`toPlainText()` 适合比较和测试。`Components.parseRaw` 只解析受信任的 JSON；无效 JSON 会由底层序列化器抛出异常。

SimpleComponent 适合配置驱动的短消息：

```kotlin
import taboolib.common.platform.ProxyPlayer
import taboolib.module.chat.component

fun sendConfigured(player: ProxyPlayer) {
    "[查看](command=/myplugin info;hover=&e查看状态)".component()
        .buildColored()
        .sendTo(player)
}
```

若希望语言文件中的 `simpletext` 节点走点击/悬浮解析，启用 `Language.enableSimpleComponent = true`；否则 `text` 节点只调用普通 `sendMessage`。不要把玩家输入直接拼入 `command`、`open_url` 或原始 JSON，先做白名单和长度校验。

## 线程和平台边界

语言文件首次解析会在初始化阶段建立内存节点，缺失节点的文件迁移通过异步任务写回磁盘；重载和文件监听不应在命令热路径中反复触发。玩家发送、RawMessage 和 Bukkit/Adventure 对象必须在平台允许的线程执行；Folia 下实体/区域操作使用 `submitEntityOwned` 或 `submitLocationOwned`，见 [调度](scheduling.md)。纯 `asLangText` 可以先在异步线程计算，但最终 `sendMessage` 回到发送者所属线程。

## 验证与排错

1. 构建后确认 JAR 中有 `lang/zh_CN.yml`，并首次启动后检查 `plugins/<插件 id>/lang/zh_CN.yml`。
2. 用两个不同 locale 的玩家执行同一命令，确认分别命中 `zh_CN` 与 `en_US`；控制台应命中默认语言或 JVM locale。
3. 缺失节点应显示 `{node}`；缺失参数应保留 `{0}`，这两种现象都说明读取链路已运行。
4. 点击组件无效时先检查使用的是 `sendTo`/`buildColored().sendTo`，而不是把 `toPlainText()` 当作组件发送。
5. 颜色未转换时检查是否安装 `MinecraftChat`，以及是否把 `Language.enableSimpleComponent` 与 `type: simpletext` 配成了预期组合。
6. 语言文件不更新时删除错误的释放文件仅用于一次排查，之后重新启动；正式环境优先检查文件权限、文件名大小写和 `Language.path`/`setRoot` 配置。

相关功能： [模块索引](modules.md) · [命令与事件](commands-events.md) · [调度](scheduling.md) · [脚本](scripts.md)。
