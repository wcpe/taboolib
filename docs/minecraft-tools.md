# 粒子、统计与跨服工具

本页以 6.5.1 为安装基线，统计章节另列尚未发布的主线行为。本文介绍 `MinecraftEffect`、`Metrics` 和 `Porticus`。模块入口和依赖组合见 [模块索引](modules.md)；粒子循环涉及调度时请同时阅读 [调度](scheduling.md)，跨服请求若由命令触发则参阅 [命令与事件](commands-events.md)。

## 前提与安装

使用构建插件 **3.2.0**、框架 **6.5.1**。三者按需安装，不要把平台专属模块当成跨平台 API：

```kotlin
import io.izzel.taboolib.gradle.*

taboolib {
    frameworkVersion = "6.5.1"
    coroutinesVersion = "1.8.1"
    install(Bukkit, MinecraftEffect, Metrics, Porticus)
}
```

- `MinecraftEffect` 只依赖公共平台、公共工具和旧 API；真正显示粒子需要目标平台实现 `ProxyPlayer.sendParticle`，本页示例以 Bukkit 为目标。
- `Metrics` 是可选的 bStats 模块，支持 Bukkit、BungeeCord、Velocity；构造器收到的 `Platform` 必须与当前平台一致，否则实例直接不启用。
- `Porticus` 通过插件消息连接 Bukkit 与 BungeeCord，源码用 `@PlatformSide(Platform.BUKKIT, Platform.BUNGEE)` 限定，**不支持 Velocity 作为 Porticus 端点**。

## MinecraftEffect：几何粒子

特效对象由几何形状计算 `Location`，再通过 `ParticleSpawner` 把每个点变成实际粒子。常用工厂包括 `createCircle`、`createSphere`、`createLine`、`createStar`、`createHeart`、`createRay` 和方程渲染器。`step`/`sample` 越小或越大分别会影响点数和开销，先在小半径、低频率下验证。

```kotlin
import taboolib.common.platform.ProxyPlayer
import taboolib.common.platform.function.submitEntityOwned
import taboolib.common.util.Vector
import taboolib.module.effect.createCircle

fun showCircle(player: ProxyPlayer) {
    val effect = createCircle(
        origin = player.location,
        radius = 1.5,
        step = 0.25,
        period = 5
    ) { point ->
        // Folia 下玩家相关操作回到玩家实体归属线程。
        submitEntityOwned(player) {
            player.sendParticle("FLAME", point, Vector(0.0, 0.0, 0.0), 1, 0.0, null)
        }
    }
    effect.show() // 计算并显示一次
}
```

`show()` 是一次性显示；`alwaysShow()` 按 `period` 周期重复；`alwaysShowAsync()` 在异步任务中调用 `show`，只适合线程安全的发射器，不能直接在其中调用 Bukkit 实体 API。需要停止循环时保存对象并调用 `turnOffTask()`。

```kotlin
import taboolib.common.util.Location
import taboolib.module.effect.createLine

fun previewLine(from: Location, to: Location) {
    createLine(from, to, step = 0.2, period = 10) { point ->
        // 这里替换为已验证的发射器；不要在异步回调中直接写 Bukkit 世界状态。
        println("粒子点：${point.x}, ${point.y}, ${point.z}")
    }.alwaysShow()
}
```

`EffectGroup` 可以把多个 `ParticleObj` 组合后统一 `show`、`alwaysShow`、`play` 或 `setPeriod`，也可以用 `scale`、`rotateAroundXAxis`、`rotateAroundYAxis`、`rotateAroundZAxis` 添加矩阵变换。矩阵操作前先保证 2D/3D 特效的坐标约定一致。

Bukkit 的 `sendParticle` 接受 XSeries 粒子名称；`FLAME`、`SMOKE` 等常见名称可以直接使用，未知名称会被平台适配器忽略。需要颜色或 Dust 数据时，`data` 必须传目标 Bukkit 版本要求的对象，不要把任意字符串当作数据。

## Metrics：bStats 自定义图表

### 已发布版本和主线变化

| 运行环境 | 默认统计与迁移方式 |
|---|---|
| 6.4.7、6.5.0、6.5.1 正式版 | 已核对这三份发布构件。Bukkit、Paper、Folia 的框架入口仍会创建 `BukkitMetrics`。是否发送还取决于配置和运行条件 |
| 已包含 [#67](https://github.com/wcpe/taboolib/pull/67) 的主线构建 | 框架不再自动注册 bStats。只有业务插件显式接入可选 `Metrics` 模块时，才会启动该插件的统计。此变化尚未正式发布 |
| 共享瘦包 | 待相应正式版发布后，升级 Provider 并完整重启。旧共享包首次切换到固定包名时仍需[成套迁移](provider.md#迁移到固定包名) |
| 独立内嵌、按需加载和自带引导的回退包 | 单独替换 Provider 不能更新自带的引导。更新框架、重新构建业务插件并替换实际部署的 JAR |

若业务代码直接调用了已从主线移除的 `taboolib.platform.BukkitMetrics`，需移除调用或迁移到下面的可选模块并重编译。Paper 等服务端和其他插件可能自行接入 bStats，仅凭配置文件存在无法判断 TabooLib 是否发送统计。

### 业务插件主动接入

`Metrics` 的构造函数是 `Metrics(int serviceId, String pluginVersion, Platform runningPlatform)`。`serviceId` 使用 bStats 为你的插件分配的 ID，`pluginVersion` 使用业务插件版本，Bukkit 插件传 `Platform.BUKKIT`。建议在 `ENABLE` 阶段创建一次，不要在每次命令或玩家事件中创建。

```kotlin
import taboolib.common.LifeCycle
import taboolib.common.platform.Awake
import taboolib.common.platform.Platform
import taboolib.module.metrics.Metrics
import taboolib.module.metrics.charts.SimplePie

@Awake(LifeCycle.ENABLE)
fun enableMetrics() {
    val metrics = Metrics(12345, "1.0.0", Platform.BUKKIT) // 替换为真实 bStats ID/版本
    metrics.addCustomChart(SimplePie("feature_mode") { "default" })
}
```

可用图表包括 `SimplePie`、`SingleLineChart`、`SimpleBarChart`、`AdvancedPie`、`DrilldownPie`、`MultiLineChart` 和 `AdvancedBarChart`。图表回调返回 `null`、空字符串、空集合或（对单值图）零时，该次图表不发送。回调可能在统计任务线程执行，不能在里面访问未同步的 Bukkit 世界状态或执行阻塞数据库查询；先维护原子快照，再在回调中读取。

### 服主设置

**以下开关保护和键名兼容说明适用于主线。** 6.5.1 的框架默认统计读取 `serverUuid`，可选模块检查 `serverUUID`。旧模块在缺少后一个键时会写入默认启用值。使用旧包时请先备份配置，启动后复查 `enabled`，不要把主线修复当作已发布行为。

业务插件首次接入且没有现成配置时，模块会在插件数据目录的上级创建 `bStats/config.yml`，默认开启统计。服主可在 `plugins/bStats/config.yml` 中设置 `enabled: false`，然后完整重启。关闭时本模块不生成标识、不改写文件，也不安排上报任务。

启用时优先使用 `serverUuid`。如果只有旧键 `serverUUID`，模块会复用原标识并补齐标准键，保留旧键和日志设置。两个键都有值时以 `serverUuid` 为准。配置读写失败时本次不启用统计。

请在插件文档中说明统计会向 bStats 发送随机生成的服务器标识、平台、JVM、操作系统、处理器数量、在线人数和插件版本等信息。不要把玩家名称、UUID、聊天内容或业务明细放进自定义图表。

## Porticus：Bukkit 与 BungeeCord

Porticus 的 `Porticus.API` 在 `ENABLE` 阶段才初始化。Bukkit 端的 API 类型是 `CLIENT`，任务目标必须是在线 `org.bukkit.entity.Player`；Bungee 端类型是 `SERVER`，目标可为 `Server`、`ServerInfo` 或 `ProxiedPlayer`。默认超时为 10 秒，`command` 的第一个协议字段由任务 UUID 自动加入。

```kotlin
import org.bukkit.entity.Player
import taboolib.module.porticus.Porticus
import java.util.concurrent.TimeUnit

fun askProxy(player: Player) {
    Porticus.API.createMission()
        .command("whois")
        .timeout(3, TimeUnit.SECONDS)
        .onResponse { args ->
            val serverName = args.firstOrNull() ?: "unknown"
            player.sendMessage("当前服务器：$serverName")
        }
        .onTimeout {
            player.sendMessage("代理没有及时回应")
        }
        .run(player)
}
```

两端安装使用同一插件 ID 的 Porticus 消费者，并让玩家先连接到 Bukkit 服务器；频道名由插件 ID 生成：`t_<插件 id 前十位小写>:main`。Bukkit 使用玩家的 Plugin Message 通道把消息交给 Bungee，Bungee 再把消息发到目标服务器或玩家。只在代理端安装模块、没有 Bukkit 消费者，或玩家不在线时，消息都不会按本页流程抵达。

接收方监听 `PorticusBukkitEvent` 或 `PorticusBungeeEvent`。事件提供 `get(index)`、`getOrNull(index)`、`getArgs()` 和 `response(String...)`；Bungee 事件还实现可取消接口。业务协议建议固定第一个字段为动作名，并对参数数量、权限和来源做校验。

```kotlin
import taboolib.common.platform.event.SubscribeEvent
import taboolib.module.porticus.bukkitside.PorticusBukkitEvent

@SubscribeEvent
fun receivePorticus(event: PorticusBukkitEvent) {
    if (event.getOrNull(0) == "whois") {
        event.response("survival-1")
    }
}
```

不要把 Porticus 当作可靠消息队列：它依赖在线连接、插件消息大小限制和双方版本一致，任务有超时但没有持久化重试。回调里如果要操作玩家实体，按平台线程规则重新提交；收到未知动作时直接忽略或返回明确错误，不要执行参数中的任意命令。

## 验证与排错

1. 构建后先核对 `META-INF/taboolib/version.properties` 为 `6.5.1`，再在目标服务器确认对应模块已加载。
2. 粒子：让玩家执行一次圆形示例，先用 `FLAME` 和 `show()` 验证；没有粒子时检查玩家在线、世界名和粒子名称，再检查 `sendParticle` 的数据类型。
3. Folia：不要从 `alwaysShowAsync()` 直接调用 Bukkit 实体/世界 API；把玩家操作放入 `submitEntityOwned`，位置操作放入 `submitLocationOwned`。
4. Metrics：检查 `plugins/bStats/config.yml` 的 `enabled` 和日志配置，确认构造器传入的平台与当前平台一致；服务 ID 错误不会靠重复创建修复。
5. Porticus：两端确认插件 ID、频道名、玩家在线状态和接收事件；用 `onTimeout` 区分未连接、目标不在线和协议处理异常。
6. 代理重启或玩家换服期间不要假设请求仍有效；需要可靠业务时在应用层增加幂等键、重试和版本字段。

相关页面： [模块索引](modules.md) · [调度](scheduling.md) · [命令与事件](commands-events.md) · [脚本](scripts.md)。
