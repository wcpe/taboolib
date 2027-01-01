# 配置资源、读取与重载

TabooLib 的 `basic-configuration` 提供 `@Config`、`@ConfigNode` 和 `Configuration`。这篇沿用 [开发第一个 Bukkit 插件](getting-started.md) 的 Greeting 工程，说明资源文件、类型读取、校验快照和安全重载。数据库配置等专用内容请看 [模块总表](modules.md) 的对应入口。

## 安装与资源文件

在 `build.gradle.kts` 中安装 `Basic`；`Bukkit` 负责插件运行环境：

```kotlin
import io.izzel.taboolib.gradle.*

taboolib {
    frameworkVersion = "6.5.1"
    coroutinesVersion = "1.8.1"
    install(Basic, Bukkit)
}
```

创建 `src/main/resources/config.yml`：

```yaml
enabled: true
greeting: "欢迎来到服务器"
max-retries: 3
```

`@Config` 会从插件资源释放文件到插件数据目录，再加载为 `Configuration`。`value` 是资源名，`target` 可指定落盘文件名；文件不存在或解析失败时不要继续使用半成品配置。

## 注入配置与节点

文件：`src/main/kotlin/dev/example/greeting/GreetingConfig.kt`

```kotlin
package dev.example.greeting

import taboolib.common.Inject
import taboolib.module.configuration.Config
import taboolib.module.configuration.ConfigNode
import taboolib.module.configuration.Configuration

@Inject
object GreetingConfig {

    @Config("config.yml", autoReload = true)
    lateinit var file: Configuration

    @ConfigNode("enabled")
    var enabled: Boolean = true

    @ConfigNode("greeting")
    lateinit var greeting: String

    @ConfigNode("max-retries")
    var maxRetries: Int = 3
}
```

`@ConfigNode` 在 `INIT` 阶段读取节点并赋值；显式写出节点名可以避免 Kotlin 字段名与 YAML 键名的歧义。也可以用 `@ConfigNode` 绑定 `ConfigNodeTransfer` 做自定义转换。访问配置对象前必须确认包含 `Basic`，否则字段不会被注入。

## 直接读取与快照

需要临时读取嵌套值时使用 `Configuration` 的节点 API；需要长期使用时建议转换成不可变快照，避免业务线程同时读写可变配置树：

```kotlin
package dev.example.greeting

import taboolib.module.configuration.Configuration

data class GreetingSnapshot(
    val enabled: Boolean,
    val greeting: String,
    val maxRetries: Int,
)

fun Configuration.readGreetingSnapshot(): GreetingSnapshot {
    return GreetingSnapshot(
        enabled = getBoolean("enabled", true),
        greeting = getString("greeting") ?: error("缺少 greeting"),
        maxRetries = getInt("max-retries", 3),
    )
}
```

`Configuration` 同时支持 YAML、TOML、JSON 和 HOCON；静态工厂可使用 `Configuration.loadFromFile`、`loadFromString` 或 `parse`。资源注入场景优先使用 `@Config`，不要在每次命令执行时重新打开文件。

## 校验后重载

`Configuration.reload()` 会从关联文件重新读取，并触发 `onReload` 回调；`loadFromString` 也会替换当前内容并触发回调。下面先保存旧文本，重载后验证范围，失败时恢复旧文本。恢复动作只修改配置内存，不要在回调里访问 Bukkit 世界。

文件：`src/main/kotlin/dev/example/greeting/GreetingConfig.kt` 追加：

```kotlin
fun reloadGreetingConfig(): Result<GreetingSnapshot> {
    val previous = file.saveToString()
    return runCatching {
        file.reload()
        val next = file.readGreetingSnapshot().also {
            require(it.maxRetries in 0..10) { "max-retries 必须在 0 到 10 之间" }
            require(it.greeting.isNotBlank()) { "greeting 不能为空" }
        }
        next
    }.recoverCatching { error ->
        file.loadFromString(previous)
        throw error
    }
}
```

如果配置对象带有 `@ConfigNode` 字段，重载和恢复都会重新触发节点同步；业务层应在成功时发布新的不可变快照，而不是让多个线程直接持有可变 `Configuration`。

## 自动重载与线程边界

`autoReload = true` 使用文件监听器，文件变化时在监听回调中重新加载配置。回调线程不是 Bukkit 主线程，也不是 Folia 区域线程：

- 回调中只做解析、校验和纯内存快照替换。
- 不要在 `onReload` 中发送玩家消息、修改世界、打开菜单或调用实体 API。
- 需要通知玩家时，把结果交给 `submitEntityOwned` 或合适的平台调度。
- 若配置变更需要数据库迁移或网络请求，先把纯配置快照交给 `submitAsync`，完成后再回到平台线程。

若不需要监听磁盘变化，省略 `autoReload`，在管理命令中显式调用 `reloadGreetingConfig`，更容易控制失败反馈。

## 读取、保存与类型

`Configuration` 常用方法包括 `getString`、`getBoolean`、`getInt`、`getList`、`getConfigurationSection`、`saveToString`、`saveToFile`、`loadFromFile` 和 `reload`。`saveToFile()` 使用关联文件；通过工厂从字符串创建的配置没有关联文件，调用无参保存会失败，应显式传入目标文件。

不要把 `Configuration` 当作线程间消息总线，也不要在主线程做大文件读写。配置体积较小且只读时，启动阶段创建快照；运行中变更时用原子引用替换快照。

## 验证与避坑

1. 在业务工程执行 `./gradlew clean build`，确认 `config.yml` 位于产物资源中。
2. 首次启动后编辑插件数据目录的 `config.yml`，检查 `autoReload` 是否刷新 `@ConfigNode` 字段。
3. 把 `max-retries` 改成 `99` 或删除 `greeting`，调用重载方法，确认返回失败且旧文本恢复。
4. 若看到“节点未找到”，先核对 YAML 键名、`@ConfigNode` 的 `value` 和资源文件路径；不要用默认值掩盖必需配置缺失。
5. 修改配置后要重建不可变快照；不要缓存 `getString` 结果却忘记处理 `reload`，否则业务会继续使用旧值。

配置模块 API 以本仓库 `module/basic/basic-configuration` 源码为准；命令重载入口可与 [命令、权限与事件](commands-events.md) 组合，调度边界见 [调度、生命周期与 Folia 归属](scheduling.md)。
