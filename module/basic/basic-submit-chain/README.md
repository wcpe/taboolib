# 协程任务链

`basic-submit-chain` 把平台调度器封装成 Kotlin 协程。用 `chain` 或 `submitChain` 可以按顺序等待、切换执行线程、取得计算结果和执行重复任务。两个入口默认从 `DispatcherType.ASYNC` 启动，也可以传入 `DispatcherType.SYNC`。

## 业务工程安装

任务链属于 `Basic` 预设，也可以按原始模块名单独安装：

```kotlin
install(Basic, Bukkit)
// 或：install(arrayOf("basic-configuration", "basic-submit-chain"), Bukkit)
```

需要 Bukkit/Paper/Folia 入口时保留 `Bukkit`；只使用跨平台调度抽象时选择对应宿主平台。业务工程不应复制仓库内部的 `compileOnly(project(...))`，请先看[模块选型与安装](../../../docs/modules.md)和[调度指南](../../../docs/scheduling.md)。

## 等待、求值和重复执行

下面的任务先等待 10 个 tick 对应的时间，再异步计算总分，最后每隔 20 个 tick 报告一次进度。第 10 次执行时调用 `cancel()`，后续步骤会收到这一轮返回的字符串。

```kotlin
import taboolib.common.platform.function.info
import taboolib.expansion.DurationType
import taboolib.expansion.chain
import java.util.concurrent.CompletableFuture

fun reportProgress(scores: List<Int>): CompletableFuture<String> {
    val snapshot = scores.toList()
    return chain {
        wait(10L, DurationType.MINECRAFT_TICK)
        sync { info("开始统计") }

        wait(1_000L, DurationType.MILLIS)
        val total = async { snapshot.sum() }
        sync { info("总分为 $total") }

        var index = 0
        val result = sync(period = 20L, delay = 0L) {
            index += 1
            info("第 $index 次报告")
            if (index == 10) {
                cancel()
                "已完成 10 次报告"
            } else {
                "仍在执行"
            }
        }
        sync { info(result) }
        result
    }
}
```

## 调度规则

- `wait(value, type)` 挂起当前协程。`MINECRAFT_TICK` 按每 tick 50 毫秒换算，服务端降速时与实际经过的 tick 数可能有差异。`MILLIS` 直接使用毫秒。
- 单次 `sync { ... }` 和 `async { ... }` 都会等待代码块返回，再继续执行下一步。示例中 `total` 是求和结果。
- 周期形式的 `sync` 和 `async` 将 `period`、`delay` 交给平台调度器。只有调用 `cancel()` 的那轮返回值才会传给后续步骤。若一直没有取消，任务链会一直等待。
- 正常完成时，最后一个表达式的值会写入返回的 `CompletableFuture`。不要在服务端调度线程上调用 `get()` 或 `join()` 阻塞等待依赖该线程的任务。

在 Folia 上，`sync` 使用全局区域线程。要操作实体或方块，请通过 `submitEntityOwned` 或 `submitLocationOwned` 将操作交给对应的归属线程。

可对照[任务链实现](https://github.com/wcpe/taboolib/blob/main/module/basic/basic-submit-chain/src/main/kotlin/taboolib/expansion/Chain.kt)与[平台执行器](https://github.com/wcpe/taboolib/blob/main/common-platform-api/src/main/kotlin/taboolib/common/platform/function/Executor.kt)查看调度细节。
