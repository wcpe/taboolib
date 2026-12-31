# Bukkit 工具、Hook 与导航

本文对应构建插件 3.1.0 的 `BukkitUtil`、`BukkitHook`、`BukkitNavigation`、`BukkitFakeOp` 和相关组合。完整模块名与依赖关系见[模块索引](modules.md)，项目仓库和 Provider 配置见[入门](getting-started.md)，涉及玩家或区块的任务必须遵守[调度指南](scheduling.md)。

## 1. 组合与前置

```kotlin
import io.izzel.taboolib.gradle.Bukkit
import io.izzel.taboolib.gradle.BukkitHook
import io.izzel.taboolib.gradle.BukkitNavigation
import io.izzel.taboolib.gradle.BukkitUtil
import io.izzel.taboolib.gradle.Basic

taboolib {
    env {
        install(Basic, Bukkit, BukkitUtil, BukkitHook, BukkitNavigation)
        sharedTabooLib = true
    }
    version { taboolib = "6.5.1"; coroutines = "1.8.1" }
}
```

`BukkitHook` 编译时只声明 Vault 1 和 PlaceholderAPI 2.10.9 的 compileOnly 依赖；运行服仍须自行安装对应插件及其经济/权限服务。没有前置时不要把扩展函数当作一定可用能力。

## 2. XSeries 与 ItemBuilder

`bukkit-util` 提供 `buildItem`、`modifyMeta`、`isAir` 等工具；`bukkit-xseries` 提供 `XMaterial`。菜单和奖励物品优先用 `XMaterial`，让 TabooLib 负责版本映射。

```kotlin
package dev.example.items

import taboolib.library.xseries.XMaterial
import taboolib.platform.util.buildItem

fun rewardItem() = buildItem(XMaterial.PLAYER_HEAD) {
    name = "奖励"
    lore += "跨版本物品"
    amount = 1
    shiny()
    hideAll()
}
```

`ItemBuilder` 还支持数量、lore、ItemFlag、附魔、药水、头颅、不可破坏、CustomModelData，以及按服务端版本尝试设置的 itemName、tooltipStyle、itemModel。代码应把可选的新版本字段当作兼容增强，不要以它们作为旧服必备逻辑。

## 3. PlaceholderAPI：可选替换和注册扩展

字符串替换函数在缺少 PlaceholderAPI 类时捕获 `NoClassDefFoundError` 并原样返回；这适合可选显示文本，但不能把原样返回误判为替换成功。

```kotlin
import org.bukkit.entity.Player
import taboolib.platform.compat.PlaceholderExpansion
import taboolib.platform.compat.replacePlaceholder

object WelcomePlaceholders : PlaceholderExpansion {
    override val identifier = "welcome"

    override fun onPlaceholderRequest(player: Player?, args: String): String {
        return when (args) {
            "name" -> player?.name ?: "未知玩家"
            else -> ""
        }
    }

    fun render(player: Player): String {
        return "欢迎 %welcome_name%".replacePlaceholder(player)
    }
}
```

实现接口的对象由框架在 `ENABLE` 生命周期发现并注册；`identifier` 必须稳定，`enabled = false` 可禁用注册，`autoReload = true` 才会在扩展注销后重新注册。PAPI 不在服上时，注册不会成功，替换函数应保留可读的原始文本或业务默认值。

## 4. Vault：先检查服务，再调用

`VaultService` 只有在服务器存在 Vault 插件时才从 ServicesManager 取经济和权限 Provider。`getBalance`、`depositBalance`、`checkPermission` 等扩展内部使用非空断言，因此调用前必须检查对应能力：

```kotlin
import org.bukkit.entity.Player
import taboolib.platform.compat.VaultService
import taboolib.platform.compat.depositBalance
import taboolib.platform.compat.isEconomySupported

fun charge(player: Player, amount: Double): Boolean {
    if (!isEconomySupported || VaultService.economy == null) {
        player.sendMessage("当前服务器没有可用经济服务")
        return false
    }
    val response = player.depositBalance(amount)
    if (!response.transactionSuccess()) {
        player.sendMessage("经济操作失败：${response.errorMessage ?: "服务拒绝"}")
        return false
    }
    return true
}
```

权限服务同理使用 `isPermissionSupported`；Vault 插件存在但没有 Economy 或 Permission 注册时，能力仍是 false。不要在菜单点击热路径中同步访问外部数据库，Vault 只负责当前服务调用，复杂业务仍交给 Service 层。

## 5. 导航：计算和实体移动分开

`BukkitNavigation` 的 A* 路径由 `NodeEntity`、`NodeReader`、`PathFinder` 组成。`findPath` 会通过位置归属调度执行；它只返回 `Path?`，不会自动移动实体。

```kotlin
import org.bukkit.Location
import taboolib.module.navigation.NodeEntity
import taboolib.module.navigation.NodeReader
import taboolib.module.navigation.PathFinder
import taboolib.module.navigation.smooth

fun findWalkPath(origin: Location, target: Location) : List<org.bukkit.util.Vector> {
    val shape = NodeEntity(origin, height = 1.8, width = 0.6)
    val path = PathFinder(NodeReader(shape)).findPath(target, distance = 32f)
        ?: return emptyList()
    return path.smooth(shape)
}
```

导航参数包含实体高度、宽度、是否能过门、开门、漂浮和限制半径；目标不可达时必须处理 null。拿到路径后，逐点移动实体仍要用 `submitEntityOwned(entity)`；不要在异步线程读方块或直接 teleport。

## 6. FakeOp 的边界

`fakeOp()` 只返回一个代理玩家，使 `isOp()`、`hasPermission(String)` 和 `hasPermission(Permission)` 返回 true；它不修改玩家真实 OP 状态。`dispatchCommandAsOp` 在 NMS/Brigadier 层以全权限派发，同时给 Bukkit 命令源提供 FakeOp 代理，1.12 及以下回退到 Bukkit 派发。

```kotlin
import org.bukkit.entity.Player
import taboolib.expansion.dispatchCommandAsOp

fun runInternalCommand(player: Player) {
    // 仅用于插件明确允许的内部动作，不接受玩家任意输入。
    player.dispatchCommandAsOp("myplugin internal-refresh")
}
```

不要用 FakeOp 绕过玩家权限、把聊天输入拼进命令或替代正常权限设计。调用失败应记录业务结果并给出最小提示；NMS 不支持时不要把异常当作玩家可重试的权限错误。

## 7. 验收清单

- 无 PAPI 时占位符保持原文；有 PAPI 时 `%welcome_name%` 变成玩家名。
- 无 Vault、无 Economy Provider 或无 Permission Provider 时不会调用带 `!!` 的扩展。
- `XMaterial` 在目标旧版本能解析；物品名称、lore 和数量可观察。
- 导航不可达返回空/`null`，可达时返回节点序列，并在实体归属线程执行后续移动。
- FakeOp 测试确认玩家真实 `isOp` 未改变，内部固定命令可执行；不开放任意命令入口。