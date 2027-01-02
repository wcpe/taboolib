# 部署和升级共享 Provider

TabooLib Provider 是装在服务器里的共享运行时。同一台服务器上，多个业务插件可以共用它提供的框架类。业务插件仍有自己的名称、数据目录和生命周期。

维护旧项目时，先查[版本组合与升级](compatibility.md)中的实测范围和迁移边界。

## 先判断需要安装什么

拿到一个 Bukkit 插件后，先看作者的部署说明和 JAR 中的 `plugin.yml`。可以用压缩软件打开 JAR，或者运行 `unzip -p 业务插件.jar plugin.yml`。

| 业务插件形态 | 默认描述文件特征 | 服务器需要准备什么 |
| --- | --- | --- |
| 共享瘦包 | `depend` 中有 `TabooLib` | 同一服务器安装一份匹配的 Provider |
| 独立内嵌包 | 自带重定位后的框架和 `META-INF/taboolib/bundled.properties` | 无需 Provider，首次启动仍可能下载 Kotlin、协程和第三方库 |
| 独立按需包 | 自带框架引导代码，`env.properties` 的 `module` 列出运行时模块 | 无需 Provider，首次启动需要能取得所列模块 |
| 回退包 | 可见 `softdepend` 中的 `TabooLib`，自身带有引导代码 | 可自行加载框架，可能仍要在线下载模块 |

作者可以自定义依赖或插件名。仅凭文件名和 JAR 大小无法判断打包方式。对于已安装多个插件的服务器，移除 Provider 前先检查所有消费者的强依赖。

## 选择安装文件

**下载 [TabooLibProvider-6.5.1.jar](https://github.com/wcpe/taboolib/releases/download/v6.5.1/TabooLibProvider-6.5.1.jar)。** 从 6.4.7 起，下表四个平台共用同一份 JAR。每个需要共享运行时的进程都要在自己的 `plugins/` 目录安装一份。独立应用使用 `App` 启动，无需安装插件。

从 6.4.x 或更早版本升级时，请先阅读[固定包名迁移步骤](#迁移到固定包名)，确认所有共享插件都已重新打包。从 6.5.0 升级时，可先在测试服验证原有共享插件与新 Provider 的兼容性。

| 运行位置 | 宿主读取的描述文件 | 共享瘦包的依赖 | Gradle 模块 |
| --- | --- | --- | --- |
| Bukkit、Paper、Folia | `plugin.yml` | `depend: [TabooLib]` | `Bukkit` |
| BungeeCord | `bungee.yml` | `depends: [TabooLib]` | `BungeeCord` |
| Velocity | `velocity-plugin.json` | 必需依赖 ID `taboolib` | `Velocity` |
| AfyBroker | `broker.yml` | `depends: [TabooLib]` | `AfyBroker` |

可以用压缩软件确认文件内有表中的四个描述文件。通用版的 Maven 坐标为 `top.wcpe.taboolib:provider:<版本>`。从分包版升级的 Velocity 部署脚本需要移除 `:velocity` 分类器和文件名中的 `-Velocity`。业务插件仍需适配目标平台。

### 正式版 6.4.5 和 6.4.6 仍按平台分发

[6.4.5](https://github.com/wcpe/taboolib/releases/tag/v6.4.5) 和 [6.4.6](https://github.com/wcpe/taboolib/releases/tag/v6.4.6) 均有两份附件。以 6.4.6 为例，Bukkit、Paper、Folia 下载 [TabooLibProvider-6.4.6.jar](https://github.com/wcpe/taboolib/releases/download/v6.4.6/TabooLibProvider-6.4.6.jar)，Velocity 下载 [TabooLibProvider-Velocity-6.4.6.jar](https://github.com/wcpe/taboolib/releases/download/v6.4.6/TabooLibProvider-Velocity-6.4.6.jar)。对应 Maven 坐标分别是 `top.wcpe.taboolib:provider:6.4.6` 和 `top.wcpe.taboolib:provider:6.4.6:velocity`。这两份附件都不支持 BungeeCord 或 AfyBroker。

## 安装与验收

> **先确认版本。** 本页安装步骤针对 6.5.1 正式版。主线的 `/taboolib` 诊断、运行时依赖来源策略和取消框架自动统计尚未正式发布。共享瘦包随 Provider 升级引导逻辑，独立包要更新自身引导并重新打包。有关服主开关和旧统计接口的迁移，见[统计说明](minecraft-tools.md#metricsbstats-自定义图表)。

1. 停服，备份现有插件和配置。移走旧的 Provider，包括旧版 Bukkit 或 Velocity 分包。将新 Provider 与业务插件放进该服务器的 `plugins/`，确保目录里只保留一份 Provider。
2. 首次启动允许访问依赖仓库。6.5.1 默认使用运行账号的 `~/.taboolib/` 缓存依赖和重定位结果。确保每个实例仍可写入自己的 `cache/taboolib/` 和 `assets/`。
3. 在 Paper 或 Folia 控制台执行 `plugins`，确认 `TabooLib` 和业务插件已启用。Velocity 可用 `velocity plugins` 查看插件列表。BungeeCord 和 AfyBroker 需要确认提供者先于业务插件加载。
4. 验证至少一条业务操作，例如执行插件命令、打开菜单或读取配置。如果同服有多个共享插件，分别确认它们读取各自的数据目录，重启后数据仍在。

可用下列命令核对下载文件。将变量替换为实际文件名。

```bash
provider=TabooLibProvider-6.5.1.jar
sha256sum "$provider"
jar tf "$provider"
unzip -p "$provider" META-INF/taboolib/version.properties
unzip -p "$provider" META-INF/taboolib/env.properties
```

请将本地 SHA-256 与 [6.5.1 发布页](https://github.com/wcpe/taboolib/releases/tag/v6.5.1)中同名附件的摘要对照。其他版本和自行构建的文件可能有不同的摘要。

## 在开发机上复用依赖

6.5.1 默认在同一系统账号下共享磁盘缓存。解析固定版本时，先查 Maven 本地仓库，再查 Gradle 缓存和实例已预热的 `libraries/`。框架直接读取命中的文件，不会向这些来源写入。缺失依赖下载到 `~/.taboolib/repository/`，重定位结果保存在 `~/.taboolib/relocated/v1/`。快照仍由相应解析器处理。

磁盘缓存和插件打包模式分别配置。共享瘦包使用 Provider 的引导器。独立包和自行引导的回退包要使用新缓存功能，需要更新引导器并重新打包。

```bash
# 默认共享。也可以指定同机多个开发服共用的根目录
TABOOLIB_CACHE_ROOT="$HOME/dev-cache/taboolib" java -jar server.jar

# 单独给当前服切回原有实例目录，跳过构建工具缓存
TABOOLIB_CACHE_MODE=instance java -jar server.jar
```

启动服务端的进程需要继承构建工具的环境变量。Maven 仓库可用 `MAVEN_REPO_LOCAL` 或 `MAVEN_OPTS` 中的 `-Dmaven.repo.local` 指定。Gradle 用 `GRADLE_USER_HOME` 指定用户目录，`GRADLE_RO_DEP_CACHE` 指向含有 `modules-2` 的只读缓存目录。修改后重启服务端。

本地 Maven 发布的同坐标构件也会优先命中。只在互相信任的实例间共享缓存。若需要隔离构建账号的依赖，设置 `TABOOLIB_CACHE_MODE=instance` 并重启，框架将跳过 Maven 和 Gradle 缓存，恢复使用实例自己的 `libraries/`。用户级缓存目录不可写时会自动回退。旧配置已指定非默认 `file-libs` 时也沿用实例目录，除非显式选择 `shared`。配置优先级与目录说明见[用户级依赖缓存](ARCHITECTURE.md#421-用户级依赖缓存)。

### 查看启动时的缓存命中

服务端在引导上下文完成 `ACTIVE` 阶段后输出一次统计，不需要开启调试模式。共享消费者使用同一份汇总。独立应用在 `ENABLE` 阶段结束后输出。以下示例来自已有重定位缓存的开发服。

```text
依赖缓存统计（共享模式，单位 JAR） Maven 命中 2，Gradle 命中 15，共享重定位命中 17，远程下载 0
```

- Maven 和 Gradle 分别统计启动时从对应仓库选取并成功加入类路径的原始 JAR。只探测候选、重复加载、POM 和校验文件均不增加数量。
- 共享重定位命中按实际复用的目标 JAR 去重。本次启动新生成的文件、Provider 内嵌补充包不计入。原始依赖和重定位缓存可以同时命中，四项不能相加作为总依赖数。
- 远程下载统计启动期间通过 HTTP 或 HTTPS 成功取得的不同 JAR，不代表网络请求数。实例目录和 TabooLib 自管仓库已有的原始 JAR 不计入 Maven、Gradle 或远程下载。
- 汇总仅含模式和数量。进入运行期后再加载的依赖不会改变这次启动统计。

## 升级时核对哪些版本

分别打开 Provider 和共享消费者的 `META-INF/taboolib/version.properties`。Provider 6.5.1 和使用默认共享配置为此版本构建的瘦包应包含以下四项。

```properties
taboolib=6.5.1
kotlin=2.3.21
kotlin-coroutines=1.8.1
kotlin-relocation=shared
```

提供者和消费者的 `taboolib` 版本号可以不同。[共享框架入口](https://github.com/wcpe/taboolib/blob/v6.5.1/common/src/main/java/taboolib/common/SharedFrameworkCheck.java)不会按版本字符串拦截插件。实际兼容性取决于业务插件引用的框架 API、运行库及包名，启动成功后还要验证具体业务操作。

### 迁移到固定包名

先确认实际部署的文件。以下规则适用于启用默认 Kotlin 重定位的包。若改过打包规则，请同时检查类引用，不能只看文件名或 `skip-taboolib-relocate`。

| 已部署的包 | Kotlin 与协程的目标包 | 升级时要做什么 |
|---|---|---|
| 6.5.0 起配套的 Provider 与共享瘦包 | 标记为 `kotlin-relocation=shared`，固定使用 `taboolib.kotlin` 和 `taboolib.kotlinx.coroutines` | 对照声明版本和真实 API 调用，按下方步骤升级 |
| 6.4.x 等历史共享包 | 使用版本化包名 | 首次迁移时重打全部旧共享包 |
| 独立内嵌、独立按需加载、历史回退包 | 仍按版本生成包名，例如 Kotlin 2.3.21 和协程 1.8.1 对应 `kotlin2321`、`kotlin2321x.coroutines181` | 自带引导的插件需单独重建。回退包的软依赖不能保证使用 Provider |

从 [6.5.0](https://github.com/wcpe/taboolib/releases/tag/v6.5.0) 起，Provider 和配套共享瘦包使用固定包名 `taboolib.kotlin.*` 和 `taboolib.kotlinx.coroutines.*`。提供者按自身配置加载一套运行库，消费者的 Kotlin 和协程版本标明编译基线。

1. **首次迁移必须成套替换。** 6.4.7 与构建插件 3.0.2 使用 `kotlin2321`、`kotlin2321x.coroutines181` 等版本化包名。请用 [Gradle 插件 3.2.0](https://github.com/wcpe/taboolib-gradle-plugin/releases/tag/v3.2.0) 或已支持固定包名的 3.1.0 重建所有仍引用旧包名的共享插件，停服后与新 Provider 一起替换并重启。只改描述文件无法改写字节码，混用新旧包名可能在首次执行命令时才报缺少 `kotlin2321.jvm.internal.Intrinsics`。
2. **从 6.5.0 升级到 6.5.1。** 已采用固定包名的消费者，在所用框架 API、Kotlin 和协程保持二进制兼容时，可先只换 Provider。请在测试服验证实际使用的挂起函数、回调和跨插件接口。依赖新版 API 的消费者仍需匹配的 Provider。
3. **回退时恢复整套备份。** 停服后同时恢复上次验证通过的提供者和消费者，再完整重启。勿追加多版运行库，勿用 `skipKotlinRelocate` 切换到原始 Kotlin 包名。

独立包可以选择不同的协程版本。`packaging(EMBEDDED)`（旧写法 `bundleModules = true`）只负责内嵌框架模块。保留默认下载与重定位设置时，插件会分别检查标准库和协程，即使已能访问同版标准库，也会自行加载缺少的协程并重定位到自己的目标包名。旧独立包需要更新并重新打包自身的引导模块才能获得此修复。

升级前按[变更记录](../CHANGELOG.md)确认目标版本及平台。出现缺类或缺方法时，先回退，再按[接入示例](getting-started.md)统一版本并重新编译。运行中替换 JAR 或热重载无法可靠地替换已加载的共享类。

## 插件作者如何选择打包模式

[构建插件 3.2.0](https://github.com/wcpe/taboolib-gradle-plugin/releases/tag/v3.2.0) 在项目的 `taboolib` 块中使用 `packaging`。Kotlin DSL 导入 `io.izzel.taboolib.gradle.PackagingMode.*` 后，可以直接使用表中的枚举值。

| 3.2.0 写法 | 旧版 `env` 配置 | 部署方式 |
| --- | --- | --- |
| 默认或 `packaging(SHARED)` | `sharedTabooLib = true` | 共享主包依赖 Provider，保留 `taboolib.*` 引用 |
| `packaging(EMBEDDED)` | 仅设 `bundleModules = true` | 主包内嵌并重定位所选框架模块，无需安装 Provider |
| `packaging(ON_DEMAND)` | 仅设 `sharedTabooLib = false` | 主包自带引导，其他框架模块可在运行期下载 |
| `packaging(SHARED, EMBEDDED)` | 无对应组合 | 一次生成共享主包和独立内嵌包。默认带 `-embedded.jar` 后缀的文件为内嵌版 |
| 保留历史回退写法 | 共享模式下设 `sharedTabooLibFallback = true` | 软依赖提供者并自带引导，不能保证跨插件共享 |

**每台服务器只部署一份业务插件。** 切换时停服，移走旧业务包，安装目标包后完整重启。若其他插件还依赖 Provider，应保留 Provider。文件名可能被自定义，请以实际描述和[包内标记](gradle-dsl.md#一次构建两个包)为准。

双包是两个独立文件。同一文件显式开启 `sharedTabooLib` 和 `bundleModules` 仍会报错。改用双包时移除手写的提供者依赖和旧开关，由构建插件只为共享版声明前置。共享模式保持 `runtime.isolatedClassLoader = false`。

共享瘦包仍须用 `install(...)` 声明使用的模块。框架会根据消费者的 `env.properties` 中的 `module` 清单补齐缺少的模块。通用版的 `bundled-modules` 登记公共模块，`bundled-modules.BUKKIT` 和 `bundled-modules.VELOCITY` 分别列出该平台启动时加载的补充模块。Provider 附带 `kether.yml` 和 `datasource.yml` 两份默认资源，使用数据库功能仍需声明相应模块。首次启动还可能下载 Kotlin、协程和第三方库。

### BungeeCord 和 AfyBroker 消费者迁移

构建共享瘦包时选择 `install(Basic, BungeeCord)` 或 `install(Basic, AfyBroker)`。请使用 [Gradle 插件 3.1.0](https://github.com/wcpe/taboolib-gradle-plugin/releases/tag/v3.1.0) 或后续兼容版本重新打包。检查业务 JAR 自己的描述文件和类，BungeeCord 入口以 `__TabooLibBungeeMain` 结尾，AfyBroker 入口以 `__TabooLibAfyBrokerMain` 结尾。入口类必须由业务插件自己的加载器定义，才能认领独立上下文和读取自身资源。

历史版本 [Gradle 插件 3.0.1](https://github.com/wcpe/taboolib-gradle-plugin/releases/tag/v3.0.1) 只为 Bukkit 和 Velocity 自动生成独立共享入口。曾为 BungeeCord 或 AfyBroker 手写入口的项目，升级时还要检查 `skipPlatformFile` 和自定义描述文件，确保 `main` 指向本插件的入口类并声明表中的强依赖。

## 获取构建产物

自动化测试服可以从 [WCPE 框架仓库](https://maven.wcpe.top/repository/maven-tabooproject-release/) 解析 `top.wcpe.taboolib:provider:6.5.1`，作为单独插件安装。要本地验证通用版，请在支持通用版的源码根目录使用 JDK 21 和 Gradle Wrapper。原先调用 `:provider:providerVelocityJar` 的脚本改用 `:provider:providerJar`。

```bash
./gradlew :provider:check
```

构建输出为 `provider/build/libs/TabooLibProvider-<版本>.jar`。校验直接使用本次 `providerJar` 输出，目录中的其他版本不参与测试。模块清单及打包逻辑见 [Provider 构建脚本](https://github.com/wcpe/taboolib/blob/main/provider/build.gradle.kts)。

## 排错顺序

| 现象 | 核对和处理 |
| --- | --- |
| Velocity 已显示启用，但读取配置时报错 | 检查插件自己的数据目录。旧版提供者可能留下零字节配置或把语言文件写到提供者目录。升级后先备份，移走空配置并重启，确认生成的文件属于各自的插件。 |
| Velocity 报缺少 `taboolib.platform.VelocityPlugin` | 确认 Provider 内含 `velocity-plugin.json` 并已在代理上启用。使用自定义 `velocity-plugin.json` 时，共享消费者必须显式声明 `taboolib` 为必需依赖，且入口类由消费者自身提供。 |
| BungeeCord 或 AfyBroker 的资源串到 Provider 目录 | 确认业务包的 `main` 指向本包定义的入口子类，重新打包旧的共享瘦包。 |
| Folia 报入口未继承 `JavaPlugin` | 检查 `plugin.yml` 的 `main` 是否指向本 JAR 内继承 `taboolib.platform.BukkitPlugin` 的引导类，避免与业务类重名。 |
| Bukkit 报缺少依赖 `TabooLib` | 检查本进程的 `plugins/` 中是否有包含 `plugin.yml` 的 Provider。若已安装，先处理 Provider 自身最早的启动错误。 |
| 多个插件重复声明同名入口 | 检查有无重复 Provider，核对消费者的 `plugin.yml` 是否指向各自生成的启动类。 |
| `NoClassDefFoundError` 指向 Kotlin 或协程类 | 检查提供者和共享包是否都采用固定包名，确认启动期依赖已加载。首次迁移时重新打包旧共享消费者。 |
| 缺少 `taboolib.*` 类或出现 `NoSuchMethodError` | 检查业务插件声明的模块、Provider 版本和实际下载结果。若消费者使用了新版 API，升级运行时或重编译消费者。 |
| 提示共享模块补全失败 | 核对消费者的模块清单、仓库连通性、依赖目录写权限和隔离加载器设置。 |
| 找不到 `kether.yml` 或 `datasource.yml` | 核对 JAR 根目录的资源，再检查消费者是否覆盖同名配置。保留已有业务数据。 |

提交问题时附上平台版本、Java 版本、两份版本元数据、启用顺序和最早的完整异常。先移除密码、令牌和连接串。涉及安全问题请按[安全政策](../SECURITY.md)反馈。
