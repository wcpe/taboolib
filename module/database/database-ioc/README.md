# 玩家作用域与依赖注入

`database-ioc` 用 `@Component` 注册由容器管理的对象（Bean），用 `@Resource` 注入依赖。在 Bukkit 上，可以为每位玩家创建独立的服务和数据对象，由容器负责加载、定期保存和退出清理。只需要读写简单键值时，也可以使用[玩家键值数据库](../database-player/README.md)。

## 业务工程安装与前提

玩家作用域 IoC 需要配置模块；本文的 `PlayerData` 持久化还需要对象容器和数据库，推荐在 `IOC` 预设上追加 `PtcObject`：

```kotlin
install(IOC, PtcObject, Bukkit)
```

6.5.1 在解析 `@Resource` 时会先访问 `DataMapper`，即使只注入普通组件也请带上 `PtcObject`。单纯注册不需要字段注入或持久化的组件时可以只安装 `IOC` 与平台。使用 Starter 独立 IoC 的 `@Service` 和 `@field:Inject` 时，按[独立 IoC 接入说明](../../../docs/starter.md#生成器-ioc-示例)配置。

上方包含 `PtcObject` 的组合等价于以下原始模块名配置。

```kotlin
install(arrayOf("database-ioc", "database-ptc-object", "database", "basic-configuration"), Bukkit)
```

这里的 IoC 是 TabooLib 自带的 `@Component`/`@Resource` 容器，不是 Spring、Koin 或 Guice；不要同时安装 `database-ptc` 与 `database-ptc-object`。Bukkit/Paper/Folia 业务还需要对应平台 API。详见[模块选型与安装](../../../docs/modules.md)、[数据库指南](../../../docs/database.md)和[配置指南](../../../docs/configuration.md)。

## 选择作用域

| 作用域 | 创建时机 | 获取方式 | 清理时机 |
| --- | --- | --- | --- |
| `BeanScope.SINGLETON`（默认） | 容器初始化时创建一次 | `BeanContainer.getBean(类型::class.java)` | 插件停用时 |
| `BeanScope.PROTOTYPE` | 每次调用 `getBean` 时创建 | `BeanContainer.getBean(类型::class.java)` | 容器不保留实例，调用方管理资源 |
| `BeanScope.PLAYER` | 玩家加入或容器接管已在线玩家时 | `player.ioc<类型>()` 或 `PlayerScope.getBean(uuid, 类型::class.java)` | 玩家退出或插件停用时 |

[ComponentVisitor](https://github.com/wcpe/taboolib/blob/main/module/database/database-ioc/src/main/kotlin/taboolib/expansion/ioc/visitor/ComponentVisitor.kt) 在 `ENABLE` 阶段扫描插件中的组件。`ACTIVE` 阶段若发现组件，容器先初始化持久化层，再创建单例、注入依赖并调用初始化回调，最后加载已在线玩家。插件无需再手动扫描和注册这些类。

## 注册和获取组件

使用有公开无参构造器的普通类。以下示例把每名玩家的区域数量上限放在单例里，玩家服务通过字段注入复用同一份规则。

```kotlin
import taboolib.expansion.ioc.annotation.Component
import taboolib.expansion.ioc.annotation.Resource
import taboolib.expansion.ioc.bean.BeanContainer
import taboolib.expansion.ioc.bean.BeanScope

@Component
class RegionRules {
    val limit = 3
}

@Component(scope = BeanScope.PLAYER)
class RegionService {
    @Resource
    lateinit var rules: RegionRules

    fun canCreate(currentCount: Int): Boolean = currentCount < rules.limit
}

fun currentLimit(): Int? {
    return BeanContainer.getBean(RegionRules::class.java)?.limit
}
```

[BeanContainer](https://github.com/wcpe/taboolib/blob/main/module/database/database-ioc/src/main/kotlin/taboolib/expansion/ioc/bean/BeanContainer.kt) 按声明的具体类型匹配字段。玩家服务还可以注入同一玩家的其他组件。不要把玩家组件注入单例，也不要把 `PROTOTYPE` 当作注入目标。依赖未解析时，字段不会赋值。

构造函数执行时还没有注入字段。需要在注入后执行的逻辑可放在 `@PostConstruct` 方法中，销毁前的清理逻辑可放在 `@PreDestroy` 方法中。每个类对每种注解只声明一个无参方法。

## 配置数据库

持久化层通过 `database-ptc-object` 的 [db()](https://github.com/wcpe/taboolib/blob/main/module/database/database-ptc-object/src/main/kotlin/taboolib/expansion/PersistentContainer.kt) 选择数据库。没有加载 `config.yml` 或 `database.enable` 为 `false` 时，使用插件数据目录中的 SQLite 文件 `data.db`。

若要使用 MySQL，将下列配置放入插件的 `src/main/resources/config.yml`，并在部署环境填写连接参数。使用 PostgreSQL 时把 `type` 改为 `postgresql` 并调整端口等参数。

```yaml
database:
  enable: true
  type: mysql
  host: localhost
  port: 3306
  user: plugin_user
  password: ""
  database: minecraft
  table-prefix: "region_"
```

如果插件尚未加载该文件，可通过配置模块的 `@Config` 在 `INIT` 阶段加载。已经加载过的插件可以复用已有配置。

```kotlin
import taboolib.module.configuration.Config
import taboolib.module.configuration.Configuration

object RegionConfig {
    @Config("config.yml")
    lateinit var config: Configuration
}
```

## 创建玩家数据

下面为每位玩家记录一个当前选中的区域。继承 `PlayerData` 即可获得带 `@Id` 的 `uuid` 字段，框架会为新实例填入玩家 UUID。`regionId` 是玩家当前选择的区域标识，同一玩家切换区域时会更新同一条记录。

```kotlin
import taboolib.expansion.ioc.annotation.Component
import taboolib.expansion.ioc.bean.BeanScope
import taboolib.expansion.ioc.scope.PlayerData

@Component(scope = BeanScope.PLAYER)
class RegionData : PlayerData() {
    var regionId: String = ""
    var weight: Int = 0
}
```

玩家数据加载后可以直接读取或在回调内修改。下面两种调用访问同一位玩家的同一份数据。获取失败时，第一种形式返回 `null`，第二种形式跳过回调。

```kotlin
import org.bukkit.entity.Player
import taboolib.expansion.ioc.scope.ioc

fun selectedRegion(player: Player): String? {
    return player.ioc<RegionData>()?.regionId
}

fun selectRegion(player: Player, id: String) {
    player.ioc<RegionData> {
        regionId = id
    }
}
```

直接修改字段只改变内存中的对象。容器会在定期保存或玩家退出时尝试写入数据库。

## 用管理器封装业务操作

需要主动写入、查询或处理玩家生命周期时，继承 [PlayerOperator](https://github.com/wcpe/taboolib/blob/main/module/database/database-ioc/src/main/kotlin/taboolib/expansion/ioc/scope/PlayerOperator.kt)，并把具体数据类写在泛型参数中。管理器和上面的 `player.ioc<RegionData>()` 会复用同一份数据。

```kotlin
import taboolib.expansion.ioc.annotation.Component
import taboolib.expansion.ioc.bean.BeanScope
import taboolib.expansion.ioc.scope.PlayerOperator

@Component(scope = BeanScope.PLAYER)
class RegionManager : PlayerOperator<RegionData>() {

    fun selectAndSave(id: String, weight: Int) {
        data.regionId = id
        data.weight = weight
        update()
    }

    fun updateExistingWeight(weight: Int) {
        data.weight = weight
        update(RegionData::weight)
    }
}
```

- `update()` 调用 `insertOrUpdate`，可用于首次保存。指定属性的版本按主键执行更新，只适用于已有记录，也可传入多个属性。
- `findById`、`list`、`top` 等查询可以访问其他记录。需要在单独的服务中查询时，可以注入 `@Resource lateinit var mapper: DataMapper<RegionData>`，其中 `DataMapper` 位于 `taboolib.expansion`。
- 主动调用更新和查询会在调用线程访问数据库。常规修改可以留给自动保存，避免在游戏线程频繁执行阻塞操作。

也可以同时取得管理器和数据。下面的回调仅在两者都已加载时执行。

```kotlin
import org.bukkit.entity.Player
import taboolib.expansion.ioc.scope.ioc

fun raiseWeight(player: Player) {
    player.ioc<RegionManager, RegionData> { manager, data ->
        if (data.regionId.isNotEmpty()) {
            manager.data.weight += 1
        }
    }
}
```

## 自定义字段的序列化

若要给区域增加一个坐标字段，可以在插件的扫描范围内声明实现 `CustomType` 的对象。以下示例将两个整数存入同一列。将 `var origin = RegionPoint(0, 0)` 添加到 `RegionData` 即可使用这个类型。

```kotlin
import taboolib.expansion.CustomType

data class RegionPoint(val x: Int, val z: Int)

object RegionPointType : CustomType {
    override val type: Class<*> = RegionPoint::class.java

    override fun serialize(value: Any): String {
        val point = value as RegionPoint
        return "${point.x},${point.z}"
    }

    override fun deserialize(value: Any): RegionPoint {
        val parts = value.toString().split(',', limit = 2)
        require(parts.size == 2) { "区域坐标必须包含两个整数" }
        return RegionPoint(parts[0].toInt(), parts[1].toInt())
    }
}
```

[CustomTypeFactory](https://github.com/wcpe/taboolib/blob/main/module/database/database-ptc-object/src/main/kotlin/taboolib/expansion/CustomTypeFactory.kt) 在 `INIT` 阶段注册转换器。使用自定义集合类型时，还可以通过 `elementType` 指定元素类型。

## 玩家数据何时保存

[PlayerScope](https://github.com/wcpe/taboolib/blob/main/module/database/database-ioc/src/main/kotlin/taboolib/expansion/ioc/scope/PlayerScope.kt) 监听玩家加入与退出事件。通常无需另写监听器来重复加载或保存。

| 时机 | 对当前玩家执行的操作 |
| --- | --- |
| 加入或补载 | 先按 UUID 查询数据，未找到时构造新对象。再绑定管理器、创建服务并注入依赖。管理器先执行 `onLoad()`，再执行自己的 `@PostConstruct` |
| 每 6000 tick | 异步调用管理器的 `onSave()`，随后保存数据。请勿在该回调里直接访问玩家实体或世界 |
| 退出 | 管理器依次执行 `onSave()` 和 `onQuit()`，再执行自己的 `@PreDestroy`。容器保存数据并移除玩家缓存 |
| 插件停用 | 处理剩余在线玩家，调用单例的 `@PreDestroy`，关闭持久化容器并清理注册信息 |

若数据没有写入，先检查持久化层是否初始化成功。`player.ioc` 能取到内存对象并不代表数据库已就绪。可以用 `manager.getMapper()` 检查当前数据类的映射器是否可用。
