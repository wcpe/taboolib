# TabooLib 架构文档

> 本文是 TabooLib 的架构总览。面向「要改这个框架」或「要排查运行时问题」的开发者与 AI 智能体。
> 文中所有机制均以源码为依据，关键类/文件路径均标注，便于核对。
>
> 版本基线：`6.3.0-wcpe.14`（分支 `main`）

---

## 1. 定位与要解决的核心问题

TabooLib 是 Minecraft Java 版服务端的**跨平台插件开发框架**。它在设计上必须同时解决两个硬问题：

1. **依赖冲突**——服务端与其它插件可能自带不同版本的 Guava / Gson / Kotlin / ASM 等。直接把这些库放进插件 jar 并暴露原始包名，几乎必然撞车（`NoSuchMethodError`、`ClassCastException`、`LinkageError`）。
2. **平台差异**——Bukkit / BungeeCord / Velocity / AfyBroker / Hytale / Folia 的 API、线程模型、生命周期各不相同。

对应两套机制：

| 机制 | 解决什么 | 主要实现 |
|---|---|---|
| **类加载隔离 + 依赖重定位** | 依赖冲突 | `ClassAppender`、`IsolatedClassLoader`、`PrimitiveLoader`、`RuntimeEnv`、Shadow |
| **平台抽象层** | 平台差异 | `common-platform-api` + `platform/platform-*`（发布件）+ `platform/*-impl`（实现） |

---

## 2. 模块分层

```
common/              纯 Java 引导器（PrimitiveLoader、ClassAppender、IsolatedClassLoader、生命周期）
common-env/          运行时环境：依赖下载、重定位、Kotlin/协程环境启动（RuntimeEnv）
common-util/         工具库、内部事件总线、ProjectScanner（类扫描）
common-platform-api/ 平台抽象：ProxyPlayer/ProxyCommandSender、命令、事件、调度器、归属执行
common-legacy-api/   向后兼容层（common5 等旧 API）
common-reflex/       反射相关集成
platform/            平台发布件 + 实现
  platform-bukkit / platform-bukkit-impl
  platform-bungee / platform-bungee-impl
  platform-velocity / platform-velocity-impl
  platform-afybroker / platform-application / platform-hytale
module/              功能模块（按领域分组）
  basic/       basic-configuration、basic-submit-chain
  bukkit/      bukkit-ui、bukkit-util、bukkit-xseries、bukkit-hook、bukkit-fake-op、bukkit-navigation
  bukkit-nms/  bukkit-nms-src 源码集 + -stable/-legacy/-tag/-ai/-data-serializer 多版本产物
  database/    database-orm、database-player、database-ioc、h2、redis(alkaid/lettuce)、postgresql…
  minecraft/   minecraft-chat、-command-helper、-effect、-i18n、-kether、-metrics、-multiblocks、-porticus
  incision/    performance（侵入式性能优化）
  script/      script-javascript、script-jexl
userspace/           消费者工程（不进发布产物）
  e2e-harness/       基于 mc-testkit 的端到端测试工程
  geek-tool/
```

**发布约定**

- Maven 坐标：`io.izzel.taboolib:{artifactId}:{version}`
- 不参与发布：父工程（`module`、`platform`、`expansion`）与 `*-impl` 模块
- `platform/platform-*` 是给插件依赖的**发布件**，`platform/*-impl` 是运行时装配的实现

---

## 3. 启动与模块加载链

### 3.1 引导三阶段

以 Bukkit 平台为例，入口是 `taboolib.platform.BukkitPlugin`：

```
BukkitPlugin.<clinit>
  └─ IsolatedClassLoader.init()        // 建立引导沙箱
       └─ PrimitiveLoader.init()       // 真正的引导逻辑
```

`PrimitiveLoader.init()`（[common/src/main/java/taboolib/common/PrimitiveLoader.java](../common/src/main/java/taboolib/common/PrimitiveLoader.java)）：

1. 判定当前是否处于隔离沙箱：`PrimitiveLoader.class.getClassLoader() instanceof IsolatedClassLoader`
2. **加载两遍基础依赖**（`deps()`）：
   - 第一遍：进隔离空间，只用于「把 Env 拉起来」
   - 第二遍：按正式重定位规则 `rule()` 重新加载，供正式使用
3. 加载反射依赖 `org.tabooproject.reflex:reflex` / `analyser`（wcpe 仓库优先，官方仓库兜底）
4. 调用 `loadAll()` 加载框架模块

`deps()` 当前包含：`org.ow2.asm` 9.8（asm / asm-util / asm-commons / asm-tree / asm-analysis，供 incision 使用）与 `me.lucko:jar-relocator` 1.7（运行时重定位器）。

### 3.2 `loadAll()` 顺序（重要）

```
1) 加载 common-env        → 其 extra.properties 指向 common.env.RuntimeEnv.init
2) 校验 Kotlin 环境        → 失败则抛「无法启动 Kotlin 环境。(未能找到 kotlin.Lazy)」
3) 加载 common-util        → 注册 ClassAppender 回调
4) 加载 common-legacy-api
5) 加载 common-platform-api
6) 加载 INSTALL_MODULES    → 由配置项 module= 指定
```

**每个模块 jar 的入口由它自己的 `META-INF/taboolib/extra.properties` 声明**：

```properties
main=common.env.RuntimeEnv
main-method=init
```

`PrimitiveLoader.loadFile()` 会读取该文件并反射调用 `main`/`main-method`。**新增模块时，必须提供这个文件，否则代码永远不会被初始化。**

### 3.2.1 自打包模式（bundleModules）

Gradle 插件侧给 `taboolib { env { bundleModules = true } }` 时（见 `io.izzel.taboolib.gradle.Env`）：
`env.modules` 里声明的模块会**全部内联进插件 jar**（和 `taboo` 配置里的依赖一起走构建期重定位），
运行期不再下载模块 jar —— 只有外部依赖（Kotlin、ASM、jar-relocator、reflex 等）仍按需下载。
便于本地测试 / 离线环境。

- 构建期在插件 jar 内写入 `META-INF/taboolib/bundled.properties`，每行 `mainClass=mainMethod`，
  由各模块 jar 里的 `extra.properties` 汇总而来（顺序：common-env → common-util → common-platform-api → 其余）。
  同时 `env.properties` 的 `module=` 置空（不触发模块下载）。
- 运行期 `PrimitiveLoader.loadBundledModules()` 检测到该清单后跳过 `loadAll()` 的模块下载流程，
  直接反射调用清单里的初始化入口（语义同 `loadFile()`），最后仍校验 Kotlin 环境。
- 注意：此时**所有 TabooLib 类都由插件类加载器加载**。`IsolatedClassLoader.init()` 检测到
  `bundled.properties` 后会使用空 URL（退化成只走父级的代理）——否则它 child-first 会从插件 jar
  再定义一个副本，与插件加载器的类冲突（`LinkageError: bad field type alias`）。
- 与常规模式相比，reflex 会随 `common-reflex` 模块内嵌成**每插件一份**（不再走叶子库共享空间），
  堆占用约 +8MB（Adyeshach+Chemdah 实测）。

### 3.3 生命周期

```
NONE → CONST → INIT → LOAD → ENABLE → ACTIVE → DISABLE
```

- `@Awake` 把某个类的方法绑定到指定生命周期阶段
- `@PlatformSide` 标记代码归属平台（BUKKIT / BUNGEE / VELOCITY / AFYBROKER / APPLICATION）
- `@Inject` 依赖注入，`@SubscribeEvent` 注册事件监听

`ModuleScanner` / `ClassVisitorHandler` 负责在各阶段扫描并注册。

---

## 4. 类加载与重定位

### 4.1 运行期的三层加载器

在真实服务端（以 Paper 为例）观察到的结构：

```
BootstrapClassLoader
PlatformClassLoader
  └─ AppClassLoader
  └─ URLClassLoader(插件组)          ← Paper 的 LoaderClassLoaderGroup，被同组插件共享
       ├─ PluginClassLoader(插件A)   ← 子优先：先找自己 jar
       ├─ PluginClassLoader(插件B)
       └─ …
            └─ IsolatedClassLoader   ← TabooLib 的可选沙箱（enable-isolated-classloader=true）
```

要点：

- **每个插件有独立的 `PluginClassLoader`**，加载自己 jar 内的类时**子优先**（`java.*`/`org.bukkit.*` 等白名单除外）。
- **插件组共享父加载器**：一旦某个类被加载进插件组加载器，同组所有插件看到的是**同一份**。
- **`IsolatedClassLoader` 是 TabooLib 自建的可选沙箱**，默认关闭（`enable-isolated-classloader=false`）。

### 4.2 重定位规则

**构建期**（Shadow，[build.gradle.kts](../build.gradle.kts)）：

```
org.tabooproject.*  →  taboolib.library.*
```

**运行期**（`PrimitiveLoader.rule()`）：

| 原包 | 重定位后 | 说明 |
|---|---|---|
| `org.tabooproject` | `taboolib.library` | 反射库/ASM 等第三方依赖 |
| `me.lucko.jarrelocator` | `jarrelocator15` | 重定位器自身 |
| `org.objectweb.asm` | `asm9` | ASM |
| TabooLib 自身包 | `taboolib` | `skip-taboolib-relocate=true` 可跳过 |
| `kotlin.` | `kotlin{ver}.`（如 `kotlin1822`） | 仅在下载 Kotlin 时追加，见 §6 |
| `kotlinx.coroutines.` | `kotlin{ver}x.coroutines{ver}.`（如 `kotlin1822x.coroutines173`） | 同上 |

**重定位缓存**：重定位后的 jar 会按「内容指纹 + 重定位规则指纹」缓存（`relocateCacheHash`），规则或版本变化会重建，避免复用半成品。

### 4.3 两个配置文件

插件 jar 内 `META-INF/taboolib/` 下两个文件决定运行时行为：

**`version.properties`**（默认值取自 [common/default-settings/version.properties](../common/default-settings/version.properties)）

| 键 | 默认 | 含义 |
|---|---|---|
| `taboolib` | `6.1.0-dev` | 要加载的 TabooLib 模块版本；`skip` 表示不加载 |
| `kotlin` | `1.8.22` | Kotlin 版本；`null` 表示不加载 |
| `kotlin-coroutines` | `1.7.3` | 协程版本；`null` 表示不加载 |
| `skip-kotlin-download` | `false` | 置 `true` 则运行期不再下载 Kotlin |
| `skip-kotlin-relocate` | `false` | 置 `true` 则 Kotlin 不做重定位 |
| `skip-taboolib-relocate` | `false` | 置 `true` 则 TabooLib 自身包不重定位 |

**`env.properties`**（默认值取自 [common/default-settings/env.properties](../common/default-settings/env.properties)）

| 键 | 默认 | 含义 |
|---|---|---|
| `debug` | `false` | 调试日志 |
| `repo-central` / `repo-taboolib` / `repo-reflex` | — | 仓库地址，支持多值逗号分隔，按序回退 |
| `file-libs` / `file-assets` | `libraries` / `assets` | 依赖与资源落盘目录 |
| `enable-isolated-classloader` | `false` | 是否启用隔离沙箱 |
| `module` | `module-chat,module-configuration` | 额外加载的模块（`INSTALL_MODULES`） |
| `force-download-in-dev` | `true` | 开发模式强制重下/重重定位 |

---

## 5. 平台抽象层

### 5.1 服务提供者模式

- `common-platform-api` 定义接口与 `@PlatformService` 注解
- 各 `platform/*-impl` 提供实现，运行时通过 `@Inject` 绑定
- 跨平台代码只依赖 `common-platform-api`，**绝不直接依赖 `platform-bukkit`**

典型抽象：`ProxyCommandSender` / `ProxyPlayer`（`origin` 暴露平台原生对象）、命令系统、事件系统、`PlatformExecutor`（调度）、`PlatformScheduler`（归属调度）。

### 5.2 调度器与 Folia 归属执行

Folia 把线程模型拆成四种：

| 作用域 | 拥有什么 |
|---|---|
| `global`（全局区域） | 玩家列表、计分板、游戏规则等**全局状态**；**不拥有任何区域/实体数据** |
| `region`（区域） | 区块方块等 |
| `entity`（实体） | 跟随实体跨区 |
| `async` | 不碰世界状态 |

因此「切回主线程」在 Folia 上无法表达「实体归属」。`common-platform-api` 提供归属执行 API（[common-platform-api/.../function/OwnedExecution.kt](../common-platform-api/src/main/kotlin/taboolib/common/platform/function/OwnedExecution.kt)）：

- `submitEntityOwned(entity, delay, period, onRetired, executor)` / `supplyEntityOwned(entity) { … }`
- `submitLocationOwned(location, …)` / `supplyLocationOwned(location) { … }`
- `PlatformScheduler.isOwnedByCurrentThread(target)`

**语义（务必记住）**：`delay = 0 && period = 0` 且**当前线程已拥有目标**时 → **同步直执**；否则投递到归属线程。这样非 Folia 的「主线程直执」语义保持不变，Folia 上则落到正确的区域/实体线程。

**踩坑记录**：

- `Bukkit.isPrimaryThread()` 在 Folia 下对所有 tick 线程（区域 + 全局）都返回 `true`，不能用来判断「是不是主线程」。
- `runSync` / `sync` 在非主线程是「投递 + join」，表达不了实体归属；实体操作请用归属执行 API。
- kether 等脚本框架的续体若用 `thenRun` 串联，**对异常完成的 future 不会触发**，会造成脚本静默挂死。写操作要用 `submitEntityOwned` 的显式 `onRetired` 回调处理玩家离线。

---

## 6. Kotlin 与协程的加载（重点）

这是本框架最容易踩坑、也最容易被误解的部分。

### 6.1 三条供给路径

TabooLib 的 Kotlin / 协程来源有且只有三种，实际使用哪种由 `version.properties` + `env.properties` 决定：

| 路径 | 触发条件 | 结果 |
|---|---|---|
| **A. 构建期内嵌**（**官方推荐**） | 打包插件时由 TabooLib Gradle 插件把 Kotlin 重定位后打进插件 jar，并写入 `skip-kotlin-download=true` | 运行期**完全不下载**；Kotlin 在插件 jar 内的 `kotlin{ver}.*` 包中 |
| **B. 运行期下载 + 重定位** | `skip-kotlin-download=false`，且判定环境里**没有** Kotlin | 从 `repo-central` 下载 `kotlin-stdlib` / `kotlin-stdlib-jdk8` / `kotlinx-coroutines-core-jvm`，重定位后加载 |
| **C. 复用环境已有** | 非隔离模式下检测到环境里**已有** `kotlin.Lazy` | **不加载自己那份**，直接用现有的 |

判定代码见 [common-env/.../RuntimeEnv.java](../common-env/src/main/java/taboolib/common/env/RuntimeEnv.java)：

```java
boolean loadKotlin = !KOTLIN_VERSION.equals("null") && !SKIP_KOTLIN_DOWNLOAD;
if (!PrimitiveSettings.IS_ISOLATED_MODE) {
    if (!PrimitiveSettings.SKIP_KOTLIN_RELOCATE) {
        rel.add(new JarRelocation("kotlin.", "kotlin" + 版本号 + "."));
        rel.add(new JarRelocation("kotlinx.coroutines.", "kotlin" + 版本号 + "x.coroutines" + 版本号 + "."));
    }
    if (TabooLib.isKotlinEnvironment()) loadKotlin = false;   // 路径 C
    if (TabooLib.isKotlinCoroutinesEnvironment()) loadKotlinCoroutines = false;
}
```

`isKotlinEnvironment()` 的实现是 `Class.forName("kotlin.Lazy", false, ClassAppender.getClassLoader())`。

### 6.2 重定位命名规则

`getRelocatedKotlinVersion()` = `"kotlin" + formatVersion(KOTLIN_VERSION)`，其中 `formatVersion` 去掉 `.`/`_`/`-`：

| Kotlin 版本 | 重定位包名 | 对应协程包名 |
|---|---|---|
| 1.8.22 | `kotlin1822` | `kotlin1822x.coroutines173` |
| 2.1.0 | `kotlin210` | `kotlin210x.coroutines173` |

**为什么是「版本号做包名」而不是固定前缀**：这样不同 TabooLib 插件依赖不同 Kotlin 版本时，可天然共存、互不覆盖；同版本则共享同一份（Paper 插件组加载器合并）。

**注意**：`kotlin/*` 下的**注解类**（`kotlin/Metadata`、`kotlin/Deprecated`、`kotlin/annotation/*`、`kotlin/jvm/*` 等约十余个）**必须保留原始包名不重定位**，否则 Kotlin 编译器生成的元数据无法被识别。

### 6.3 实测数据（Paper 1.20.1，多插件共存）

用真实服务端 + 三个插件（ServerProbe 与两个内嵌不同 Kotlin 的探测插件）实测：

| 插件 | Kotlin | 协程 | 所在加载器 |
|---|---|---|---|
| 探测插件（低） | 1.6.21 | 1.6.4 | 自己的 `PluginClassLoader` |
| 探测插件（高） | 2.0.0 | 1.9.0 | 自己的 `PluginClassLoader` |
| ServerProbe（真实 TabooLib 插件） | 2.1.0（`kotlin210`，打在 jar 内） | 1.7.3（`kotlin210x.coroutines173` + `kotlin210/coroutines`） | 自己的 `PluginClassLoader` |
| 服务端 / 插件组父加载器 | **无** | **无** | — |

**结论：3 份 Kotlin、3 套协程同时存在，各自隔离，均不冲突。** Paper 1.20.1 的系统类路径上并不带 Kotlin。

> 这里测的是「版本不同 → 各一份」。如果**把版本统一**，同一命名空间的会共享成一份——见 §6.6 的实测。

真实 TabooLib 插件（ServerProbe）的配置长这样，可作为标准范本：

```properties
kotlin=2.1.0
kotlin-coroutines=1.7.3
taboolib=6.3.0-wcpe.11
skip-kotlin-download=true      # 构建期已内嵌，运行期不下载
skip-kotlin-relocate=false
enable-isolated-classloader=false
```

### 6.4 已知问题与结论

1. **`isKotlinEnvironment()` 只认未重定位的 `kotlin.Lazy`**（已知缺陷，已在设计上绕开）

   `TabooLib.isKotlinEnvironment()` 的实现是 `Class.forName("kotlin.Lazy", false, ClassAppender.getClassLoader())`，**只查原始包名**。而一旦启用重定位，Kotlin 被改写成 `kotlin{ver}.`，这个检查就落空。两个方向都会出问题：
   - **该下不下**：判断为「环境里没有 Kotlin」→ 下载并把名字改成 `kotlin{ver}` → 回头又用 `kotlin.Lazy` 校验 → 抛「无法启动 Kotlin 环境」。
   - **该用不上**：误判为「已有 Kotlin」→ 跳过下载 → 模块却发现 `kotlin{ver}` 不存在 → `NoClassDefFoundError: kotlin{ver}/...`。

   **现实中为什么不会绊到你**（两道保险）：
   - **下载门与重定位命名空间已解耦**（`fix(common): kotlin 下载开关与重定位解耦`，PR #13）：新增独立的 `skip-kotlin-download`；官方打包一律 `skipKotlin = true`，**根本不进下载分支**，也就不会出现「下完再校验」的错位。
   - **构建期重定位会一并改写字符串常量**：插件把 TabooLib 自身（含 `TabooLib.class` 里的 `"kotlin.Lazy"` 字面量）一起重定位进影子包时，jar-relocator 会把该字符串同步改写成 `"kotlin{ver}.Lazy"`，检查因此自然命中。

   **仍会踩到的组合**：非隔离模式 + 环境里没有 Kotlin + **显式开启**运行期下载（`skip-kotlin-download=false`）+ **不做**构建期重定位。典型就是手工拼装 jar（详见 §6.5 的反例）。

   **正规写法**（官方 Gradle 插件，摘自真实项目 ServerProbe）：

   ```kotlin
   plugins { id("io.izzel.taboolib") }

   taboolib {
       version { taboolib = "6.3.0-wcpe.14"; skipKotlin = true }  // Kotlin 随发行 jar 内嵌，运行期不下载
       env { install(Basic, BukkitNMS, MinecraftKether, …) }      // 运行期模块声明
       relocate("org.objectweb.asm", "your.pkg.shadow.asm")       // 按需影子化
   }
   ```

   该插件会自动生成 `plugin.yml`、`META-INF/taboolib/version.properties`（带 `Powered by TabooLib` 头）、`env.properties`，并由 `taboolibMainTask` 完成打包与重定位。
2. **「会不会加载两份」的正确回答**：会存在多份，但**不会冲突**——因为各自命名空间不同、加载器不同。真正的风险是：
   - 禁用重定位（`skip-kotlin-relocate=true`）且环境无 Kotlin → 裸 `kotlin.*` 才可能撞；
   - **版本方向**：用低版本 Kotlin 编译的代码跑在高版本 stdlib 上通常安全（Kotlin 向后兼容），反之可能 `NoSuchMethodError`。
3. **协程初始化有线程亲和陷阱**：`Dispatchers` / `CoroutineExceptionHandler` 首次初始化走 `ServiceLoader`，若首次触发在 `AsyncPlayerPreLogin` 这类敌对线程，可能永久毒化共享类。框架因此在启动主线程调用 `warmupKotlinCoroutines()` 预热（见 `RuntimeEnv`）。**改这块代码时不要移除预热**。

---

### 6.5 反例：不要手工拼装插件 jar

「手工拼装」指**不通过 Gradle 构建插件工程**，而是直接下载框架构件再手工组装：

```bash
# 反例：手工拼装（不要这样做）
curl -o common.jar           .../io/izzel/taboolib/common/6.3.0-xxx/common-6.3.0-xxx.jar
curl -o platform-bukkit.jar  .../io/izzel/taboolib/platform-bukkit/6.3.0-xxx/platform-bukkit-6.3.0-xxx.jar
mkdir staging && unzip -oq common.jar -d staging && unzip -oq platform-bukkit.jar -d staging
# 手写 plugin.yml / META-INF/taboolib/version.properties / env.properties
jar cf Probe.jar -C staging .
```

**实测后果**（Paper 1.20.1，非隔离模式，`skip-kotlin-download=false`）：

- TabooLib 确实下载了 `kotlin-stdlib 1.8.22` / `kotlin-stdlib-jdk8` / `kotlinx-coroutines-core-jvm 1.7.3`，并重定位成 `kotlin1822.*`；
- 随后 `loadAll()` 用**未重定位的 `kotlin.Lazy`** 校验 → 失败 → 插件被禁用（`无法启动 Kotlin 环境`）；
- 若环境里已有别的 TabooLib 插件导致判断被误导，则变成跳过下载 → `NoClassDefFoundError: kotlin1822/LazyThreadSafetyMode`。

**手工拼装相比正规构建缺失的东西**：

| 缺失项 | 后果 |
|---|---|
| `skip-kotlin-download=true` | 走进「运行期下载」分支，触发上面的错位 |
| 构建期重定位（含字符串常量改写） | `"kotlin.Lazy"` 检查落空 |
| 与框架版本匹配的模块清单（`env.install(...)`） | 模块缺失或版本错配 |
| 官方插件生成的 `plugin.yml` / `version.properties` / `env.properties` | 配置项遗漏，行为与预期不符 |

**结论**：插件请用官方 Gradle 插件 `io.izzel.taboolib` 构建；手工拼装只适合做一次性排查实验，且必须清楚自己在踩哪些雷区。

---

### 6.6 多插件统一版本：共享同一份（实测，Paper 1.20.1）

**问题**：多插件各自带 Kotlin 时，是各存一份还是共享？版本统一后会变成一份吗？

**结论：会。命名空间是「版本键控」的，同版本 ⇒ 同命名空间 ⇒ Paper 的插件类加载器组让它们共享最先定义的那一份。**

#### 实测 A：版本不统一 → 2 份

三个真实插件同服（Paper 1.20.1）：**ServerProbe**（`skipKotlin=true`，Kotlin 2.1.0 内嵌 jar）、**CoreLib**（kotlin 2.1.0，运行期下载）、**MultiCurrencyEconomy**（kotlin 2.3.21，运行期下载）。

| 命名空间 | 由谁定义 | 其他插件 |
|---|---|---|
| `kotlin210` | **ServerProbe 的 PluginClassLoader**（jar 内嵌） | CoreLib 复用它（`isKotlinEnvironment()` 查 `kotlin210.Lazy` 命中 → 跳过下载） |
| `kotlin2321` | **MCE 的 PluginClassLoader**（`skip-kotlin-download=false` → 运行期下载 kotlin-stdlib 2.3.21 + coroutines 1.7.3 并重定位） | — |

→ **2 份 Kotlin、2 套协程**。

#### 实测 B：统一到 kotlin 2.3.21 + 协程 1.8.1 → 1 份

把三插件都改成 `kotlin=2.3.21` / `kotlin-coroutines=1.8.1` 后重跑：

- **完全没有下载**：日志里没有任何 `正在下载 kotlin-stdlib / coroutines` 的行
- `sc -d kotlin210.Lazy` → **0 行**（旧命名空间消失）
- `sc -d kotlin2321.Lazy` → 命中，`class-loader` = **ServerProbe 的 PluginClassLoader**，`code-source` = `plugin-under-test.jar`
- `kotlin2321x.coroutines181.*`（24 个类）同样挂在 ServerProbe 的 PluginClassLoader
- CoreLib 的 classloader URL 里**没有任何 kotlin jar**（没下载）——它和 MCE 的 `isKotlinEnvironment()` 查 `kotlin2321.Lazy` 时通过**插件类加载器组**看到了 ServerProbe 的那份 → 判定「环境已有」→ 跳过下载

→ **1 份 Kotlin（`kotlin2321`）+ 1 份协程（`kotlin2321x.coroutines181`）**，由最先加载且内嵌它的 ServerProbe 定义，其余复用。

#### 共享是怎么发生的

Paper 的插件类加载器有「组」的概念（`io.papermc.paper.plugin.entrypoint.classloader.group.*`：`SpigotPluginClassLoaderGroup` / `GlobalPluginClassLoaderGroup` / `DependencyBasedPluginClassLoaderGroup` 等）。一个插件的 `PluginClassLoader` 在本 jar 找不到类时，可以到**同组的其他插件类加载器**里查找。

所以：`isKotlinEnvironment()` 在 CoreLib/MCE 里做 `Class.forName("kotlin2321.Lazy", false, 自己的ClassLoader)` 时，会命中 ServerProbe 的 loader 已定义的 `kotlin2321.Lazy` → 返回 `true` → 跳过下载。

**注意**：这个共享是「**同名即同份**」——因为命名空间带版本号，**只有版本完全一致才会撞到同一份**；版本不同自然分家。

#### 想统一版本，要改哪里

| 项 | 值从哪来 | 怎么统一 |
|---|---|---|
| `kotlin` | TabooLib Gradle 插件调 `KotlinPluginWrapperKt.getKotlinPluginVersion(project)` 读**项目应用的 Kotlin Gradle 插件版本**（`Version` DSL 里**没有** kotlin 字段） | 把各工程的 `id("org.jetbrains.kotlin.jvm") version "…"` 改成同一版本 |
| `kotlin-coroutines` | `Version.coroutines`，默认 `1.7.3` | `taboolib { version { coroutines = "1.8.1" } }`（**必须与 `taboo(...)` 依赖中的协程版本一致**，否则命名空间仍是 `coroutines173`） |
| `skip-kotlin-download` | `Version.skipKotlin`，默认 `false` | 内嵌式（`skipKotlin = true`）可行；运行期下载式（false）也行——只要版本一致，谁先提供谁生效 |

#### 统一时踩的坑（都是真实的）

- **CoreLib 升 Kotlin 2.3.21**：`kotlinOptions { … }` DSL 已被移除，要迁到 `compilerOptions { jvmTarget.set(JvmTarget.JVM_1_8); freeCompilerArgs.addAll(...) }`；
- **KSP 版本要跟着走**：CoreLib 的 KSP `2.1.0-1.0.29` 不配 2.3.21，需换 `2.3.15`；而 **KSP 2.3.15 要求 Gradle ≥ 8.13**（CoreLib 的 wrapper 是 8.9，得升）。
- 统一后 `kotlin-plugin` 版本、`coroutines` 声明、`taboo(...)` 依赖三处**必须三处对齐**，任何一处不一致都会把命名空间拆成两份。

---

## 7. 构建与发布

```bash
./gradlew build                      # 全量构建
./gradlew :common-util:build         # 单模块
./gradlew :platform:platform-bukkit-impl:build
./gradlew publishToMavenLocal        # 发布到本地 Maven
./gradlew build -Pdev                # 开发版本
```

- JDK：构建用 JDK 21，产物 `jvmTarget = 1.8`
- Kotlin `1.8.22`，`-Xjvm-default=all`
- Shadow `7.1.2`；`org.tabooproject → taboolib.library` 重定位在 shadowJar 任务中完成
- 仓库：`repo.tabooproject.org`、`maven.wcpe.top`、aliyun 镜像、mavenCentral

**注意**：`maven.wcpe.top` / `repo.wcpe.top` 偶有不可达，会表现为构建卡在解析自定义 fork（如 `reflex:1.2.5-wcpe.1`）。遇到「编译卡死」先查仓库连通性，不要误判为编译慢。

---

## 8. 测试

- 单元测试：`./gradlew test`（CI 同款）
- 端到端：`userspace/e2e-harness`，基于 [mc-testkit](https://github.com/wcpe/mc-testkit)，会拉起真实 Paper/Folia 服务端并注入被测插件
- e2e 不在 CI 默认跑

---

## 9. 修改代码时的检查清单

- [ ] 跨平台模块是否只依赖 `common-platform-api`？
- [ ] 新增模块是否提供了 `META-INF/taboolib/extra.properties`？
- [ ] 触碰世界/实体状态的操作是否用了归属执行 API，而不是 `submit` / `runSync`？
- [ ] 是否保持了**非 Folia 语义不变**？
- [ ] 是否引入了对 Kotlin 版本敏感的 API（协程预热、重定位包名）？
- [ ] 注释是否使用中文？

---

## 10. 相关文档

- 对外文档：<https://docs.tabooproject.org>
- 构件仓库：<https://repo.tabooproject.org>
- 社区文档（枫溪）：<https://taboolib.feishu.cn/wiki/Lzf8wFEsfiHclskCuGkctoUNn9b>
