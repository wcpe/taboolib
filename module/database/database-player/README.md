# 玩家键值数据库

`database-player` 提供 [PlayerDatabase](https://github.com/wcpe/taboolib/blob/main/module/database/database-player/src/main/kotlin/taboolib/expansion/PlayerDatabase.kt) 抽象类。每个实例有自己的数据库连接配置和玩家容器缓存。适合按玩家 UUID 存取任务进度、偏好等简单键值。需要将多个字段映射到玩家数据类时，可以参考[玩家作用域与依赖注入](../database-ioc/README.md)。

## 业务工程安装与前提

玩家键值数据库需要 `database-player`、基础 `database` 和配置模块；推荐直接使用 DSL 预设：

```kotlin
install(DatabasePlayer, Bukkit)
```

也可以按原始模块名组合：

```kotlin
install(arrayOf("database-player", "database", "basic-configuration"), Bukkit)
```

Bukkit/Paper/Folia 业务还需要对应平台 API；`database.enable = true` 时要准备可访问的 MySQL 连接，关闭时使用插件数据目录中的 SQLite 文件。不要把仓库内部的 `compileOnly(project(...))` 当成业务安装方式。详见[模块选型与安装](../../../docs/modules.md)、[数据库指南](../../../docs/database.md)和[配置指南](../../../docs/configuration.md)。

## 配置存储方式

将以下配置放入插件的 `src/main/resources/config.yml`。示例默认使用 SQLite，切换到 MySQL 时再填写本地连接参数并启用 `database.enable`。请勿把真实密码提交到仓库。

```yaml
database:
  enable: false
  host: localhost
  port: 3306
  user: plugin_user
  password: ""
  database: minecraft
```

`PlayerDatabase.init(config, table, sqlitePath)` 默认读取 `database` 节点。第四个参数 `configDatabase` 可以指定其他节点名。

| 设置 | 存储位置 | 表名来源 |
| --- | --- | --- |
| `enable: false` | 插件数据目录下的 `sqlitePath` | 默认使用插件 ID |
| `enable: true` | MySQL 的 `database` 指定的库 | 使用传给 `init` 的 `table` 参数 |

若希望自行选择连接方式，也可以直接调用 `setupSQLDatabase(section, table)` 或 `setupSQLiteDatabase(file)`。

## 初始化与管理玩家容器

下面用同一个 `QuestDatabase` 实例完成初始化、加载和释放。将示例放在插件能够扫描到的包中。`@Config` 在 `INIT` 阶段加载配置，随后在 `ENABLE` 阶段初始化数据库。

```kotlin
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerQuitEvent
import taboolib.common.LifeCycle
import taboolib.common.platform.Awake
import taboolib.common.platform.event.SubscribeEvent
import taboolib.common.platform.function.submitAsync
import taboolib.expansion.PlayerDatabase
import taboolib.module.configuration.Config
import taboolib.module.configuration.Configuration

object QuestDatabase : PlayerDatabase() {

    @Config("config.yml")
    lateinit var config: Configuration

    @Awake(LifeCycle.ENABLE)
    fun enable() {
        init(config, table = "quest_data", sqlitePath = "data/quests.db")
    }

    @SubscribeEvent
    fun onJoin(event: PlayerJoinEvent) {
        val uuid = event.player.uniqueId
        submitAsync {
            setupDataContainer(uuid)
            // 容器加载完成后，才可以读取该玩家的数据
            val progress = getDataContainer(uuid)["progress"]?.toIntOrNull() ?: 0
            // 在此处理进度，避免在异步线程操作玩家实体
        }
    }

    @SubscribeEvent
    fun onQuit(event: PlayerQuitEvent) {
        releaseDataContainer(event.player.uniqueId)
    }
}
```

`setupDataContainer` 在调用线程读取该玩家的所有键值，所以示例先取 UUID，再异步加载。其他登录监听器可能比加载更早执行。加载完成前或释放后调用 `getDataContainer` 会抛出 `IllegalStateException("unavailable")`。

实际插件还要处理加载期间退出或快速重连的情况。可按 UUID 串行安排加载与释放，并在加载完成后确认仍是同一次登录，再开放业务操作。释放容器只移除内存中的引用，不能取消正在执行的加载或等待写入完成。

## 查询、修改与删除

下面的函数只在容器就绪之后调用。传入新的进度会保存它，传入 `null` 会删除该键。两种操作都返回修改前的进度。

```kotlin
import java.util.UUID

fun changeProgress(uuid: UUID, next: Int?): Int {
    val container = QuestDatabase.getDataContainer(uuid)
    val previous = container["progress"]?.toIntOrNull() ?: 0
    if (next == null) {
        container["progress"] = ""
    } else {
        container["progress"] = next
    }
    return previous
}
```

[DataContainer](https://github.com/wcpe/taboolib/blob/main/module/database/database-player/src/main/kotlin/taboolib/expansion/DataContainer.kt) 把值转成字符串。读取返回缓存中的 `String?`，缺少键时返回 `null`。赋值先修改内存，再异步写库。空字符串表示删除，不能用来保存一个空值。外部直接修改数据库不会自动更新这个缓存。

如果已有 `ProxyPlayer`，可以将它直接传给 `QuestDatabase.getDataContainer`。Bukkit 的 `Player` 可以先用 `adaptPlayer(player)` 转换，也可以直接传 `player.uniqueId`。注意区分实例方法与顶层扩展函数，`player.getDataContainer()` 访问的是另一份全局缓存。
