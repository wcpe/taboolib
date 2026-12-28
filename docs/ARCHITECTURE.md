# TabooLib 架构文档

> 本文是 TabooLib 的架构总览。面向「要改这个框架」或「要排查运行时问题」的开发者与 AI 智能体。
> 文中所有机制均以源码为依据，关键类/文件路径均标注，便于核对。
>
> 下一版：框架 `6.4.1`、Gradle 插件 `3.0.0`。历史基线为 `6.3.0-wcpe.14`，实测记录保留当时版本。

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
  database/    database-player、database-ioc、h2、redis(alkaid/lettuce)、postgresql…
  minecraft/   minecraft-chat、-command-helper、-effect、-i18n、-kether、-metrics、-multiblocks、-porticus
  incision/    performance（侵入式性能优化）
  script/      script-javascript、script-jexl
userspace/           消费者工程（不进发布产物）
  e2e-harness/       基于 mc-testkit 的端到端测试工程
  geek-tool/
```

**发布约定**

- 框架模块：`top.wcpe.taboolib:{artifactId}:{version}`。构建期解析、运行期引导及共享模块补全均使用此分组，不回退旧组 `io.izzel.taboolib`。运行时包名仍为 `taboolib.*`，Reflex 坐标不变。
- Gradle 插件 ID：`top.wcpe.taboolib`，实现构件 `top.wcpe.taboolib:taboolib-gradle-plugin:3.0.0`。插件版本与框架版本独立，必须显式设置 `version.taboolib`。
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
默认重定位，无需提供者。运行期不再下载已内嵌的模块 jar，但 Kotlin、ASM 等外部依赖仍可能按需下载，不能据此保证离线运行。

- 构建期在插件 jar 内写入 `META-INF/taboolib/bundled.properties`，每行 `mainClass=mainMethod`，
  由各模块 jar 里的 `extra.properties` 汇总而来（顺序：common-env → common-util → common-platform-api → 其余）。
  同时在 `env.properties` 中清空 `module=`，用 `bundled-modules=` 登记已内嵌模块，供共享补全跳过。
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

   **目标版写法**（由 ServerProbe 的旧版示例改写，假设工程已另行内嵌 Kotlin 和协程）：

   ```kotlin
   import io.izzel.taboolib.gradle.*

   plugins { id("top.wcpe.taboolib") version "3.0.0" }

   taboolib {
       version { taboolib = "6.4.1"; skipKotlin = true }  // 只跳过下载，不负责内嵌 Kotlin
       env { install(Basic, Bukkit) }
       relocate("org.objectweb.asm", "your.pkg.shadow.asm")  // 按需重定位
   }
   ```

   构建插件在 `jar` 任务中生成 `plugin.yml`、`META-INF/taboolib/version.properties` 和 `env.properties` 并完成重定位，`taboolibMainTask` 保留为兼容入口。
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

**结论**：上面的旧版实测使用 `io.izzel.taboolib` 分组。目标版请用 Gradle 插件 `top.wcpe.taboolib` 构建；手工拼装只适合一次性排查。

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

## 6.7 共享框架模式与每插件上下文（TabooLibContext）

### 什么是共享框架模式

常规模式下 TabooLib Gradle 插件在构建期把 `taboolib.*` 重写成 `<插件包名>.taboolib`，
每个插件的框架类天然隔离。而 `sharedTabooLib = true` 的部署里，多个插件以**原始包名**
共享同一份 `taboolib.*` 类（由最先加载的插件/提供者插件承载，`skip-taboolib-relocate=true`），
目的是减少重复的框架类定义和元空间开销。框架类共享不等于整个扫描状态共享，
评估内存收益时要分别测量回收后的堆、元空间和进程驻留内存。

代价：框架原本的静态状态（生命周期、唤醒类、扫描结果、服务表、Plugin 实例）进程唯一一份，
且入口类的 `<clinit>` 只执行一次——后续插件不经历 CONST、扫到的是别人的类图、
`Plugin.setInstance` 互相覆盖。

### 解法：TabooLibContext

`taboolib.common.TabooLibContext` 把每插件状态收进按插件认领的上下文：

| 状态 | 位置 |
|---|---|
| 生命周期阶段/任务表 | `currentLifeCycle` / `lifeCycleTask` |
| 唤醒类 | `awakenedClasses`（`TabooLib.getAwakenedClasses()` 路由） |
| 平台服务表 | `serviceMap`（`PlatformFactory.serviceMap` 门面路由） |
| Plugin 实例 | `plugin`（`Plugin.getInstance/setInstance` 路由） |
| 扫描状态 | `extensions["taboolib.scan"]`（`ProjectScanState`） |
| 临时数据目录、文件缓存及自动保存注册状态 | `extensions["taboolib.module.configuration.LocalData.state"]`（`LocalDataState`） |
| 访问者状态 | `extensions["taboolib.visitor"]`（`VisitorState`） |
| 停止标记 / 类查找器 | `stopped` / `classFinder` |

`TabooLibContext.current()` 的解析顺序：

1. **线程绑定**（`bind/unbind`）：平台入口（构造函数、onLoad/onEnable/onDisable/invokeActive）
   与框架投递的每个任务（调度器、执行器、事件/命令回调）在提交点捕获、执行点恢复；
2. **调用栈推断**：无绑定的线程（插件自己的异步线程、netty 线程）找栈上第一个
   「属于某插件类加载器且不是框架类」的业务类，按类缓存归属结果（限深 16 帧）；
3. **first 兜底**：与旧全局行为一致。

模板机制：登记进**首个上下文**的生命周期任务同时写入进程级模板，后续插件 `claim` 时复制快照
——模块机制（扫描、注入、释放）只初始化一次，但每个插件都要按自己的类图跑一遍。

### 关键规则（改代码前必读）

- **CONST 点火在构造函数，不在 `<clinit>`**：共享模式下 clinit 只跑进程级引导
  （`IsolatedClassLoader.init`）；每插件的 CONST→INIT 在构造函数内绑定上下文后点火。
  单插件场景顺序不变（原 clinit CONST 同样紧贴构造函数）。
- **扫描范围 = 本插件 jar + 框架 jar 中的框架类**（`ProjectScanState`）：
  消费者插件 jar 里没有模块/平台实现类，不并入框架类的话服务注册全缺失；
  但框架 jar 混有提供者的业务类，必须按框架包名过滤，否则会误唤醒提供者的业务。
  过滤时只看类名：全命中时复用本次扫描的原映射，混合包使用按键过滤的只读视图。
  不要在这里用 `filterKeys`，它会读取每个命中项的值，导致每个消费者都长期持有一整份框架反射结构。
- **临时数据归属**：`createTempData` 和兼容入口 `createLocal` 只在同一上下文内按相对路径复用配置。
  每个上下文仅注册一个自动保存任务，以首次成功注册的周期为准；注册失败可以重试。
  定时保存使用提交时的上下文，`LocalData.saveAll()` 仅保存当前上下文的文件。未使用临时数据的插件关闭时不创建状态。
- **类解析用 `context.pluginClassLoader`**，不是 `ClassAppender.getClassLoader()`：
  共享模式下后者是提供者的加载器，解析不到消费者自己的业务类。
- **并行流内禁止解析上下文**：ForkJoinPool worker 没有线程绑定，
  进入 `parallelStream` 前必须把所需状态捕获进局部变量。
- **reflex 版本键命名空间的重定位规则不受 `skip-taboolib-relocate` 影响**：
  发布的模块构件在构建期已把 reflex 引用改写成 `taboolib.library.reflex`，
  共享空间把它装进版本键命名空间（`taboolib.library.reflex.v…`），
  模块引用必须继续改指版本键——即便框架包本身不重定位。
- **extraLoaded*（模块扫描产物）保持全局共享**：模块 jar 是同一批文件、同一个 Class，
  按插件各存一份反而会让后续插件扫不到模块里的服务类。
- **服务/API 的 lazy 与缓存禁止进程级记忆化**：`executorService`/`commandService` 等
  一律每次经 `PlatformFactory.getService` 解析（底层是 ConcurrentHashMap 查找）。

### 部署拓扑学（类解析顺序决定一切）

Paper 的插件类解析顺序为：父级（服务端）→ **自身 jar** → libraryLoader → 跨插件组查找；
资源解析则**严格按插件隔离**（只查自己 jar）。这两个不对称的事实决定：

- **内嵌字节的插件必然自我托管**：同名类永远优先用自己 jar 的副本，跨插件共享不会发生。
  「先尝试共享、失败再回退内嵌」的运行时路径在技术上不存在。
- **瘦消费者（不含框架字节）必须有提供者先加载**，否则 main 类链接直接
  `NoClassDefFoundError`——因此瘦产物的 `plugin.yml` 必须声明 `depend: [提供者]`，
  gradle 插件在 `sharedTabooLib = true` 时自动注入（提供者名可用
  `sharedTabooLibProviderName` 覆盖，默认 `TabooLib`）。
- **`PrimitiveSettings` 全局只读首个加载者 jar 的配置**：框架类被共享后，其静态初始化
  只执行一次，读到的 `env.properties` / `version.properties` 永远是提供者的。
  消费者的 `env.properties` 由 `SharedFrameworkCheck` 经自己的类加载器单独读取用于模块补全；
  版本声明**不比对**（不做版本校验）。

`env` 中的 `sharedTabooLib` 与 `bundleModules` 互斥；**`sharedTabooLib` 默认开启**。仅声明 `bundleModules = true` 且未显式设置 `sharedTabooLib` 时自动按独立包处理；显式关闭共享（`sharedTabooLib = false`）且未选择自打包时沿用传统按需下载模式。`sharedTabooLibFallback` 必须搭配有效共享模式，不能单独开启（关闭共享后单独开启会报错）。

| 形态 | 配置 | Bukkit 对提供者的依赖 | 语义 |
|---|---|---|---|
| 瘦消费者（默认） | 不设置，或 `env { sharedTabooLib = true }` | `depend: [TabooLib]` | 不含框架字节，保留原包名和模块声明；不做版本校验 |
| 独立包 | `env { bundleModules = true }`（未显式开启共享） | 无 | 内嵌所选模块，默认重定位 |
| 提供者 | 在独立包的 `version` 块中加 `skipTabooLibRelocate = true` | 无 | 保留原包名 `taboolib.*` 供瘦消费者共享 |
| 回退变体 | `env { sharedTabooLibFallback = true }`（保持共享开启） | `softdepend: [TabooLib]` | 保留引导代码并自托管，即使存在提供者也优先使用自身副本；并非全量内嵌，仍可能下载模块 |
| 传统按需下载 | `env { sharedTabooLib = false }` | 无 | 关闭共享，沿用运行期按需下载模块的旧模式 |

框架 GitHub Release 会附带同版本的 `TabooLibProvider-<version>.jar`（插件名 `TabooLib`，保持 `taboolib.*` 原包名并内嵌上述模块）；同时发布 Maven 坐标 `top.wcpe.taboolib:provider:<version>`，便于构建工具获取同一份提供者构件。共享服务端由管理员手动安装/更新到 `plugins/` 后重启，不提供运行期自动下载提供者。

### 共享框架入口（SharedFrameworkCheck）

瘦消费者在构造期比较「框架类的定义加载器」与「自己 main 类的加载器」：不同即说明运行在
别人的框架上，此时只做**模块补全**（见下一节），**不做任何版本校验**。

**为什么不校验版本**：TabooLib 默认向前兼容旧版本 API，运维也会直接换用最新版提供者；
把消费者 jar 里的 `taboolib` / `kotlin` / `kotlin-coroutines` 版本号与运行框架做比对
（无论严格相等还是主版向前兼容）都会在没有必要时拒载插件。因此这里**完全不比版本号**，
任何版本的瘦消费者都直接放行；真缺类时运行期自然会以 `NoClassDefFoundError` 暴露。

**配置读取必须直读插件 jar 条目**（`JarFile`），不得经插件类加载器资源解析：
Paper 的资源解析严格按插件隔离，但 BungeeCord/Velocity 的插件类加载器是跨插件聚合的
（共享框架成立的同一前提），`getResource` 会返回提供者 jar 里的同名资源，
模块补全被静默旁路。直读 jar 在所有平台上无条件正确。

### 模块补全（ensurePluginModules）

消费者构造时读取自身 jar 内 `env.properties` 的 `module=`，避免 `PrimitiveSettings` 只读取提供者配置而遗漏消费者的声明。先跳过核心模块和提供者已登记在 `bundled-modules=` 中的模块，再按进程级注册表（`taboolib.shared-space.module-jar.<名>@<版本>`）查重。

未命中时，从本地缓存或远程仓库取得模块 jar，选取代表类（优先 `extra.properties` 的 `main` 类）交给消费者类加载器试解析。仅在无法解析时加载模块，避免重复定义导致类型分裂或注入错乱。

补全加载期间的调用栈归属推断被抑制（`TabooLibContext.suppressInference`）。抑制窗口内
`registerLifeCycleTask` **绝不走「已越过即立即执行」捷径**——捷径的回落上下文是首个
（提供者）上下文，其生命周期必然已越过早期阶段，任务会只在提供者上跑一次、模板登记与
retro 传播被整个绕过。正确路径：一律登记模板 + retro 传播（已存在上下文阶段未过入队、
已过缓冲待执行），首个上下文单独处理（未过入队、已过缓冲）。

retro 立即执行是**批处理**的：抑制窗口内遇到的立即执行需求按上下文缓冲，
窗口结束（`suppressInference(false)`）时按（生命周期阶段, priority）排序后统一在各自
上下文内执行——与正常生命周期推进的排序契约一致，乱序注册的任务不会倒挂；
执行失败记 ERROR 日志但不中断补全（历史语义为静默 debug，会吞掉模块扫描失败的全部线索）。

配套机制：**注入扫描代数失效**（`scanGeneration`）。运行期类路径在部分插件的首轮注入
扫描之后才并入新模块时，各插件的注入扫描缓存按代数比对自动重建，
迟到模块里的 `@Inject`/`@Awake` 类不会被永久漏掉。代数在扫描**开始**时刻捕获
（不是结束时）：扫描中途并入的类必然留下代数差触发重建；递增发生在
`extraLoadedClasses` 更新之后，时序上无漏失效窗口。

另一配套机制：**注入名单进程级并集**。第一阶段预过滤用的「框架类 + 类级 @Inject」名单
必须取进程级并集而非各插件 ScanState 快照——模块补全期并入 jar 的名单只写进当时归因的
首个上下文，已存在插件的快照不会 retro 更新，用快照会把迟到模块里带类级 @Inject 的类
永久错丢（实测 ProbeB 场景：扫描重建后 @Awake 仍不触发）。

### 共享模式的固有限制

- 共享插件与提供者的 **Kotlin / 协程版本必须完全一致**（`kotlin{版本}.*` 命名空间按版本号
  区分：Kotlin 版本不同会导致类找不到，这是运行期硬约束而非校验）；TabooLib 主版本身
  **不校验版本**（向前兼容，任何版本的瘦消费者都放行）；
- 模块级 `@Awake` 副作用（监听器注册、全局单例）在每个插件的生命周期里各执行一遍，
  模块自身需保证幂等；
- `Reflex.clearCaches()` 是进程级清理，一个插件到 ACTIVE/DISABLE 会影响其他插件的重建
  （正确性无损，仅性能）；
- 上下文注册表无注销路径，插件 unload/reload 场景会驻留（与旧版同类泄漏一致）；
- 模块 init 中直接写上下文实例状态的副作用（如 bukkit-nms 的 `MeteorReflection.init`
  设置 classFinder）在补全场景下只落在首个上下文，触发补全的消费者自己拿到的
  仍是默认值——这类模块级状态若需要逐插件生效，必须改为经生命周期任务模板登记；
- 隔离模式（enable-isolated-classloader）与共享框架不是受支持的组合。

验收实况（Paper 1.20.1）：

- **共享拓扑**（胖提供者 + 两个瘦消费者）：各插件 `Plugin.getInstance()` 各归各、
  生命周期完整、`@Awake` 按插件唤醒、注入缓存键隔离、全程零错误；
- **版本校验**：已移除——任何版本的瘦消费者都直接放行（不再比对版本号）；
- **模块补全**：消费者独有的模块被加载一次（init 单次执行）、生命周期任务经 retro
  传播在全部三个插件上下文各执行一遍、模块内 `@Awake` 经扫描代数重建后逐插件命中；
  CONST 阶段任务的 retro 立即执行实测触发（补全期已越过 CONST 的插件各执行一遍），
  乱序注册（prio 5 先于 prio 1）的任务按排序正确执行（prio-1 在前）；
- **回退拓扑**（无提供者，两个胖回退插件并存）：各自自我托管、互不干扰、双双正常；
- **部署级**（真实 gradle 插件产物：bundled 提供者 + 瘦消费者 + 回退消费者混合）：
  全部启用成功，重叠模块经探针跳过（零重复加载），零错误；
- **生产级**（CoreLib 1.4.1 rebase 主分支后构建产物 + TabooLibProvider 双插件真实拓扑）：
  CoreLib 完整启动（「CoreLib 已启动」）、config.yml 正确释放到插件数据目录、
  Redis 配置节点正常解析、零错误。该次验收钓出并修复两个共享模式实质缺陷：
  ① `releaseResourceFile` 原用框架类自身加载器解析资源（共享模式下=提供者），
  消费者 jar 内资源永远读不到——改按当前上下文插件类加载器解析；
  ② `ConfigLoader.files` 原按文件名进程级共享，多消费者同名 config.yml 会跨插件
  串配置——改按上下文名隔离缓存键；
- **临时数据隔离**：两个插件分别用 `createTempData` 写入同名文件。独立和共享两种部署下，
  延迟回调都只读到自己的标识，关服前已由定时任务持久化。插件关闭时只修改内存，
  框架进入 DISABLE 后，各自目录中的文件都包含本插件新增的关闭标识；
- **批量对照**：5、20、50、100 个合成业务插件分别用独立重定位包与共享瘦包运行，
  共享组另有一个提供者。24 批（含 8 批预热）共 1,050 次业务插件启动，
  6,300 条生命周期、唤醒及延迟任务记录的实例、配置与框架归属均正确。
  在 Paper 1.20.1、JDK 21、G1、无玩家、相同世界和已预热缓存下，100 个插件正反顺序各测一次，
  共享组从进程启动到服务端就绪平均 10.68 秒，独立组 24.55 秒；完整 GC 后整服堆均值分别为
  303.3 和 363.8 MiB。另采集存活对象直方图，修复前共享组有 110,600 个 `ReflexClass`，
  按需过滤后与独立组相同，均为 100 个。以上仅反映该启动场景，不代表线上长期负载。

### 运维手册（共享部署）

1. **部署一个提供者插件**（默认名 `TabooLib`），框架、Kotlin 和协程版本与所有消费者一致；
2. 共享消费者使用 `sharedTabooLib = true` 构建。无提供者且要内嵌所选模块时，改用 `bundleModules = true` 独立包；
3. 版本升级：**运行期不做版本校验，任何版本的消费者都放行**（TabooLib 默认向前兼容旧版 API）。
   但 Kotlin 重定位命名空间（`kotlin{版本}.*`）是运行期硬约束：提供者与消费者的 Kotlin/协程
   版本若不同，运行期仍可能 `NoClassDefFoundError`，发布前请对齐。特别注意：**框架模块的修复
   （如 ConfigLoader）必须重建提供者才生效**——探针命中时运行的是提供者内嵌的
   模块字节，消费者侧下载的同名模块永远不会被加载；
4. 无版本放行开关（`shared-compat` 已移除）；旧版 `env.properties` 里写着的该键会被忽略；
5. 重定位缓存在 `cache/taboolib/`：源构件同名覆盖更新会按内容指纹自动重建，
   不需要手动清理；怀疑污染时整目录删除即可（纯缓存）。

---

## 7. 构建与发布

```bash
./gradlew build                      # 全量构建
./gradlew :common-util:build         # 单模块
./gradlew :platform:platform-bukkit-impl:build
./gradlew publishToMavenLocal -Pversion=6.4.1-local  # 仅发布到本地 Maven
./gradlew :provider:publishToMavenLocal -Pversion=6.4.1 -PdevLocal  # 发布提供者 6.4.1-local
```

两仓独立定版。构建优先用 `-Pversion`，否则取当前提交的 `vX.Y.Z` 标签（允许预发布后缀，去掉 `v`）；没有精确标签时，按最近有效标签、提交距离和短哈希推导开发版，无有效标签则使用开发版默认值。框架各模块使用同一版本。

正式发布仅在推送有效版本标签时触发。工作流先测试并校验坐标，再发布 Maven 构件、创建对应的 GitHub Release。快照工作流只支持手动运行，必须显式填写完整版本，缺少版本或格式不正确时直接失败。快照的 Maven 坐标保持标准 `X.Y.Z-SNAPSHOT`，构件名称同时记录当前提交短哈希，便于定位具体构建。快照只发布到 `maven-snapshots` 并上传产物，不改 Release。共享提供者同步发布为 `top.wcpe.taboolib:provider:<version>`，正式版进入 release 仓库，`-SNAPSHOT` 版本进入 snapshots 仓库。

- JDK：构建用 JDK 21，产物 `jvmTarget = 1.8`
- 构建工具：Gradle `9.9.3`
- Kotlin 语言/运行时 `1.8.22`，构建插件 `1.9.24`（`languageVersion/apiVersion = 1.8` 保持元数据兼容），`-Xjvm-default=all`
- Shadow `9.6.1`（`com.gradleup.shadow`；提供者构建脚本显式声明 ASM `9.9`）；`org.tabooproject → taboolib.library` 重定位在 shadowJar 任务中完成
- 普通 `jar` 输出到 `build/plain-libs/`，供模块间依赖和单测使用。Maven 发布和 Provider 组装使用 `build/libs/` 下的 `shadowJar`。
- 服务端大包和旧版平台依赖优先从 TabooProject 解析。`bungeecord-chat` 的 1.17、1.20 优先走该仓库，1.21-R0.4 继续走 Maven Central。`velocity-api` 和 `velocity-brigadier` 优先走 PaperMC，Reflex 和 mc-testkit 优先走 WCPE。
- Kotlin、Shadow、mc-testkit 的插件标记只包含实现依赖。设置脚本按请求版本直接解析实现模块，升级时需核对插件标记中的实现坐标。子项目未指定版本时沿用根工程的插件。
- 根构建将 JitPack 限定到 `com.github.AfyerDev.AfyBroker`，将 Minecraft 仓库限定到 `com.mojang`。新增专用依赖时在根构建调整对应的 `content`，避免子项目重复声明未过滤的仓库。

**注意**：`maven.wcpe.top` / `repo.wcpe.top` 偶有不可达，会表现为构建卡在解析自定义 fork（如 `reflex:1.2.5-wcpe.1`）。遇到「编译卡死」先查仓库连通性，不要误判为编译慢。

---

## 8. 测试

- `./gradlew ciUnitTest` 按测试源目录自动选择项目，运行全部常规单测。
- `./gradlew test` 还会编译没有单测的模块，主分支、手动构建和发布前使用此任务。
- `./gradlew ciPrefetchServerJars ciUnitTest classes :provider:providerJar :module:incision:verifyNative --parallel --max-workers=6 --profile --info` 运行 PR 的构建任务。预取任务仅使用 Hytale 和 NMS 主模块各自的编译类路径，提前请求这两个模块的服务端大包。独立的 `classes` 保留全仓编译检查，耗时报告保存在 `build/reports/profile/`。
- 测试工作流通过 `-PciServerRanges=true` 开启分段预取，并通过 `-Dmaven.repo.local` 指向预先创建的临时目录。只预取清单中与编译坐标和分类器一致的构件。每个项目最多同时请求 6 段，每段 2 MiB。整包通过 SHA-256 校验后才放入临时 Maven 目录，Gradle 仍从原仓库解析 POM、核对摘要并管理缓存。
- 网络重试失败或仓库不支持分段时，仅该文件回退到 Gradle 普通下载。摘要错误会导致构建失败。升级依赖时核对文件大小、SHA-256 和 Gradle 中该文件的哈希目录名，更新 `.github/scripts/server_jars.json`。未匹配清单的新版本、离线构建及普通本地构建沿用原有解析流程。
- GitHub Actions 按清单指纹单独归档 Hytale、NMS v11604 和 v12104 mapped。通用 Gradle 缓存按目录名计算键，因此排除这三个 JAR 的哈希目录，保留同版本的 POM 和其他分类器。写入前和恢复后均验证完整性。清单缺件时跳过写入，避免生成部分缓存。测试工作流默认由主分支和同仓库 PR 写入，外部 PR 与发布流程只读。PR 专属缓存不能跨 PR 使用，主分支预热后可供其他分支和 PR 复用。
- 对比冷、热缓存时，手动触发测试并勾选 `prime_cache`，跳过两类缓存恢复并预热当前分支。等工作流成功后，在同一分支和提交上取消勾选再手动触发一次。两轮都执行完整的 `test`，核对缓存键、逐包耗时和 `FROM-CACHE` 任务数。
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
