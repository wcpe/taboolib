# 模块选型与安装

本文面向业务插件开发者，说明 Gradle 插件中的 `install(...)` 组合、实际模块名、平台选择和常见前提。模块清单以本仓库 `settings.gradle.kts` 的 43 个 `module` 工程和正式 Gradle DSL 的 `ModuleName.kt` 为准；DSL 中的 `Basic`、`BukkitUI` 等是**模块数组预设**，不是 Maven 模块名，也不要把预设名写成字符串传给 `install`。

先阅读：

- [开发第一个 Bukkit 插件](getting-started.md)
- [部署和升级共享 Provider](provider.md)
- [架构文档](ARCHITECTURE.md)
- [插件生成器](starter.md)
- [命令与事件](commands-events.md) · [调度](scheduling.md) · [配置](configuration.md)
- [聊天与国际化](chat-i18n.md) · [Bukkit 菜单](bukkit-ui.md) · [Bukkit 工具](bukkit-tools.md)
- [Bukkit NMS](bukkit-nms.md) · [数据库](database.md) · [Redis](redis.md)
- [脚本](scripts.md) · [Minecraft 通用工具](minecraft-tools.md)

## 1. 先选平台，再选功能

使用[构建插件 3.2.0](gradle-dsl.md) 时，先在装配模块选择宿主平台，再按功能追加预设。以下示例沿用[入门工程](getting-started.md)的仓库和编译配置。

```kotlin
import io.izzel.taboolib.gradle.*

taboolib {
    frameworkVersion = "6.5.1"
    coroutinesVersion = "1.8.1"
    install(Basic, Bukkit)
    install(MinecraftChat, I18n, CommandHelper)
}
```

`install` 展开预设，按声明顺序追加并去重。没有预设的模块可以直接传原始发布名，例如 `install("minecraft-multiblocks")`。预设 `Bukkit` 与字符串 `"Bukkit"` 的含义不同。模块坐标为 `top.wcpe.taboolib:<模块名>:<版本>`，嵌套目录不改变发布名。

已有的 `env { install(...) }` 继续可用。多模块工程可以将公共能力放在设置层的 `defaults` 中，将平台预设留给各装配模块。详见[多模块与复合构建](gradle-projects.md)。

### 平台预设

| 业务宿主 | DSL 预设 | 实际平台模块 | 选择依据 |
| --- | --- | --- | --- |
| Bukkit、Paper、Folia | `Bukkit` | `platform-bukkit`、`platform-bukkit-impl` | Bukkit 插件、Paper 插件和 Folia 插件都从这里开始。 |
| BungeeCord | `BungeeCord` | `platform-bungee`、`platform-bungee-impl` | 代理插件使用它，不要与 Bukkit 平台混装作为同一个入口。 |
| Velocity | `Velocity` | `platform-velocity`、`platform-velocity-impl` | Velocity 插件使用它，部署时匹配 Provider 的代理描述文件。 |
| AfyBroker | `AfyBroker` | `platform-afybroker` | AfyBroker 消费者使用它。 |
| 独立应用 | `App` | `platform-application` | 没有 Minecraft 插件宿主、只需要独立程序入口时使用。 |
| Hytale | `Hytale` | DSL 中声明为 `platform-hytale` | 当前仓库的 `settings.gradle.kts` 未包含该工程；使用前先确认所用 Gradle 插件版本确实发布了它。 |

平台模块不是功能模块。Bukkit、BungeeCord、Velocity 和 AfyBroker 只能按业务入口选择对应平台；跨平台功能模块不要直接依赖某个具体平台发布件。`common`、`common-env`、`common-util` 和 `common-platform-api` 是框架内部基础层，业务侧通常不把它们写进 `install`，由模块依赖和 Provider/引导器补齐运行时支撑。

## 2. Provider、`compileOnly` 与业务安装

框架模块、构建依赖和服务端前置插件分别在以下位置声明。

| 名称 | 解决什么问题 | 业务工程怎么做 |
| --- | --- | --- |
| `install(...)` | 告诉 TabooLib 构建插件和运行时需要哪些框架模块 | 在项目的 `taboolib` 中声明模块预设或原始模块名。 |
| `embedProjects(...)`、`embed(...)` | 把业务库装入最终 JAR | 前者接受当前构建中的项目路径，后者可用外部坐标或版本目录条目。 |
| `plugin { dependencies { ... } }` | 在平台描述文件中声明插件前置关系 | 使用 `required("CoreLib")` 或 `optional("Vault")`。 |
| `compileOnly` | 只把外部 API 放到业务代码的编译类路径，不把它打进业务 JAR | 直接调用 Bukkit、Paper、Vault、PlaceholderAPI 或其他外部 API 时，按目标环境添加对应 `compileOnly`。 |
| Provider | 服务器上的共享 TabooLib 运行时，供共享瘦包加载框架类 | 共享模式把 `TabooLibProvider-<版本>.jar` 放入服务器；独立包则按 [Provider 指南](provider.md) 选择内嵌或按需下载。 |

模块工程里的 `compileOnly(project(":common"))`、`compileOnly(project(":platform:platform-bukkit"))` 是**框架自身构建脚本的内部依赖**，不是业务插件的安装示例。业务工程不要复制这些项目路径，也不要把框架源码工程当作外部 API 依赖。

例如，业务代码直接引用 Bukkit API 时仍应在业务工程声明服务器 API：

```kotlin
dependencies {
    // 版本按目标 Paper/Folia 服务端调整；只用于编译，不随插件打包
    compileOnly("io.papermc.paper:paper-api:<目标版本>")
}
```

只要使用 TabooLib 的平台抽象和模块 API，就仍然要在 `install` 中声明模块；`compileOnly` 不能替代模块安装。共享模式下，模块清单会写入业务 JAR 的环境元数据，Provider 按该清单补齐运行时模块。

## 3. 按应用场景查找组合

下面的示例都假定已经选择了一个平台。Bukkit 示例使用 `install(Basic, Bukkit)`；代理或独立应用只需把 `Bukkit` 换成对应平台预设。

| 场景 | 推荐组合 | 搜索关键词 | 一句话选择依据 |
| --- | --- | --- | --- |
| 最小 Bukkit 插件 | `Basic` + `Bukkit` | `Plugin`、生命周期 | `Basic` 提供基础配置和任务链，`Bukkit` 提供 Bukkit/Paper/Folia 入口。 |
| 命令、事件、消息 | `Basic` + `Bukkit` + `minecraft-chat` + `minecraft-i18n` + `minecraft-command-helper` | `CommandHelper`、`SubscribeEvent`、`Component` | 需要命令帮助和可复用文本时一起装聊天、国际化和命令辅助模块。见[命令与事件](commands-events.md)。 |
| 定时任务和协程任务链 | `Basic` + `Bukkit` | `submit`、`chain`、`DispatcherType` | 普通调度用平台 API，跨等待、切线程和重复任务时使用 `basic-submit-chain`。见[调度](scheduling.md)。 |
| 配置文件 | `Basic` + `Bukkit` | `@Config`、`Configuration` | `basic-configuration` 已由 `Basic` 预设安装，适合 YAML、JSON、TOML 和配置节点访问。见[配置](configuration.md)。 |
| 多语言、标题、动作栏 | `Basic` + `Bukkit` + `I18n` | `@Lang`、`TypeText`、`TypeTitle` | 需要语言文件和玩家语言选择时选 `I18n`，只做组件文本时选 `MinecraftChat`。见[聊天与国际化](chat-i18n.md)。 |
| Bukkit 箱子菜单 | `Basic` + `Bukkit` + `BukkitUI` | `MenuBuilder`、`Chest`、`Anvil` | 标准箱子、漏斗、铁砧和可存储菜单优先使用 `BukkitUI`，不要手动挑版本实现。见[Bukkit 菜单](bukkit-ui.md)。 |
| Bukkit 物品、玩家、位置工具 | `Basic` + `Bukkit` + `BukkitUtil` | `ItemBuilder`、`BukkitLocation`、`PlayerUtil` | 需要 Bukkit 扩展工具而不涉及 NMS 时选 `BukkitUtil`。见[Bukkit 工具](bukkit-tools.md)。 |
| Vault、PlaceholderAPI | `Basic` + `Bukkit` + `BukkitHook` | `Vault`、`PlaceholderExpansion` | 需要和外部插件互操作时选 `BukkitHook`，并在服务器安装并启用对应外部插件。 |
| Bukkit NMS、数据包 | `Basic` + `Bukkit` + `BukkitNMS` | `Packet`、`NMS`、`VersionAdaptor` | 只有 Bukkit API 不够、需要数据包或服务端内部类时才选 NMS；先看[Bukkit NMS](bukkit-nms.md)。 |
| NMS 物品标签 | `Basic` + `Bukkit` + `BukkitNMSItemTag` | `ItemTag`、`NMSItemTag` | 只读写物品 NBT/标签时选 ItemTag 组合，不要为了普通物品属性直接引入完整 NMS。 |
| NMS 数据序列化 | `Basic` + `Bukkit` + `BukkitNMSDataSerializer` | `DataSerializer` | 需要网络数据包序列化时使用对应组合；版本实现由预设按组带入。 |
| 实体 AI 或寻路 | `Basic` + `Bukkit` + `BukkitNMSEntityAI` 或 `BukkitNavigation` | `SimpleAi`、`PathFinder` | 改实体目标或路径计算时才引入，普通实体事件不需要 NMS AI。 |
| 关系数据库 | `Basic` + `Bukkit` + `Database` | `HostSQL`、`Table`、`ActionSelect` | 需要显式 SQL 表、查询、过滤和事务时选基础 `database`。见[数据库](database.md)。 |
| 玩家简单键值 | `Basic` + `Bukkit` + `DatabasePlayer` | `PlayerDatabase`、`DataContainer` | 只按 UUID 存取少量字符串键值时选玩家数据库，不必上完整对象映射。 |
| 业务插件内部服务注入 | `Basic` + `Bukkit` + 独立构建插件 `top.wcpe.taboolib.ioc` | `@Service`、`@field:Inject` | 使用 Starter 的 IoC 预设。注解依赖为 `top.wcpe.taboolib.ioc:taboolib-ioc-annotation`，运行时由构建插件接管。 |
| 玩家对象和自动保存 | `Basic` + `Bukkit` + `IOC` + `PtcObject` | `@Component`、`BeanScope.PLAYER`、`PlayerData` | 6.5.1 使用 `@Resource` 或 `PlayerData` 持久化时都应提供 `PtcObject`。两套 PTC 实现仍然二选一。 |
| 对象持久化 | `Basic` + `Bukkit` + `PtcObject` | `persistentContainer`、`DataMapper`、`@Id` | 以 Kotlin 数据类建表、映射、分页和迁移时选 `PtcObject`；它与 `Ptc` 二选一。 |
| 传统容器持久化 | `Basic` + `Bukkit` + `Ptc` | `ContainerBuilder`、`ContainerOperator` | 需要旧式容器和手动表结构操作时选 `Ptc`；新业务优先评估 `PtcObject`。 |
| Redis 单机/集群 | `Basic` + `Bukkit` + `AlkaidRedis` 或 `LettuceRedis` | `RedisConfiguration`、`LettuceRedisClient` | 想用 Alkaid Redis API 选前者，已经围绕 Lettuce 生态或需要其客户端 API 时选后者。见[Redis](redis.md)。 |
| 玩家 Redis 数据 | `Basic` + `Bukkit` + `DatabasePlayerRedis` | `RedisDataContainer` | 需要把玩家键值处理放到 Redis 时选它；它依赖玩家数据库和 Alkaid Redis 组合。 |
| Redis 缓存工具 | `Basic` + `Bukkit` + `database-alkaid-redis-tool` | `RedisCache` | 已经选 Alkaid Redis，只想增加缓存封装时再加这个模块。 |
| JavaScript/JEXL 脚本 | `Basic` + `Bukkit` + `JavaScript` 或 `Jexl` | `script-javascript`、`script-jexl` | 需要脚本表达式时按运行环境选引擎；脚本文件和 Kether 组合见[脚本](scripts.md)。 |
| Kether 游戏脚本 | `Basic` + `Bukkit` + `Kether`，按需加 `JavaScript`/`Jexl` | `Kether`、`ScriptAction` | Kether 是游戏脚本引擎，JavaScript/JEXL 是可选表达式环境，不要混为同一个模块。 |
| 粒子和几何效果 | `Basic` + `Bukkit` + `minecraft-effect` | `ParticleSpawner`、`EffectRenderer` | 需要粒子轨迹、曲线或形状渲染时选效果模块。 |
| 多方块结构 | `Basic` + `Bukkit` + `minecraft-multiblocks` | `DenseMultiblock`、`SparseMultiblock`、`MultiblockRegistry` | 需要验证由多个方块组成的结构时直接安装原始模块名。 |
| BStats 统计 | `Basic` + `Bukkit` + `Metrics` | `Metrics`、`CustomChart` | 需要匿名统计图表时选 `Metrics`，并按发布说明处理隐私与开关。 |
| 跨服通讯 | `Basic` + 对应平台 + `Porticus` | `Porticus`、`Message` | Bukkit 与 BungeeCord 之间传递消息时选 Porticus，并同时满足两端平台前提。 |
| 独立应用 | `Basic` + `App` | `platform-application` | 没有 Bukkit/代理宿主、只需要独立程序生命周期时选 `App`。 |

## 4. DSL 预设速查

以下 36 个预设来自[构建插件 3.2.0 的模块定义](https://github.com/wcpe/taboolib-gradle-plugin/blob/v3.2.0/src/main/kotlin/io/izzel/taboolib/gradle/ModuleName.kt)。预设只是方便传给 `install(...)` 的数组；括号内列出它展开的原始模块名，便于搜索源码、坐标和故障日志。

### 基础、Bukkit 与 NMS

| DSL 预设 | 展开的原始模块名 | 适用说明 |
| --- | --- | --- |
| `Basic` | `basic-configuration`、`basic-submit-chain` | 基础配置和协程任务链。 |
| `BukkitFakeOp` | `bukkit-fake-op`、`bukkit-nms` | Bukkit 虚拟 OP；需要 NMS 能力。 |
| `BukkitHook` | `bukkit-hook` | Vault、PlaceholderAPI 等插件交互。 |
| `BukkitNavigation` | `bukkit-navigation`、`bukkit-nms` | Bukkit 寻路和服务端内部数据访问。 |
| `BukkitUI` | `bukkit-ui`、`bukkit-ui-12100`、`bukkit-ui-legacy`、`bukkit-util`、`bukkit-xseries`、`bukkit-nms`、`minecraft-chat` | 箱子、漏斗、铁砧菜单及其跨版本实现。 |
| `BukkitUtil` | `bukkit-util`、`bukkit-xseries`、`minecraft-chat`、`minecraft-i18n`、`basic-configuration` | Bukkit 物品、位置、语言和扩展工具。 |
| `XSeries` | `bukkit-xseries` | 只需要跨版本材料/实体等标识时使用。 |
| `BukkitNMS` | `bukkit-nms` | NMS 基础、数据包和版本适配入口。 |
| `BukkitNMSUtil` | `bukkit-nms-legacy`、`bukkit-nms-stable`、`bukkit-nms-tag`、`bukkit-nms-tag-modern`、`bukkit-nms-tag-legacy`、`bukkit-nms`，以及 `BukkitUtil` | NMS 常用工具、ItemTag 和 Bukkit 工具的完整组合。 |
| `BukkitNMSItemTag` | `bukkit-nms-tag`、`bukkit-nms-tag-modern`、`bukkit-nms-tag-legacy`、`bukkit-nms`、`minecraft-chat` | 物品标签/物品 NBT。 |
| `BukkitNMSDataSerializer` | `bukkit-nms-data-serializer`、`nms-data-serializer-12005`、`nms-data-serializer-legacy`、`nms-data-serializer-26`、`bukkit-nms` | NMS 数据序列化和版本实现。 |
| `BukkitNMSEntityAI` | `bukkit-nms-ai`、`bukkit-nms` | 实体 AI 和 Pathfinder。 |

### 数据库、文本与跨服

| DSL 预设 | 展开的原始模块名 | 适用说明 |
| --- | --- | --- |
| `Database` | `database`、`basic-configuration` | SQL 表、Host、查询和配置。 |
| `AlkaidRedis` | `database-alkaid-redis`、`basic-configuration` | Alkaid Redis 连接、发布订阅和锁。 |
| `IOC` | `database-ioc`、`basic-configuration` | TabooLib 自带的组件、注入和玩家作用域。 |
| `LettuceRedis` | `database-lettuce-redis`、`basic-configuration` | Lettuce Redis 客户端和集群 API。 |
| `DatabasePlayer` | `database-player` + `Database` | 玩家 UUID 键值数据库。 |
| `DatabasePlayerRedis` | `database-player-redis` + `DatabasePlayer` + `AlkaidRedis` | Redis 后端的玩家数据容器。 |
| `Ptc` | `database-ptc` + `Database` | 传统 Persistent Container。 |
| `PtcObject` | `database-ptc-object` + `Database` | 对象映射 Persistent Container。 |
| `MinecraftChat` | `minecraft-chat` | 文本组件、颜色、点击/悬停和跨平台文本转换。 |
| `MinecraftEffect` | `minecraft-effect` | 粒子和几何效果。 |
| `CommandHelper` | `minecraft-command-helper`、`minecraft-chat`、`minecraft-i18n` | 命令帮助和参数提示。 |
| `I18n` | `minecraft-i18n`、`minecraft-chat`、`basic-configuration` | 多语言资源和语言选择。 |
| `Kether` | `minecraft-kether`、`minecraft-chat`、`minecraft-i18n`、`bukkit-nms`、`bukkit-nms-stable`、`basic-configuration` | Kether 游戏脚本和相关文本、配置、NMS 支撑。 |
| `Metrics` | `minecraft-metrics`、`basic-configuration` | BStats 统计。 |
| `Porticus` | `minecraft-porticus`、`basic-configuration` | BungeeCord 跨服通讯。 |
| `JavaScript` | `script-javascript` | Nashorn JavaScript 环境。 |
| `Jexl` | `script-jexl` | Apache JEXL 表达式环境。 |
| `Incision` | `incision` | 字节码切术；仅在明确需要运行期织入时使用。 |

### 平台预设

| DSL 预设 | 展开的原始模块名 |
| --- | --- |
| `AfyBroker` | `platform-afybroker` |
| `App` | `platform-application` |
| `Bukkit` | `platform-bukkit`、`platform-bukkit-impl` |
| `BungeeCord` | `platform-bungee`、`platform-bungee-impl` |
| `Velocity` | `platform-velocity`、`platform-velocity-impl` |
| `Hytale` | `platform-hytale`（当前仓库未在 `settings.gradle.kts` 注册） |

## 5. 实际模块清单（43 项）

下表按源码工程分组列出实际模块名。带“版本实现”的子项是独立工程，但通常应通过对应的基础模块或 DSL 预设选择，不要把它们误认为新的业务功能。

### 基础（2 项）

| 原始模块名 | 说明 |
| --- | --- |
| `basic-configuration` | 配置文件、节点、类型转换和配置加载。 |
| `basic-submit-chain` | Kotlin 协程任务链、等待、同步/异步切换和重复执行。 |

### Bukkit 常规工具（8 项）

| 原始模块名 | 说明 |
| --- | --- |
| `bukkit-fake-op` | 为玩家提供虚拟 OP 能力，依赖 Bukkit NMS。 |
| `bukkit-hook` | Vault、PlaceholderAPI 等外部插件适配。 |
| `bukkit-navigation` | Bukkit 寻路和路径节点工具，含 NMS 支撑。 |
| `bukkit-ui` | Bukkit 菜单基础实现；版本逻辑由子模块提供。 |
| `bukkit-ui-12100` | `bukkit-ui` 的 1.21.0 及相近版本实现。 |
| `bukkit-ui-legacy` | `bukkit-ui` 的旧版本实现。 |
| `bukkit-util` | Bukkit 物品、位置、玩家、事件和扩展工具。 |
| `bukkit-xseries` | 跨 Minecraft 版本的材料、实体等标识工具。 |

### Bukkit NMS（11 项）

| 原始模块名 | 说明 |
| --- | --- |
| `bukkit-nms` | NMS 基础、数据包、映射和版本适配入口。 |
| `bukkit-nms-ai` | 实体 AI、Pathfinder 和版本实现。 |
| `bukkit-nms-data-serializer` | NMS 数据序列化基础模块。 |
| `nms-data-serializer-26` | 数据序列化的 26 版本实现。 |
| `nms-data-serializer-12005` | 数据序列化的 1.20.5 实现。 |
| `nms-data-serializer-legacy` | 数据序列化的旧版本实现。 |
| `bukkit-nms-legacy` | 旧版本 NMS 工具，例如旧版光照和 Toast。 |
| `bukkit-nms-stable` | 相对稳定的 NMS 物品、消息、计分板和粒子工具。 |
| `bukkit-nms-tag` | ItemTag 基础 API。 |
| `bukkit-nms-tag-modern` | 新版 ItemTag 实现。 |
| `bukkit-nms-tag-legacy` | 旧版 ItemTag 实现。 |

`bukkit-ui-*`、`nms-data-serializer-*` 和 `bukkit-nms-tag-*` 是版本适配组。业务代码应优先安装 `BukkitUI`、`BukkitNMSDataSerializer` 或 `BukkitNMSItemTag`，只有在维护特定服务端版本或自定义装配时才直接挑选子模块。

### Minecraft 通用工具（8 项）

| 原始模块名 | 说明 |
| --- | --- |
| `minecraft-chat` | 文本组件、颜色、点击动作和跨平台文本转换。 |
| `minecraft-command-helper` | 命令参数帮助、补全和命令构造辅助。 |
| `minecraft-effect` | 粒子、曲线和几何效果。 |
| `minecraft-i18n` | 语言资源、语言选择和游戏侧文本类型。 |
| `minecraft-kether` | Kether 游戏脚本引擎和动作注册。 |
| `minecraft-metrics` | BStats 统计和自定义图表。 |
| `minecraft-multiblocks` | Dense/Sparse 多方块结构定义、验证和模拟。 |
| `minecraft-porticus` | Bukkit 与 BungeeCord 间的跨服消息通讯。 |

### 数据库与缓存（11 项）

| 原始模块名 | 说明 |
| --- | --- |
| `database` | Host、表、列、查询、过滤、更新和 SQL/SQLite 基础。 |
| `database-alkaid-redis` | Alkaid Redis 的单机/集群连接、消息和锁。 |
| `database-ioc` | TabooLib 自带的组件容器、字段注入和玩家作用域。 |
| `database-lettuce-redis` | Lettuce Redis 客户端、命令、发布订阅和集群接口。 |
| `database-player` | 按 UUID 管理玩家键值容器。 |
| `database-ptc` | 传统 Persistent Container 和手动容器操作。 |
| `database-ptc-object` | 面向对象的 Persistent Container、DataMapper、迁移和自定义类型。 |
| `database-player-redis` | 基于 Redis 的玩家数据容器。 |
| `database-alkaid-redis-tool` | Alkaid Redis 的缓存工具。 |
| `database-h2` | H2 数据库扩展。 |
| `database-postgresql` | PostgreSQL 驱动扩展。 |

`database-player`、`database-ioc`、`database-ptc` 和 `database-ptc-object` 的选型不要混用：

- 简单键值用 `database-player`。
- 需要对象字段、玩家作用域和自动保存用 `database-ioc`。
- `database-ptc` 与 `database-ptc-object` 是两套 Persistent Container API，**二选一**；新业务通常优先评估 `database-ptc-object`，需要旧式手动表操作时才选 `database-ptc`。
- `database-ioc` 的 IoC 是 TabooLib 框架内的扫描、Bean 作用域和生命周期机制，和 Spring、Koin、Guice 等外部 IoC 不是同一套容器。若业务已经使用外部 IoC，请按外部框架的生命周期自行接入，不要假设 `@Component` 会注册到外部容器。

### 脚本与字节码（3 项）

| 原始模块名 | 说明 |
| --- | --- |
| `script-javascript` | Nashorn JavaScript 运行环境。 |
| `script-jexl` | Apache JEXL 表达式运行环境。 |
| `incision` | 字节码织入、切术 DSL 和运行期增强；属于高级能力。 |

## 6. 特殊前提与常见误用

### Ptc 与 PtcObject 必须二选一

`Ptc` 和 `PtcObject` 都提供 Persistent Container 相关 API，业务工程不要同时安装两者。需要手动声明表结构、使用传统 `ContainerOperator` 时选 `Ptc`；需要从数据类建表、使用 `DataMapper`、集合映射或 SQL 迁移时选 `PtcObject`。两者都依赖 `Database` 和 `Basic` 的配置能力。

### 框架 IoC 不等于外部 IoC

给命令注入问候服务时，按 [Starter 的 IoC 选型表](starter.md#5-独立-taboolib-ioc-与-database-ioc-不是一回事)使用独立 `taboolib-ioc` 和 `top.wcpe.taboolib.ioc.annotation` 下的注解。管理玩家会话时，选择 `install(IOC, PtcObject, Bukkit)`，使用 `taboolib.expansion.ioc.annotation` 下的 `@Component` 和 `@Resource`。6.5.1 的注入路径要解析 `DataMapper`，由 `PtcObject` 提供。持久化另需数据库配置，见[手动接入示例](getting-started.md#按需选择依赖注入)。

`IOC` 预设安装的是 `database-ioc`，通过 `@Component`、`@Resource`、`BeanScope` 和玩家作用域管理 TabooLib 自己扫描到的类。它不会自动接管 Spring/Koin/Guice 的 Bean，也不会把外部容器的对象自动变成 TabooLib Bean。两套 IoC 需要明确边界和生命周期。

### 版本实现不要重复手装

`BukkitUI`、`BukkitNMSDataSerializer` 和 `BukkitNMSItemTag` 已经按组列出基础模块和版本实现。除非确实需要固定版本的编译路径，否则不要再把 `bukkit-ui-12100`、`bukkit-ui-legacy` 或 `*-modern`/`*-legacy` 子项逐个追加，避免重复类和错误版本同时进入模块清单。

### 外部服务和插件仍要准备

`BukkitHook` 不会安装 Vault 或 PlaceholderAPI；Redis 模块不提供 Redis 服务端；MySQL/PostgreSQL/H2 扩展也不替业务部署数据库。使用这些模块前，先准备相应服务、凭据、网络权限和服务器插件，并使用 `compileOnly` 让业务代码获得外部 API 的编译类型。

### Folia 线程模型仍然适用

模块安装不会改变平台线程语义。Folia 下操作实体或区块要使用实体/位置归属调度 API，不要用全局同步调度器证明自己拥有目标实体。详见[调度指南](scheduling.md)和[架构文档](ARCHITECTURE.md)。

## 7. 官方教程与源码入口

- [快速开始](getting-started.md)：业务工程的版本、插件、Provider 和最小入口。
- [Provider 部署](provider.md)：共享瘦包、独立包、缓存和升级。
- [架构文档](ARCHITECTURE.md)：分层、启动链、模块加载和平台抽象。
- [公共生命周期与入口](../common/README.md)：框架入口、生命周期和扫描。
- [任务链示例](../module/basic/basic-submit-chain/README.md)
- [玩家键值数据库示例](../module/database/database-player/README.md)
- [玩家作用域与框架 IoC 示例](../module/database/database-ioc/README.md)
- [多方块结构示例](../module/minecraft/minecraft-multiblocks/README.md)
- [Incision 说明](../module/incision/README.md)
- [Bukkit 工具说明](https://github.com/wcpe/taboolib/tree/main/module/bukkit/bukkit-util)
- [Bukkit NMS 旧版工具说明](https://github.com/wcpe/taboolib/tree/main/module/bukkit-nms/bukkit-nms-legacy)
- [Bukkit NMS 稳定工具说明](https://github.com/wcpe/taboolib/tree/main/module/bukkit-nms/bukkit-nms-stable)
- [Bukkit ItemTag 说明](https://github.com/wcpe/taboolib/tree/main/module/bukkit-nms/bukkit-nms-tag)
