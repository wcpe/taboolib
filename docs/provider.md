# 部署和升级共享 Provider

TabooLib Provider 是装在服务器里的共享运行时。同一台服务器上，多个业务插件可以共用它提供的框架类。业务插件仍有自己的名称、数据目录和生命周期。

## 先判断需要安装什么

拿到一个 Bukkit 插件后，先看作者的部署说明和 JAR 中的 `plugin.yml`。可以用压缩软件打开 JAR，或者运行 `unzip -p 业务插件.jar plugin.yml`。

| 业务插件形态 | 默认描述文件特征 | 服务器需要准备什么 |
| --- | --- | --- |
| 共享瘦包 | `depend` 中有 `TabooLib` | 同一服务器安装一份匹配的 Provider |
| 独立包 | 自带重定位后的框架和 `META-INF/taboolib/bundled.properties` | 可独立启动，仍需准备其他外部依赖 |
| 回退包 | 可见 `softdepend` 中的 `TabooLib`，自身带有引导代码 | 可自行加载框架，可能仍要在线下载模块 |

作者可以自定义依赖或插件名。仅凭文件名和 JAR 大小无法判断打包方式。对于已安装多个插件的服务器，移除 Provider 前先检查所有消费者的强依赖。

## 选择安装文件

**从 6.4.7 起，四个平台共用一份 [TabooLibProvider-6.4.7.jar](https://github.com/wcpe/taboolib/releases/download/v6.4.7/TabooLibProvider-6.4.7.jar)。** 把同一个 `TabooLibProvider-<版本>.jar` 复制到每个需要它的进程的 `plugins/` 目录。每个进程只保留一份 Provider，升级时先移走旧的 Bukkit 或 Velocity 包。独立应用使用 `App` 启动，无需安装插件。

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

1. 停服，备份现有插件和配置。将支持当前平台的 Provider 与业务插件一起放进该服务器的 `plugins/`，确保目录里只保留一份 Provider。
2. 首次启动允许访问依赖仓库，并确保服务端进程能写入工作目录，包括 `cache/taboolib/`。正式版 6.4.7 默认使用 `libraries/` 存放依赖，用 `assets/` 存放资源。
3. 在 Paper 或 Folia 控制台执行 `plugins`，确认 `TabooLib` 和业务插件已启用。Velocity 可用 `velocity plugins` 查看插件列表。BungeeCord 和 AfyBroker 需要确认提供者先于业务插件加载。
4. 验证至少一条业务操作，例如执行插件命令、打开菜单或读取配置。如果同服有多个共享插件，分别确认它们读取各自的数据目录，重启后数据仍在。

可用下列命令核对下载文件。将变量替换为实际文件名。

```bash
provider=TabooLibProvider-6.4.7.jar
sha256sum "$provider"
jar tf "$provider"
unzip -p "$provider" META-INF/taboolib/version.properties
unzip -p "$provider" META-INF/taboolib/env.properties
```

请将本地 SHA-256 与 [6.4.7 发布页](https://github.com/wcpe/taboolib/releases/tag/v6.4.7)中同名附件的摘要对照。其他版本和自行构建的文件可能有不同的摘要。

## 在开发机上复用依赖

包含用户级缓存功能的新版 Provider 会优先读取当前账号的 Maven 和 Gradle 缓存。命中的构件直接从原路径加载，缺失的依赖和重定位结果默认保存在 `~/.taboolib/`。同机同账号的新服无需复制 TabooLib 的依赖仓库。独立包和自托管回退包需更新内嵌引导器并重新打包。旧版提供者和服务端自身的依赖下载方式不受影响。

```bash
# 默认共享。也可以指定同机多个开发服共用的根目录
TABOOLIB_CACHE_ROOT="$HOME/dev-cache/taboolib" java -jar server.jar

# 单独给当前服切回原有实例目录，跳过构建工具缓存
TABOOLIB_CACHE_MODE=instance java -jar server.jar
```

启动服务端的进程需要继承构建工具的环境变量。Maven 仓库可用 `MAVEN_REPO_LOCAL` 或 `MAVEN_OPTS` 中的 `-Dmaven.repo.local` 指定。Gradle 用 `GRADLE_USER_HOME` 指定用户目录，`GRADLE_RO_DEP_CACHE` 指向含有 `modules-2` 的只读缓存目录。修改后重启服务端。

本地 Maven 发布的同坐标构件也会优先命中。仅对可信的构建账号使用共享模式。每个服保留自己的扫描、NMS 转译缓存和资源目录。配置优先级与目录说明见[用户级依赖缓存](ARCHITECTURE.md#421-用户级依赖缓存)。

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

分别打开 Provider 和消费者的 `META-INF/taboolib/version.properties`。6.4.7 的三个关键值如下。

```properties
taboolib=6.4.7
kotlin=2.3.21
kotlin-coroutines=1.8.1
```

6.4.7 与构建插件 3.0.2 使用版本化的共享包名，例如 `kotlin2321` 和 `kotlin2321x.coroutines181`。从 6.4.1 起，[共享框架入口](https://github.com/wcpe/taboolib/blob/v6.4.7/common/src/main/java/taboolib/common/SharedFrameworkCheck.java) 不再检查版本字符串。插件能够进入加载流程并不能证明运行库兼容。

### 迁移到固定包名

新版 Provider 和共享瘦包的版本文件均带有 `kotlin-relocation=shared`，实际引用为 `taboolib.kotlin.*` 和 `taboolib.kotlinx.coroutines.*`。提供者只按自身配置加载一套运行库，消费者的 Kotlin 和协程版本用于标明编译基线。

1. **首次迁移必须成套替换。** 备份当前 Provider 和消费者，用支持固定包名的 Gradle 插件重建所有使用版本化运行库的共享消费者。停服后一起替换并重启。若新旧包名混用，可能在首次执行代码时才因缺少 `kotlin2321.jvm.internal.Intrinsics` 等类失败。仅改描述文件无法改写字节码。
2. **后续升级可以先只换 Provider。** 已采用固定包名的消费者在所用框架 API、Kotlin 和协程保持二进制兼容时可使用原 JAR。需验证实际使用的挂起函数、回调和跨插件接口。固定包名无法补回删除的方法，也不能保证向旧运行库降级。
3. 若需回退到版本化规则，同时恢复原提供者和原消费者。勿追加多版运行库，勿用 `skipKotlinRelocate` 切换到原始 Kotlin 包名。

独立包可以选择不同的协程版本。`bundleModules = true` 只负责内嵌框架模块。保留默认下载与重定位设置时，插件会分别检查标准库和协程，即使已能访问同版标准库，也会自行加载缺少的协程并重定位到自己的目标包名。旧独立包需要更新并重新打包自身的引导模块才能获得此修复。

升级前按[变更记录](../CHANGELOG.md)确认目标版本及平台。在测试服上替换旧 Provider，完整重启并验收每个消费者。出现缺类或缺方法时，先恢复上一组验证通过的 Provider 和业务插件，再按[接入示例](getting-started.md)统一版本并重新编译。运行中替换 JAR 或热重载无法可靠地替换已加载的共享类。

## 插件作者如何选择打包模式

[Gradle 插件 3.0.2](https://github.com/wcpe/taboolib-gradle-plugin/blob/v3.0.2/src/main/groovy/io/izzel/taboolib/gradle/Env.groovy) 在 `taboolib { env { … } }` 中提供以下选择。

| 配置 | 打包结果 |
| --- | --- |
| 默认配置，或仅设置 `sharedTabooLib = true` | 生成瘦包，保留 `taboolib.*` 引用并自动声明对 `TabooLib` 的强依赖 |
| `sharedTabooLib = false` 且 `bundleModules = true` | 内嵌所选框架模块并重定位，适合不能部署前置插件的服务器 |
| 仅设置 `sharedTabooLib = false` | 自带核心引导，其他模块可在运行时下载 |
| 在共享模式下设置 `sharedTabooLibFallback = true` | 生成带引导代码的回退包。Paper 优先加载插件自身的类，不能据此保证多个插件共用框架 |

显式同时开启 `sharedTabooLib` 和 `bundleModules` 会导致构建失败。迁移到独立包时还要移除手工声明的 `TabooLib` 强依赖。共享模式保持 `enableIsolatedClassloader = false`。

共享瘦包仍须用 `install(...)` 声明使用的模块。框架会根据消费者的 `env.properties` 中的 `module` 清单补齐缺少的模块。通用版的 `bundled-modules` 登记公共模块，`bundled-modules.BUKKIT` 和 `bundled-modules.VELOCITY` 分别列出该平台启动时加载的补充模块。Provider 附带 `kether.yml` 和 `datasource.yml` 两份默认资源，使用数据库功能仍需声明相应模块。首次启动还可能下载 Kotlin、协程和第三方库。

### BungeeCord 和 AfyBroker 消费者迁移

构建共享瘦包时选择 `install(Basic, BungeeCord)` 或 `install(Basic, AfyBroker)`。请使用 [Gradle 插件 3.0.2](https://github.com/wcpe/taboolib-gradle-plugin/releases/tag/v3.0.2) 或后续兼容版本重新打包。检查业务 JAR 自己的描述文件和类，BungeeCord 入口以 `__TabooLibBungeeMain` 结尾，AfyBroker 入口以 `__TabooLibAfyBrokerMain` 结尾。入口类必须由业务插件自己的加载器定义，才能认领独立上下文和读取自身资源。

[Gradle 插件 3.0.1](https://github.com/wcpe/taboolib-gradle-plugin/releases/tag/v3.0.1) 只为 Bukkit 和 Velocity 自动生成独立共享入口。使用 3.0.1 时，可以设置 `taboolib { version { skipPlatformFile = true } }` 并自行提供描述文件和无参入口子类。BungeeCord 继承 `taboolib.platform.BungeePlugin`，AfyBroker 继承 `taboolib.platform.AfyBrokerPlugin`。将 `main` 指向自己的子类，配置表中的强依赖。

## 获取构建产物

自动化测试服可以从 [WCPE 框架仓库](https://maven.wcpe.top/repository/maven-tabooproject-release/) 解析 `top.wcpe.taboolib:provider:6.4.7`，作为单独插件安装。要本地验证通用版，请在支持通用版的源码根目录使用 JDK 21 和 Gradle Wrapper。原先调用 `:provider:providerVelocityJar` 的脚本改用 `:provider:providerJar`。

```bash
./gradlew :provider:providerJar :provider:test
python3 provider/verify_artifacts.py
```

构建输出为 `provider/build/libs/TabooLibProvider-<版本>.jar`。目录内存在多个版本时，给校验脚本传入目标版本。模块清单及打包逻辑见 [Provider 构建脚本](https://github.com/wcpe/taboolib/blob/main/provider/build.gradle.kts)。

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
