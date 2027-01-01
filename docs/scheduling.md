# 调度、生命周期与 Folia 归属

这篇说明 Greeting 工程中如何安排启动、异步工作、延迟任务和退出清理。生命周期顺序为 `NONE → CONST → INIT → LOAD → ENABLE → ACTIVE → DISABLE`；配置扫描在 `INIT`，平台命令和事件通常在 `ENABLE` 注册。

## 依赖与选择
基础调度 API 在 `common-platform-api` 中，常规业务工程安装 `Basic` 与目标平台即可：

```kotlin
import io.izzel.taboolib.gradle.*
taboolib {
    frameworkVersion = "6.5.1"
    coroutinesVersion = "1.8.1"
    install(Basic, Bukkit)
}
```

- `submit(async = false)`：Bukkit 主线程；Folia 全局区域线程，只适合全局状态或纯内存逻辑。
- `submitAsync`：异步线程，适合文件、数据库、HTTP 和计算；禁止直接写 Bukkit 实体、方块、区块。
- `submitEntityOwned`：跟随实体归属；普通 Bukkit 回到主线程，Folia 回到拥有该实体的区域线程。
- `submitLocationOwned`：跟随位置归属；适合方块、区块和世界位置状态。
- `supplyEntityOwned` / `supplyLocationOwned`：归属执行后返回 `CompletableFuture`，不要在归属线程调用 `join` 等待自己。

## 按生命周期启动和停止

`@Awake(LifeCycle.ENABLE)` 对象会在启用阶段被唤醒。可取消任务要保存 `PlatformTask`，并在 `DISABLE` 注册清理；不要把任务句柄丢掉，也不要把退出清理交给下一次启动。

文件：`src/main/kotlin/dev/example/greeting/GreetingTasks.kt`
```kotlin
package dev.example.greeting
import taboolib.common.Inject
import taboolib.common.LifeCycle
import taboolib.common.platform.Awake
import taboolib.common.platform.function.registerLifeCycleTask
import taboolib.common.platform.function.submit
@Inject
@Awake(LifeCycle.ENABLE)
object GreetingTasks {
    private val task = submit(delay = 20, period = 20) {
        // 这里只做不访问实体、方块和世界的轻量工作。
    }
    init {
        registerLifeCycleTask(LifeCycle.DISABLE) {
            task.cancel()
        }
    }
}
```

`delay` 和 `period` 的单位是 tick；`period = 0` 表示只执行一次。`submit` 返回的句柄只有 `cancel()`，周期任务取消后不会再次执行。需要一次性异步任务时使用 `submitAsync { ... }`；不要把同步 API 包在 `submit(async = false)` 中就认为它拥有某个实体。

## 异步工作再回到平台线程

命令和事件入口应快速结束。下面的模式把阻塞工作放到异步线程，再回到全局线程发送结果；如果结果要操作玩家或实体，最后一步仍应改用 `submitEntityOwned`。

文件：`src/main/kotlin/dev/example/greeting/GreetingService.kt`

```kotlin
package dev.example.greeting
import taboolib.common.platform.ProxyCommandSender
import taboolib.common.platform.function.submitAsync
import taboolib.common.platform.function.submitEntityOwned
fun reloadGreeting(sender: ProxyCommandSender) {
    submitAsync {
        val result = readGreetingFromDisk()
        submitEntityOwned(sender) {
            sender.sendMessage("配置已加载：$result")
        }
    }
}
private fun readGreetingFromDisk(): String {
    // 示例中的阻塞读取应替换为实际 service 或 repository 调用。
    return "欢迎"
}
```

异步任务只能携带线程安全的数据；不要在异步闭包中读取 `Player` 的位置、背包、世界或实体属性。业务层可以返回不可变 DTO，再由平台线程处理展示。

## Folia 归属执行

Folia 没有唯一主线程。`runSync`、`sync` 或普通 `submit(async = false)` 都不能证明当前线程拥有目标实体或区块。实体操作使用 `submitEntityOwned`，位置操作使用 `submitLocationOwned`。

文件：`src/main/kotlin/dev/example/greeting/GreetingListener.kt`

```kotlin
package dev.example.greeting

import org.bukkit.event.player.PlayerJoinEvent
import taboolib.common.Inject
import taboolib.common.platform.event.SubscribeEvent
import taboolib.common.platform.function.submitEntityOwned
@Inject
object GreetingListener {
    @SubscribeEvent
    fun onPlayerJoin(event: PlayerJoinEvent) {
        val player = event.player
        val playerId = player.uniqueId
        submitEntityOwned(player, delay = 1, onRetired = {
            // 退役回调可能在任意线程，只做轻量清理，不访问 player 或世界。
            PendingGreetings.remove(playerId)
        }) {
            if (player.isOnline) {
                player.sendMessage("欢迎！")
            }
        }
    }
}
private object PendingGreetings {
    fun remove(id: java.util.UUID) {
        // 示例占位：实际项目可清理并发集合中的任务状态。
    }
}
```

无延迟、无周期且当前线程已经拥有目标时，归属 API 允许内联执行；否则会投递到目标线程。普通 Bukkit 的非 Folia 语义保持为主线程。位置示例：

```kotlin
import taboolib.common.util.Location
import taboolib.common.platform.function.submitLocationOwned
val location = Location("world", 0.0, 64.0, 0.0)
submitLocationOwned(location) {
    // 在该位置的归属线程访问方块或区块。
}
```

## onRetired 与结果型 API

实体可能在任务执行前死亡、移除或卸载。提交型 API 通过 `onRetired` 通知；该回调可能在任意线程，不能阻塞、不能访问实体或世界，只应清理并发集合、标记状态或完成轻量日志。`supplyEntityOwned` 会让 `CompletableFuture` 以 `IllegalStateException` 完成，调用方必须覆盖异常路径：

```kotlin
import org.bukkit.entity.Player
import taboolib.common.platform.function.supplyEntityOwned
fun readPlayerName(player: Player) {
    supplyEntityOwned(player) { player.name }
        .thenAccept { name -> /* 只处理已复制的纯数据 */ }
        .exceptionally { error ->
            // 处理玩家退役或归属任务失败。
            null
        }
}
```

不要在 `thenAccept` 中假设仍拥有玩家；若需要再次操作玩家，重新调用 `submitEntityOwned`，并再次处理退役。

## 退出清理与验证

1. 启动服务器后确认周期任务开始；停服或重载时确认句柄已取消，不留下线程或 watcher。
2. 普通 Bukkit 与 Folia 各验证一次实体加入、离线、移除路径；`onRetired` 必须能收尾，不应出现永久等待。
3. 搜索 `Bukkit.isPrimaryThread()`、`runSync` 和实体操作，逐处改为归属 API；测试调度结果时断言内存状态或 `CompletableFuture`。
4. 命令、监听器和配置重载都遵循“阻塞工作异步、平台状态归属执行”的边界。
