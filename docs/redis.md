# Redis

TabooLib 6.5.1 提供两套 Redis 客户端和两类上层工具：`database-alkaid-redis` 封装 Jedis，`database-lettuce-redis` 封装 Lettuce；`database-alkaid-redis-tool` 提供带本地回退和 JSON 对象序列化的 `RedisCache`；`database-player-redis` 在 `database-player` 上增加玩家键值的 Redis 缓存。

Redis 网络操作会阻塞或等待连接池资源。命令、事件和菜单入口不要直接访问 Redis，按[调度和线程归属](scheduling.md)提交异步任务；订阅回调本身由 Alkaid 的后台线程执行，Lettuce 的异步结果也不要直接操作 Bukkit 实体。

## 选型与依赖

| 需求 | 模块 | DSL 组合 | 生命周期 |
| --- | --- | --- | --- |
| Jedis 风格同步命令、发布订阅、分布式锁 | `database-alkaid-redis` | `install(AlkaidRedis)` | 连接对象显式 `close()` |
| Lettuce 同步、异步、响应式、连接池、哨兵和集群 | `database-lettuce-redis` | `install(LettuceRedis)` | `start`/`startSync`，非自动释放时显式 `stop()` |
| 字符串/对象缓存、前缀删除、本地回退 | `database-alkaid-redis-tool` | 以模块 ID 接入；`ModuleName.kt` 没有单独的工具常量 | 工具没有公开 `close()` |
| 玩家键值的 Redis 缓存 | `database-player-redis` | `install(DatabasePlayerRedis)` | `RedisDatabaseHandler.connection` 显式关闭 |

`AlkaidRedis` 运行期使用 Jedis 4.2.3、Commons Pool 2.11.1 和 TabooLib 已重定位的依赖。`LettuceRedis` 使用 Lettuce 7.2.1.RELEASE，并由模块声明 Netty、Reactor、Commons Pool 等配套运行库。`database-alkaid-redis-tool` 另外使用 Jackson 2.17.2（含 Kotlin 模块）做对象 JSON 序列化。不要在业务插件里再手动塞一套未重定位的 Jedis、Lettuce 或 Jackson，避免类冲突。

## Alkaid：最小单机连接

`AlkaidRedis.createDefault` 会创建连接池并返回 `SingleRedisConnection`。`get`、`set`、`delete`、`setEx`、集合、哈希、发布订阅和 Lua `eval` 都在这个连接对象上完成。

```kotlin
package dev.example.cache

import taboolib.expansion.AlkaidRedis
import taboolib.expansion.SingleRedisConnection
import java.util.concurrent.TimeUnit

object AlkaidStore {
    private val redis: SingleRedisConnection = AlkaidRedis.createDefault {
        host("127.0.0.1")
        port(6379)
        pass(System.getenv("REDIS_PASSWORD"))
        connect(8)
        timeout(1000)
    }

    fun writeAndRead(): String? {
        redis["example:message"] = "hello"
        redis.expire("example:message", 30, TimeUnit.SECONDS)
        return redis["example:message"]
    }

    fun close() {
        redis.close()
    }
}
```

`pass(null)` 表示不使用密码；ACL 用户名使用 `auth("user")`，密码使用 `pass("password")`。配置文件方式使用 `fromConfig`，字段是 `host`、`port`、`user`/`auth`、`password`/`pass`、`connect` 和毫秒级 `timeout`：

```kotlin
import taboolib.expansion.AlkaidRedis
import taboolib.expansion.SingleRedisConnection
import taboolib.expansion.fromConfig
import taboolib.library.configuration.ConfigurationSection

fun connectAlkaid(redisSection: ConfigurationSection): SingleRedisConnection {
    return AlkaidRedis.create()
        .fromConfig(redisSection)
        .connect()
        .connection()
}
```

设置值为 `null` 会转为删除；`setNx` 只在键不存在时设置；`setEx` 同时写入值和过期时间。需要锁时使用 `getLock`，成功后必须在 `finally` 中解锁：

```kotlin
import taboolib.expansion.IRedisConnection

fun <T> withRedisLock(redis: IRedisConnection, name: String, work: () -> T): T? {
    val lock = redis.getLock(name)
    if (!lock.tryLock()) return null
    return try {
        work()
    } finally {
        lock.unlock()
    }
}
```

### 发布订阅和集群

`subscribe` 会在 Alkaid 自己的线程池中订阅，不要在回调里直接调用 Bukkit API。消息可通过 `RedisMessage.message` 读取，也可以用 `message.get<T>()` 按 TabooLib JSON 配置反序列化；需要停止当前订阅时调用 `RedisMessage.close()`。

```kotlin
import taboolib.expansion.AlkaidRedis

fun subscribe(redis: taboolib.expansion.SingleRedisConnection) {
    redis.subscribe("example:events") {
        val raw = message
        println("收到 Redis 消息: $channel -> $raw")
        close()
    }
}
```

集群连接器至少要先添加节点再 `build()`；`AlkaidRedis.linkCluster` 会替你构建连接器：

```kotlin
import taboolib.expansion.AlkaidRedis
import taboolib.expansion.ClusterRedisConnection

object ClusterStore {
    private val redis: ClusterRedisConnection = AlkaidRedis.linkCluster {
        addNode("127.0.0.1:6379")
        addNode("127.0.0.1:6380")
        pass(System.getenv("REDIS_PASSWORD"))
    }.connection()

    fun pingValue(): String? = redis["example:cluster"]

    fun close() {
        redis.close()
    }
}
```

集群连接关闭时会关闭 JedisCluster 和订阅线程池；单机连接关闭时会销毁 JedisPool。插件停用前先停止仍会使用该连接的任务，再调用 `close()`。

## Lettuce：同步、异步与配置

Lettuce 通过 `createLettuceRedisConfig` 读取一个 `ConfigurationSection`，再用 `createClient` 或 `createClusterClient` 创建客户端。普通单机配置的最小字段是 `host` 和 ISO-8601 格式的 `timeout`，例如 `PT15S`；完整连接池配置见模块自带的 `example.yml`。

```yaml
# src/main/resources/config.yml
redis:
  host: localhost
  port: 6379
  password: ""
  ssl: false
  timeout: PT15S
  database: 0
  ioThreadPoolSize: 0
  computationThreadPoolSize: 0
  autoReconnect: false
  pingBeforeActivateConnection: true
  pool:
    maxTotal: 8
    maxIdle: 8
    minIdle: 0
  asyncPool:
    maxTotal: 8
    maxIdle: 8
    minIdle: 0
```

下面的同步示例关闭自动释放，因而用 `finally` 显式 `stop()`：

```kotlin
package dev.example.cache

import taboolib.expansion.util.createClient
import taboolib.expansion.util.createLettuceRedisConfig
import taboolib.module.configuration.Configuration

fun readWithLettuce(config: Configuration): String? {
    val section = config.getConfigurationSection("redis")!!
    val client = createLettuceRedisConfig(section).createClient()
    client.startSync(autoRelease = false)
    return try {
        client.useCommands { commands ->
            commands.set("example:message", "hello")
            commands.get("example:message")
        }
    } finally {
        client.stop()
    }
}
```

`useCommands` 从同步连接池借出连接，执行完成后归还；它仍会阻塞当前线程。异步命令返回 `CompletableFuture`，初始化也可以异步完成：

```kotlin
import taboolib.expansion.util.createClient
import taboolib.expansion.util.createLettuceRedisConfig
import taboolib.module.configuration.Configuration

fun writeAsync(config: Configuration) {
    val section = config.getConfigurationSection("redis")!!
    val client = createLettuceRedisConfig(section).createClient()
    client.start(autoRelease = false).thenCompose {
        client.useAsyncCommands { commands ->
            commands.set("example:message", "hello")
        }
    }.whenComplete { _, _ ->
        client.stop()
    }
}
```

`start(autoRelease = true)` 或 `startSync(autoRelease = true)` 会把客户端登记到 `LettuceRedis`，插件停用时由 `LettuceRedis` 统一调用 `stop()`。若传入 `false`，必须保证所有 `useCommands`、`useAsyncCommands`、发布订阅和响应式流完成后再 `stop()`。单机客户端支持 `usePubSubCommands`、`usePubSubAsyncCommands` 和 `usePubSubReactiveCommands`；集群客户端对应 `useClusterPubSub...`。

### Lettuce 集群与哨兵

集群节点配置在 `redis.cluster` 的资源文件中，默认会释放模块自带的 `clusters/cluster0.yml`。集群客户端的工厂方法是 `createClusterClient()`，仍需调用 `start` 或 `startSync`；不要把普通单机的 `RedisCommands` 类型传给集群客户端，集群使用 `RedisClusterCommands`。

单机哨兵和主从也属于 `LettuceRedisConfig`：`sentinel.enable` 需要 `masterId` 和 `host:port` 节点；`slaves.enable` 需要 `readFrom`。这些配置会改变连接池类型和读请求位置，写请求仍应按业务确认主节点语义。

## RedisCache：对象缓存与本地回退

`database-alkaid-redis-tool` 的 `RedisCache` 以 `Configuration` 的 `redis` 节点初始化。`redis.enable` 为 `true` 时使用 Alkaid；为 `false` 时使用进程内 `ConcurrentHashMap`，这不是跨服缓存，也不会把本地内容同步到 Redis。

```kotlin
package dev.example.cache

import taboolib.expansion.tool.RedisCache
import taboolib.module.configuration.Config
import taboolib.module.configuration.Configuration
import java.util.concurrent.TimeUnit

data class Profile(val level: Int, val title: String)

object ProfileCache {
    @Config("config.yml")
    lateinit var config: Configuration

    fun enable() {
        RedisCache.link(config)
    }

    fun save(uuid: String, profile: Profile) {
        RedisCache.setCacheObject("example:profile:$uuid", profile, 30, TimeUnit.MINUTES)
    }

    fun load(uuid: String): Profile? {
        return RedisCache.getObject("example:profile:$uuid")
    }

    fun invalidate(uuid: String) {
        RedisCache.del("example:profile:$uuid")
    }

    fun invalidateAllProfiles() {
        RedisCache.delPrefix("example:profile:")
    }
}
```

工具还提供 `get`、`set`、`setEx`、`setExpire`、`del`、`delPrefix`、`getObject`、`setCacheObject` 和 `jsonMapper()`。本地回退缓存通过 `@Schedule(delay = 1200, period = 1200, async = true)` 定时清理过期项；Redis 端的过期由 `EXPIRE`/`SETEX` 完成。

`RedisCache` 没有公开 `close()` 或 `stop()`。它适合随插件生命周期存在的全局工具；如果业务需要可控释放或多个独立 Redis 连接，直接使用 Alkaid 的 `SingleRedisConnection`/`ClusterRedisConnection`，并在 `DISABLE` 前显式关闭，不要把 `RedisCache.link` 当作可关闭 API。

## 玩家 Redis 缓存

`database-player-redis` 依赖 `DatabasePlayerRedis`、`database-player` 和 `AlkaidRedis`。`RedisDatabaseHandler` 同时创建玩家键值数据库和可选 Redis 连接；源码实际读取路径如下：

```yaml
# RedisDatabaseHandler 的构造参数是整个配置根节点
# enable、host、port、user、password、database 位于根节点
# 表名位于 Database.table，Redis 连接位于 Redis

enable: false
host: localhost
port: 3306
user: root
password: ""
database: minecraft

Database:
  table: player_data

Redis:
  enable: true
  host: localhost
  port: 6379
  user: ""
  password: ""
  connect: 8
  timeout: 1000
```

注意：模块源码的注释把 SQL 字段示例写在 `Database` 下，但实现会把根 `conf` 直接传给 `HostSQL`，因此 SQL 连接字段必须按上面实际读取路径放在根节点；只填写 `Database.host` 不会被 `HostSQL` 读取。

```kotlin
package dev.example.cache

import taboolib.expansion.RedisDatabaseHandler
import taboolib.library.configuration.ConfigurationSection
import java.util.concurrent.TimeUnit

class PlayerCache(config: ConfigurationSection) {
    private val handler = RedisDatabaseHandler(config)

    fun read(uuid: String): String? {
        return handler.setupRedisDataContainer(uuid)["points"]
    }

    fun write(uuid: String, points: Int) {
        handler.setupRedisDataContainer(uuid)["points"] = points
    }

    fun delayedNotice(uuid: String, message: String) {
        handler.setupRedisDataContainer(uuid)
            .setDelayed("notice:$uuid", message, 3, TimeUnit.SECONDS)
    }

    fun release(uuid: String) {
        handler.removeRedisDataContainer(uuid)
    }

    fun close() {
        handler.connection?.close()
    }
}
```

`RedisDataContainer[key]` 的读取顺序是 Redis → 关系库 → Redis `SETEX`，默认缓存 1800 秒；`set` 先删除 Redis 键，再立即写关系库；`setDelayed` 只写 Redis，过期后不会进入关系库。可通过 `RedisDataContainer.REDIS_SECONDS` 和 `REDIS_TIMEOUT` 修改回填 TTL。

有一个必须处理的实现限制：`RedisDataContainer` 直接使用传入的 `key` 访问 Redis，没有自动拼接 `user` 或 UUID。不同玩家如果使用同一个 `points` 键，会共享同一个 Redis 缓存键，关系库数据却仍按用户区分。请在业务层使用全局唯一键（例如 `player:<uuid>:points`），或只把该类用于已经外部命名空间化的键；`removeRedisDataContainer` 只移除内存容器，不会删除 Redis 键。

## 失效、关闭与排错

- **普通 Alkaid**：写入时主动 `delete` 或使用 `setEx`；停服前停止使用者并调用连接对象的 `close()`。
- **Lettuce**：`autoRelease=true` 由 TabooLib 在 `DISABLE` 关闭；`autoRelease=false` 必须在 `finally` 或生命周期回调中调用 `stop()`。不要在异步命令尚未完成时停客户端。
- **RedisCache**：`del`、`delPrefix`、`setExpire` 是唯一的公开失效入口；工具没有公开关闭方法，本地回退只在当前 JVM 有效。
- **玩家 Redis**：`set` 会删除同名 Redis 键，`setDelayed` 只缓存不落库，删除玩家容器不会清理键；需要主动清理时用 `handler.connection?.delete(业务键)`。
- **连接失败**：Alkaid 的单机连接会在 `JedisConnectionException` 后重建连接池；Lettuce 是否自动重连由 `autoReconnect` 控制。先核对 host、端口、密码、SSL 和超时格式，再确认连接池没有被提前关闭。
- **主线程卡顿**：检查调用栈是否在命令、事件或菜单回调直接调用 `useCommands`、`redis[key]` 或 `RedisCache.get`；把网络和数据库操作移到异步线程，回到 Bukkit 线程时只处理平台对象。
- **缓存读到旧值**：先确认键是否带用户/服务器命名空间，再检查写路径是否调用 `del`/`setExpire`。RedisCache 的 `delPrefix` 使用 `SCAN`，前缀设计要避免误删其他业务键。
- **停止后仍有线程**：确认没有遗留 Lettuce 发布订阅、Alkaid 订阅或业务定时任务；订阅回调可用 `RedisMessage.close()` 取消当前订阅。

可观察验证：启动 Redis 后写入一个带命名空间的键，读取并检查 TTL；重启插件后确认 Alkaid/Lettuce 连接重新建立；关闭 Redis 后确认失败路径不会在主线程等待；玩家缓存测试要分别验证命中、回源、过期和不同 UUID 的键不会互相覆盖。
