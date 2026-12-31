# Bukkit 菜单与物品界面

本文对应构建插件 3.1.0 的 `BukkitUI` 组合，包含 `bukkit-ui`、`bukkit-ui-12100`、`bukkit-ui-legacy`、`bukkit-util`、`bukkit-xseries`、`bukkit-nms`、`minecraft-chat`。先按[模块索引](modules.md)选择组合；项目基础配置见[入门](getting-started.md)，调度规则见[调度指南](scheduling.md)。

## 1. 安装模块与调用前提

```kotlin
import io.izzel.taboolib.gradle.Bukkit
import io.izzel.taboolib.gradle.BukkitUI
import io.izzel.taboolib.gradle.Basic

taboolib {
    env {
        install(Basic, Bukkit, BukkitUI)
        sharedTabooLib = true
    }
    version {
        taboolib = "6.5.1"
        coroutines = "1.8.1"
    }
}
```

`BukkitUI` 已带菜单、物品构建和跨版本材质所需模块，不要只安装 `bukkit-ui` 后再手工猜包。业务插件仍需安装 Bukkit 平台和 Provider；菜单调用必须发生在服务端允许的实体归属线程。

## 2. Chest：行、槽位和物品

`Chest` 的行数是 1 到 6，槽位按从 0 开始的原版容器槽位计算。`set(Int, …)` 直接写槽位，`map` 与字符槽位适合重复布局。使用 `XMaterial`，不要在跨版本示例中把新版本 `Material` 名称写死。

```kotlin
package dev.example.menu

import org.bukkit.entity.Player
import taboolib.common.platform.function.submitEntityOwned
import taboolib.library.xseries.XMaterial
import taboolib.module.ui.openMenu
import taboolib.module.ui.type.Chest
import taboolib.platform.util.buildItem

fun openConfirmMenu(player: Player) {
    submitEntityOwned(player, onRetired = { /* 玩家已卸载，不再打开菜单 */ }) {
        player.openMenu<Chest>("确认操作") {
            rows(1)
            set(4, XMaterial.EMERALD) {
                name = "确认"
                lore += "点击执行操作"
            }
            onClick(4) { click ->
                click.isCancelled = true
                click.clicker.sendMessage("已确认，槽位=${click.rawSlot}")
            }
            onClose {
                player.sendMessage("菜单已关闭")
            }
        }
    }
}
```

上例使用的导入均来自 `bukkit-ui`、`bukkit-util` 和 `common-platform-api`。`onClick(slot)` 会自动取消该槽位的点击，随后才执行回调；如果使用整页回调，写成 `onClick(lock = true) { … }` 才会自动锁定所有点击。

## 3. 防止取出、拖拽和主手串物品

展示型菜单推荐 `virtualize()` 或 `hidePlayerInventory()`。虚拟化会自动阻止点击；普通菜单若要展示物品而不允许拿走，至少用槽位点击回调取消事件，并在需要时锁定主手动作。

```kotlin
player.openMenu<Chest>("展示页") {
    rows(2)
    virtualize()
    set(0, XMaterial.DIAMOND) { name = "只读物品" }
    onClick(lock = true) { click ->
        click.isCancelled = true
        click.clicker.sendMessage("这是展示菜单")
    }
    onClose { clickEvent ->
        clickEvent.player.sendMessage("收到关闭事件")
    }
}
```

`handLocked(true)` 额外阻止丢弃、数字键换手、切换主手和从光标收集相似物品；它不是权限系统，也不能替代对业务按钮的校验。可存储物品请改用 `StorableChest`，装饰槽必须锁定并在回调中校验物品，而不是把普通 `Chest` 当仓库。

## 4. 关闭和虚拟页面差异

`onClose(once = true)` 默认只回调一次，因为原版可能连续发出两次关闭事件。`updateTitle` 默认跳过标题刷新产生的关闭回调。源码明确记载：虚拟化菜单调用 `player.closeInventory()` 时，某些服务端路径可能不会触发 `onClose`；需要稳定清理时同时在业务状态中记录会话，并在主动 `RemoteInventory.close()` 或玩家退出时清理。

插件停用时框架会关闭属于该插件的菜单；共享 Provider 场景会逐个检查菜单归属。不要在 `onClose` 中做数据库、网络或长时间文件 IO，先提交异步工作，再回到玩家实体归属线程更新界面。

## 5. 构建回调与线程

普通 `onBuild`、`onFinalBuild` 在实体归属线程执行；`onBuild(async = true)` 是异步回调，禁止在其中直接改 Bukkit Inventory、玩家或世界。Folia 下不要用 `Bukkit.isPrimaryThread()` 判断实体归属，也不要用全局 `submit` 包装玩家操作；使用 `submitEntityOwned(player)`，实体退役时用 `onRetired` 释放业务状态。

## 6. 可观察验收

1. 进入 Paper/Folia 测试服执行打开逻辑，确认窗口标题、9 或 18 个槽位和绿宝石出现。
2. 左键、右键、数字键、拖拽和丢弃都不能把展示物品带出；点击回调能看到 `rawSlot == 4`。
3. 关闭菜单后只收到一次业务关闭处理；刷新标题时不误触发清理。
4. Folia 下确认 `submitEntityOwned` 回调可执行；玩家卸载或退出后 `onRetired` 不再打开菜单。
5. E2E 的 `menuBuild`、`menuClick`、`menuClose` 用例分别验证归属线程、点击取消和关闭回调。

常见错误：未安装 `BukkitUI` 导致找不到 `ChestImpl`；直接使用新版本 `Material` 造成旧服链接错误；只取消左键而遗漏拖拽/数字键；在异步构建回调中操作 Bukkit 对象；把 `virtualize` 当成可存储背包。