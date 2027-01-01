# 关系库与持久化

TabooLib 6.5.1 的关系库 API 分成三层：`database` 提供 `Host`、`Table`、连接池和参数化 CRUD；`database-ptc` 提供手工定义字段的持久化容器；`database-ptc-object` 提供数据类映射、事务、集合字段和迁移。三者都执行同步 JDBC 操作，入口应按[调度和线程归属](scheduling.md)放到异步线程，只有结果回到 Bukkit/Folia 实体线程时才切回平台线程。

模块选型和安装入口见[模块选型与安装](modules.md)。本页示例均以 6.5.1 的源码签名为准。

## 先选一套持久化模型

| 需求 | 模块组合 | 入口 | 适合场景 |
| --- | --- | --- | --- |
| 自己写表结构和 SQL 风格 CRUD | `Database` | `Table` + `DataSource` | 少量表、需要精确控制 SQL |
| 键值或固定字段容器 | `Ptc` | `persistentContainer { container(...) }` | 不想手写 `Table`，字段数量稳定 |
| Kotlin 数据类映射 | `PtcObject` | `mapper<T>()` / `DataMapper<T>` | 玩家资料、复杂对象、事务、关联和集合 |
| 玩家简单键值 | `DatabasePlayer` | `PlayerDatabase` / `DataContainer` | 任务进度、偏好等字符串键值 |
| 玩家作用域对象 | `IOC` | `PlayerData`、`PlayerOperator` | 需要依赖注入和自动保存，详见 [database-ioc README](../module/database/database-ioc/README.md) |

`Ptc` 和 `PtcObject` 是**两套互斥的容器实现**：不要为同一张表同时加载、同时初始化或混用两套 `PersistentContainer`。前者的字段和读写结果是 `Map<String, Any?>`，后者从数据类生成表和 `DataMapper<T>`；如果选择后者，直接使用 `database-ptc-object`，不要再用 `database-ptc` 的 `container` DSL。

## 安装与驱动

以下预设来自[构建插件 3.2.0 的模块定义](https://github.com/wcpe/taboolib-gradle-plugin/blob/v3.2.0/src/main/kotlin/io/izzel/taboolib/gradle/ModuleName.kt)，写在业务工程的 `taboolib` 块中。

- `install(Database)`：`database` 与 `basic-configuration`。
- `install(Ptc)`：`database-ptc`、`database` 与 `basic-configuration`。
- `install(PtcObject)`：`database-ptc-object`、`database` 与 `basic-configuration`。
- `install(DatabasePlayer)`：`database-player` 加 `Database`。
- `install(IOC)`：`database-ioc` 加 `basic-configuration`。
- `install(DatabasePlayerRedis)`：`database-player-redis`、`database-player`、`database` 与 `AlkaidRedis`。

`database` 本身运行期声明 HikariCP 4.0.3 和 MySQL Connector/J 8.4.0。SQLite JDBC 只在仓库测试依赖中出现，`HostSQLite` 不会替你声明 `org.xerial:sqlite-jdbc`；部署使用 SQLite 时必须确保该驱动可见。H2 和 PostgreSQL 是单独模块：

- `database-h2` 提供 H2 2.1.214 的驱动和 `HostH2`，连接串使用 `MODE=MySQL`。
- `database-postgresql` 提供 PostgreSQL JDBC 42.7.9 的驱动；核心 `database` 已有 `HostPostgreSQL` 和 PostgreSQL 列构造器。

不要把 H2、PostgreSQL 的驱动版本写成业务插件自己的任意版本；它们由对应 TabooLib 模块的 `RuntimeDependency` 管理。

## 基础 `Table`：SQLite 起步

下面的代码完整展示建表、参数化插入、查询、更新、删除和连接池生命周期。`where` 的值会进入 `PreparedStatement` 参数，不要把玩家输入拼进 SQL 字符串。

```kotlin
package dev.example.storage

import taboolib.module.database.ColumnOptionSQLite
import taboolib.module.database.ColumnTypeSQLite
import taboolib.module.database.HostSQLite
import taboolib.module.database.Table
import java.io.File

object PointsTable {
    private val table = Table("player_points", HostSQLite(File("plugins/Example/data.db"))) {
        add { id() }
        add("uuid") {
            type(ColumnTypeSQLite.TEXT, 36) {
                options(ColumnOptionSQLite.NOTNULL)
            }
        }
        add("points") {
            type(ColumnTypeSQLite.INTEGER)
        }
    }

    private val dataSource = table.host.createDataSource()

    fun create() {
        table.createTable(dataSource)
    }

    fun insert(uuid: String, points: Int) {
        table.insert(dataSource, "uuid", "points") {
            value(uuid, points)
        }
    }

    fun find(uuid: String): Int? {
        return table.select(dataSource) {
            rows("points")
            where("uuid" eq uuid)
            limit(1)
        }.firstOrNull { getInt("points") }
    }

    fun update(uuid: String, points: Int) {
        table.update(dataSource) {
            set("points", points)
            where("uuid" eq uuid)
        }
    }

    fun delete(uuid: String) {
        table.delete(dataSource) {
            where("uuid" eq uuid)
        }
    }
}
```

`Table.createTable` 使用 `IF NOT EXISTS`，`insert`、`select`、`update`、`delete` 都通过 `Action` 收集参数，最终交给 `PreparedStatement`。查询结果的 `ResultProcessor` 只能消费一次：选择 `firstOrNull`、`map` 或 `forEach` 之一，不要先 `find()` 再重复读取同一个处理器。

### MySQL、H2、PostgreSQL 的 Host

MySQL 使用 `HostSQL`。它默认附带 UTF-8、禁用 SSL、`allowPublicKeyRetrieval=true` 等连接参数；要改变参数可修改 `flags`，或使用配置构造器：

```kotlin
import taboolib.library.configuration.ConfigurationSection
import taboolib.module.database.HostSQL

fun mysqlHost(section: ConfigurationSection): HostSQL {
    return HostSQL(section).apply {
        flags += "serverTimezone=UTC"
    }
}
```

`HostH2(File("plugins/Example/data"))` 适合本地测试或单实例小数据，API 与 `Table` 相同。PostgreSQL 使用 `HostPostgreSQL(host, port, user, password, database, schema)`；需要 PostgreSQL 特有列类型时使用 `PostgreSQL()` 构造器，而不是把 MySQL 的 `ColumnTypeSQL` 强行复用到 PostgreSQL 表。

关系库配置可以从配置节点构造：

```yaml
# src/main/resources/config.yml
database:
  enable: true
  type: mysql
  host: localhost
  port: 3306
  user: plugin_user
  password: ""
  database: minecraft
  table-prefix: "example_"
```

上面的 `type` 会被 `database-ptc-object` 的 `db()` 读取；基础 `HostSQL(ConfigurationSection)` 只读取 `host`、`port`、`user`、`password` 和 `database`，不会自动读取 `database.type` 来切换 Host。

### 工作空间、事务和关闭

多个操作共用一条连接时使用 `workspace`；它仍需显式调用 `run()`、`find()` 或其他结果执行函数。需要原子提交时使用 `transaction`，它会自动执行处理器、提交或回滚并关闭事务连接：

```kotlin
import taboolib.module.database.Table
import javax.sql.DataSource

fun transfer(table: Table<*, *>, dataSource: DataSource, from: String, to: String): Boolean {
    return table.transaction(dataSource) {
        update {
            set("points", 0)
            where("uuid" eq from)
        }
        update {
            set("points", 100)
            where("uuid" eq to)
        }
    }.isSuccess
}
```

`Host.createDataSource()` 默认把 Hikari 数据源登记到 TabooLib，并在 `LifeCycle.DISABLE` 统一关闭。若自行用 `Database.createDataSourceWithoutConfig` 创建数据源，应自行保存并关闭；也可以用 `Database.prepareClose { ... }` 注册停服回调。不要在每次查询时新建连接池。

SQLite 在核心连接初始化中打开 WAL、`busy_timeout=5000` 和 `synchronous=NORMAL`，但它仍是文件级写锁。高频写入请在业务层串行化，不能把 WAL 当成无限并发写入方案。

## PTC：手工容器方案

`Ptc` 的 `persistentContainer` 用文件名或 `File` 创建 SQLite，也可以用 MySQL 参数创建 SQL 容器。标准容器默认带玩家 `username` 列；`server = true` 时不创建玩家列，适合服务器级数据。

```kotlin
package dev.example.storage

import taboolib.expansion.persistentContainer
import java.util.UUID

object LegacyPlayerStore {
    private val store = persistentContainer("data.db") {
        container("player_stats") {
            data("coins", int = true)
            data("nickname", length = 32)
        }
    }

    fun save(uuid: UUID, coins: Int, nickname: String) {
        store["player_stats"].set(
            uuid,
            mapOf("coins" to coins, "nickname" to nickname)
        )
    }

    fun load(uuid: UUID): Map<String, Any?> {
        return store["player_stats"].get(uuid)
    }

    fun findRichPlayers(): List<Map<String, Any?>> {
        return store["player_stats"].selectAll { "coins" gt 100 }
    }

    fun close() {
        store.close()
    }
}
```

`container` 的 `get(UUID)`、`set(UUID, Map)` 面向玩家行；`select`、`selectAll` 接受 `Filter.() -> Unit`。`flatContainer` 是固定的键值表，默认列为 `key` 和 `value`，支持 `keys`、`get`、`set`，但它的 `update` 和 `insert` 明确不支持，不要按标准容器调用这两个方法。

## PTC-Object：数据类映射方案

`PtcObject` 通过 `@Id` 选择逻辑主键，并按类名生成表名。没有 `@Id` 时会自动添加自增 `id` 列；`@Key` 参与 `updateByKey` 和 upsert 的复合定位，`@UniqueKey` 只创建唯一约束，不参与框架定位。

```kotlin
package dev.example.storage

import taboolib.expansion.Id
import taboolib.expansion.dbFile
import taboolib.expansion.mapper
import java.util.UUID

data class PlayerStats(
    @Id val uuid: UUID,
    var coins: Int = 0,
    var nickname: String = ""
)

object PlayerStatsStore {
    private val table by mapper<PlayerStats>(dbFile("data.db"))

    fun save(uuid: UUID, coins: Int, nickname: String) {
        table.insertOrUpdate(PlayerStats(uuid, coins, nickname))
    }

    fun load(uuid: UUID): PlayerStats? {
        return table.findById(uuid)
    }

    fun remove(uuid: UUID) {
        table.deleteById(uuid)
    }

    fun close() {
        table.close()
    }
}
```

`DataMapper<T>` 还提供 `insert`、`insertBatch`、`findAll`、`findPage`、`sort`、`update`、`deleteWhere`、`count`、`join` 和 `transaction`。大量结果使用 `selectCursor`、`sortCursor` 或 `sortDescendingCursor`，但游标必须在 `mapper.transaction { ... }` 中消费。

需要自定义表名、手工建表或迁移时，可在委托 DSL 中使用 `manualTable("...")` 和 `migration {}`；需要缓存时显式调用 `cache {}`。缓存默认关闭，写操作会让相关实体缓存失效并清空查询缓存，不能把它当成跨服务器缓存。

### 配置切换 SQLite、MySQL、PostgreSQL

`database-ptc-object` 的 `db()` 读取已加载的 `config.yml` 的 `database` 节点：`enable: false` 使用插件数据目录下的 SQLite 文件，`enable: true` 按 `type` 选择 MySQL 或 PostgreSQL；PostgreSQL 可写 `postgresql`、`pgsql` 或 `pg`。需要在 `INIT` 阶段先用配置模块加载配置，或者显式传入 `dbFile(...)`、`ConfigurationSection`：

```yaml
database:
  enable: true
  type: postgresql
  host: localhost
  port: 5432
  user: plugin_user
  password: ""
  database: minecraft
  schema: public
  table-prefix: "example_"
```

`PersistentContainer` 构造完成时会创建表并初始化连接池。插件停用前调用 `close()`；不要把关闭动作放在仍可能执行查询的异步任务之前。

## 玩家数据与 database-ioc

只需要字符串键值时，使用 `database-player` 已有的 [玩家键值数据库 README](../module/database/database-player/README.md)。它的 `PlayerDatabase.init` 根据 `database.enable` 在 SQLite 和 MySQL 之间选择，`setupDataContainer` 会在调用线程读取该玩家所有键值，因此登录加载应放异步线程；`DataContainer[key] = value` 先改内存，再异步写库，空字符串表示删除。`releaseDataContainer` 只移除内存引用，不会取消已经提交的异步写入。

需要玩家对象、依赖注入、定期保存和退出清理时，使用 [database-ioc README](../module/database/database-ioc/README.md)。它基于 `database-ptc-object`，玩家对象由 `PlayerScope` 管理；不要再为同一份数据手写 `PlayerDatabase` 加一套 IoC 缓存。数据库查询和主动 `update()` 仍是同步 JDBC，回调里的 Bukkit 实体操作也要遵守[调度和线程归属](scheduling.md)。

## 验证与排错

1. **建表验证**：首次调用 `createTable`、`persistentContainer` 或 `mapper` 后，检查插件数据目录是否出现 SQLite 文件，并用一条 `find`/`get` 读回刚写入的值。
2. **参数验证**：打开 TabooLib SQL 异常前后的 `Query` 和 `Parameters` 日志，确认占位符数量与参数数量一致；不要把参数直接拼接到 `query`。
3. **线程验证**：在命令或事件入口只做参数校验，使用 `submitAsync` 执行 JDBC；需要向玩家发送消息时，再提交回平台线程。调度细则见[调度和线程归属](scheduling.md)。
4. **驱动错误**：`NoClassDefFoundError: org.sqlite.JDBC` 表示运行时没有 SQLite JDBC；H2 或 PostgreSQL 则检查是否安装对应模块。不要只安装 `database` 就假设所有驱动都存在。
5. **缓存状态错误**：`getDataContainer` 报 `unavailable` 表示尚未 `setupDataContainer` 或已经释放；`mapper`/PTC 关闭后继续查询会导致连接错误，应先停止业务任务再关闭容器。
6. **SQLite 写冲突**：WAL 只能降低读写冲突，仍应合并或串行写入；高频保存优先用 `setDelayed`、批量操作或异步队列。
7. **重复消费结果**：`ResultProcessor` 报 `processor is already executed` 时，检查是否对同一个 `select(...)` 结果调用了两个终结方法。
