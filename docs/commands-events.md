# 命令、权限与事件

这篇接着 [开发第一个 Bukkit 插件](getting-started.md) 的 Greeting 工程，覆盖最常用的命令 DSL、权限、补全、帮助文本和平台事件。命令只负责解析、校验和转交；数据库、网络请求等阻塞工作应交给 [调度指南](scheduling.md) 中的异步任务。

## 先安装对应模块

在 `build.gradle.kts` 的 `taboolib` 中保留 `install(Basic, Bukkit)`。命令帮助需要额外安装 `CommandHelper`：

```kotlin
import io.izzel.taboolib.gradle.*
taboolib {
    frameworkVersion = "6.5.1"
    coroutinesVersion = "1.8.1"
    install(Basic, Bukkit, CommandHelper)
}
```

`CommandHelper` 来自 `minecraft-command-helper`，同时带入文本和国际化依赖。只使用基础命令时不需要它。模块入口和组合关系见 [模块总表](modules.md)。
## 命令结构

`@CommandHeader` 定义根命令；`@CommandBody` 字段定义根执行器或子节点；`mainCommand` 和 `subCommand` 负责生成 DSL 节点。动态节点使用 `dynamic("参数名")`，这个名字也可以通过 `context["参数名"]` 读取。

文件：`src/main/kotlin/dev/example/greeting/GreetingCommand.kt`
```kotlin
package dev.example.greeting
import taboolib.common.Inject
import taboolib.common.platform.ProxyCommandSender
import taboolib.common.platform.command.CommandBody
import taboolib.common.platform.command.CommandHeader
import taboolib.common.platform.command.PermissionDefault
import taboolib.common.platform.command.mainCommand
import taboolib.common.platform.command.subCommand
import taboolib.expansion.createHelper
@Inject
@CommandHeader(
    name = "greet",
    aliases = ["hello"],
    description = "Greeting 示例命令",
    permission = "greeting.use",
    permissionDefault = PermissionDefault.TRUE,
)
object GreetingCommand {

    @CommandBody
    val main = mainCommand {
        execute<ProxyCommandSender> { sender, _, _ ->
            sender.sendMessage("你好，${sender.name}！")
        }
    }
    @CommandBody(description = "向指定对象发送消息")
    val say = subCommand {
        dynamic("message") {
            execute<ProxyCommandSender> { sender, context, _ ->
                sender.sendMessage(context["message"])
            }
        }
    }
    @CommandBody(
        aliases = ["reload"],
        permission = "greeting.admin",
        permissionDefault = PermissionDefault.OP,
        description = "重载 Greeting 配置",
    )
    val reload = subCommand {
        execute<ProxyCommandSender> { sender, _, _ ->
            sender.sendMessage("配置重载逻辑放在服务层，此处只回传结果。")
        }
    }
    @CommandBody(aliases = ["help"], permissionDefault = PermissionDefault.TRUE)
    val help = subCommand {
        createHelper()
    }
}
```

`@Inject` 让扫描器发现对象；不要手动调用命令注册器。根权限会在平台注册，子节点权限也会单独注册。`PermissionDefault.TRUE`、`FALSE`、`OP`、`NOT_OP` 是框架提供的四种默认值；没有权限字符串的节点不额外做权限过滤。

## 参数、补全与校验

动态节点默认接受任意非空文本。需要限制值时，在动态节点上调用 `restrict`；需要补全时调用 `suggestion`。补全函数只应读取内存数据，不要在玩家按下补全键时查询数据库。

```kotlin
import taboolib.common.platform.ProxyCommandSender
import taboolib.common.platform.command.subCommand
val mode = subCommand {
    dynamic("mode") {
        restrict<ProxyCommandSender> { _, _, argument ->
            argument in setOf("short", "long")
        }
        suggestion<ProxyCommandSender> { _, _ ->
            listOf("short", "long")
        }
        execute<ProxyCommandSender> { sender, context, _ ->
            sender.sendMessage("模式：${context["mode"]}")
        }
    }
}
```

`optional = true` 可让节点缺省；`hidden = true` 只隐藏字面节点的帮助和补全，不会撤销权限校验。复杂业务校验放在 service 层，命令执行器尽快返回错误或提交任务。

`CommandHelper` 的 `createHelper()` 会根据命令树生成用法并过滤无权节点；`createDescriptionHelper()` 适合展示带描述的列表。帮助节点应保持独立，不要覆盖根命令真正的执行器。

## 监听 Bukkit 事件

`@SubscribeEvent` 会在当前平台注册方法的第一个参数类型。Bukkit 事件可以直接使用 Bukkit API；事件回调仍然可能触发实体或区域状态操作，Folia 下应切到归属调度，详见 [调度与 Folia](scheduling.md#folia-归属执行)。

文件：`src/main/kotlin/dev/example/greeting/GreetingListener.kt`

```kotlin
package dev.example.greeting

import org.bukkit.event.player.PlayerJoinEvent
import taboolib.common.Inject
import taboolib.common.platform.event.EventPriority
import taboolib.common.platform.event.SubscribeEvent

@Inject
object GreetingListener {
    @SubscribeEvent(priority = EventPriority.NORMAL, ignoreCancelled = true)
    fun onPlayerJoin(event: PlayerJoinEvent) {
        event.player.sendMessage("欢迎来到服务器！")
    }
}
```

`priority` 支持 `LOWEST`、`LOW`、`NORMAL`、`HIGH`、`HIGHEST`、`MONITOR`；`ignoreCancelled = true` 表示已取消的可取消事件不再进入回调。`MONITOR` 只适合观察，不要在其中修改事件。
## 跨平台事件
同一个 `@SubscribeEvent` 扫描器会根据运行平台调用 Bukkit、BungeeCord、Velocity 或 AfyBroker 的注册入口。平台事件类型必须由目标平台模块提供；不要在只安装 `Velocity` 的工程中直接引用 Bukkit 事件。可选依赖场景使用 `OptionalEvent` 和 `bind`，在回调内通过 `event.get<实际类型>()` 或 `read` 访问。

```kotlin
import taboolib.common.Inject
import taboolib.common.platform.event.OptionalEvent
import taboolib.common.platform.event.SubscribeEvent

@Inject
object OptionalListener {
    @SubscribeEvent(bind = "com.example.OptionalEvent")
    fun onOptional(event: OptionalEvent) {
        val source = event.source
        // 这里只调用已确认存在的反射属性，不假定所有平台都有该事件。
    }
}
```

## 验证与避坑
1. 在业务工程执行 `./gradlew clean build`，确认命令类和监听器均进入 JAR。
2. 服务器中执行 `/greet`、`/greet say hello`、`/greet help`，确认帮助只显示当前发送者可用节点。
3. 使用非 OP 账号测试 `greeting.admin`；事件类无法找到时先检查平台依赖，确实可选时使用 `OptionalEvent`。
4. 不要在命令或监听器中直接做文件、数据库、HTTP 操作，也不要用 `Bukkit.isPrimaryThread()` 判断 Folia 区域归属。
