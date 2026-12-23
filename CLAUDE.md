# CLAUDE.md

本文件是 Claude Code 在本仓库工作的入口说明。

- **协作规范以 [AGENTS.md](AGENTS.md) 为准**（语言、提交规范、临时文件、项目内规则等），本文件不重复展开。
- **架构细节见 [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)**（分层、启动链、类加载与重定位、平台抽象、Kotlin 与协程、Folia 线程模型、构建发布、修改检查清单）。

**语言约定：所有对话、输出、代码注释一律使用简体中文。**

---

## 项目概述

TabooLib 是 Minecraft（Java 版）服务端的跨平台插件开发框架，基于 Kotlin 构建，支持 Bukkit / Folia / BungeeCord / Velocity / AfyBroker / Hytale。

- 当前版本：`gradle.properties` 的 `version`（当前 `6.3.0-wcpe.14`），主线分支 `main`
- 两条铁律：**跨平台模块只依赖 `common-platform-api`**；**不得改变非 Folia（旧 Bukkit）语义**

## 构建命令

```bash
./gradlew build                      # 全量构建
./gradlew :common-util:build         # 单模块
./gradlew :module:bukkit:bukkit-ui:build
./gradlew :platform:platform-bukkit-impl:build
./gradlew publishToMavenLocal        # 发布到本地 Maven
./gradlew build -Pdev                # 开发版本
```

> Gradle 命令**串行**执行（并发会 daemon 锁竞争）。「编译长时间卡住」通常是私有仓库不可达（`maven.wcpe.top` / `repo.wcpe.top`），先测连通性。

## 基础架构

### 模块层次

```
common/              纯 Java 引导器（PrimitiveLoader、ClassAppender、IsolatedClassLoader、生命周期）
common-env/          运行时环境：依赖下载、重定位、Kotlin 与协程环境启动（RuntimeEnv）
common-util/         工具库、内部事件总线、ProjectScanner
common-platform-api/ 平台抽象（ProxyPlayer/ProxyCommandSender、命令、事件、调度器、归属执行）
common-legacy-api/   向后兼容层（common5 等）
platform/            platform-{bukkit,bungee,velocity,afybroker,application,hytale}（发布件）+ 对应 *-impl
module/              basic / bukkit / bukkit-nms / database / minecraft / incision / script
userspace/           消费者工程（e2e-harness 等，不进发布产物）
```

### 启动链（Bukkit 为例）

```
BukkitPlugin.<clinit>
  └─ IsolatedClassLoader.init() → PrimitiveLoader.init()
       ├─ deps()：ASM 9.8 ×5 + jar-relocator 1.7（加载两遍：引导用 / 正式用）
       ├─ reflex / analyser
       └─ loadAll()：
            common-env（触发 RuntimeEnv.init，启动 Kotlin 环境）
            → 校验 Kotlin 环境 → common-util → common-legacy-api
            → common-platform-api → INSTALL_MODULES（配置项 module=）
```

**每个模块的入口由它自己的 `META-INF/taboolib/extra.properties` 声明**（`main` / `main-method`），新增模块必须提供该文件，否则不会被初始化。

### 生命周期与注解

`NONE → CONST → INIT → LOAD → ENABLE → ACTIVE → DISABLE`

- `@Awake` 绑定生命周期、`@PlatformSide` 标记平台、`@Inject` 注入、`@SubscribeEvent` 注册事件

### 类加载与重定位

- 构建期（Shadow）：`org.tabooproject` → `taboolib.library`
- 运行期（`PrimitiveLoader.rule()`）：jar-relocator → `jarrelocator15`、ASM → `asm9`、TabooLib 自身包重定位（可关）
- 可选沙箱：`IsolatedClassLoader`（`enable-isolated-classloader`，默认 `false`）
- 插件 jar 内 `META-INF/taboolib/version.properties` 与 `env.properties` 决定运行时行为

### 平台抽象

`common-platform-api` 定义接口与 `@PlatformService`，各 `platform/*-impl` 提供实现，运行时经 `@Inject` 绑定。

## Kotlin 与协程（易踩坑，务必注意）

版本由插件 jar 内 `META-INF/taboolib/version.properties` 决定：

```properties
kotlin=1.8.22            # 默认值；官方打包时按插件实际依赖改写
kotlin-coroutines=1.7.3
skip-kotlin-download=false
skip-kotlin-relocate=false
```

三条供给路径：

| 路径 | 条件 | 结果 |
|---|---|---|
| A. **构建期内嵌（官方推荐）** | 打包时重定位 Kotlin 进插件 jar + `skip-kotlin-download=true` | 运行期不下载，Kotlin 在 jar 内 `kotlin{ver}.*` |
| B. 运行期下载 + 重定位 | `skip-kotlin-download=false` 且环境无 Kotlin | 下载 1.8.22 / 1.7.3 并重定位 |
| C. 复用环境已有 | 非隔离模式检测到 `kotlin.Lazy` | 不加载自己那份 |

重定位包名带版本号：`kotlin.` → `kotlin{ver}.`（如 `kotlin1822`、`kotlin210`），`kotlinx.coroutines.` → `kotlin{ver}x.coroutines{ver}.`（如 `kotlin1822x.coroutines173`）。**`kotlin/*` 下的注解类（`kotlin/Metadata`、`kotlin/Deprecated` 等）必须保持原包名。**

**实测结论（Paper 1.20.1）**：三个插件分别内嵌 1.6.21 / 2.0.0 / 2.1.0 时，三份 Kotlin 与三套协程同时存在且**互不冲突**（各自独立 `PluginClassLoader` + 不同重定位命名空间）；服务端系统类路径本身不带 Kotlin。

**已知问题**：非隔离模式 + 环境无 Kotlin 时，运行期自动下载路径不自洽——会下载并重定位成 `kotlin{ver}`，但随后用未重定位的 `kotlin.Lazy` 校验 → 报「无法启动 Kotlin 环境」；隔离模式下则可能 `NoClassDefFoundError: kotlin{ver}/...`。手工拼装插件会踩到，**请用官方 TabooLib Gradle 插件打包**。

**不要移除** `RuntimeEnv.warmupKotlinCoroutines()` 的协程预热——它规避 `Dispatchers` 首次初始化落在 `AsyncPlayerPreLogin` 等敌对线程导致的共享类永久毒化。

## Folia 线程模型（摘要）

- `Bukkit.isPrimaryThread()` 在 Folia 下对所有 tick 线程都返回 `true`，**不能判断主线程**
- 全局区域**不拥有**区域/实体数据；实体/方块操作必须在归属线程
- 用归属执行 API：`submitEntityOwned` / `supplyEntityOwned` / `submitLocationOwned` / `supplyLocationOwned`（`common-platform-api`）；`delay=0 && period=0` 且已拥有目标时同步直执
- `runSync` / `sync` 不能表达实体归属，勿用于实体操作
- 脚本框架（kether）续体若用 `thenRun` 串联，对异常完成的 future 不触发 → 脚本静默挂死；写操作需用 `onRetired` 处理玩家离线

## 技术约束

- **Java 8 兼容**：`jvmTarget = 1.8`、`sourceCompatibility = 1.8`（构建用 JDK 21、Gradle 9.9.3）
- **Kotlin 语言/运行时 1.8.22**（构建插件 `1.9.24`，`languageVersion/apiVersion = 1.8` 保持元数据兼容），启用 `-Xjvm-default=all`
- 包结构：`taboolib.common.*`、`taboolib.platform.*`、`taboolib.module.*`
- Maven 坐标：`io.izzel.taboolib:{模块名}:{版本}`；`module`/`platform`/`expansion` 父工程与 `*-impl` 不发布
- 关键依赖：Guava 21.0、Gson 2.8.7、Commons Lang3 3.5、TabooProject Reflex（版本见 `gradle.properties`）、Shadow `9.6.1`（`com.gradleup.shadow`）

## 外部文档

- 官方文档：<https://docs.tabooproject.org>
- 构件仓库：<https://repo.tabooproject.org>
- 非官方文档（枫溪）：<https://taboolib.feishu.cn/wiki/Lzf8wFEsfiHclskCuGkctoUNn9b>
