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

## 按平台选择文件

| 运行位置 | 可下载的正式附件 | 识别方法 |
| --- | --- | --- |
| Bukkit、Paper 或 Folia 后端 | [TabooLibProvider-6.4.3.jar](https://github.com/wcpe/taboolib/releases/download/v6.4.3/TabooLibProvider-6.4.3.jar) | `plugin.yml` 中的插件名为 `TabooLib` |
| Velocity 代理 | [TabooLibProvider-Velocity-6.4.2.jar](https://github.com/wcpe/taboolib/releases/download/v6.4.2/TabooLibProvider-Velocity-6.4.2.jar) | `velocity-plugin.json` 中的插件 ID 为 `taboolib` |

[v6.4.3 发布页](https://github.com/wcpe/taboolib/releases/tag/v6.4.3) 只附带 Bukkit 版。上表中的 Velocity 附件来自 [v6.4.2](https://github.com/wcpe/taboolib/releases/tag/v6.4.2)，适用于明确兼容该版本的消费者。若业务插件要求 Velocity 版 6.4.3，可按下文从对应标签构建。

当前构建按平台分别组装和校验两份 JAR。提供双端构件的版本可通过 Maven 坐标 `top.wcpe.taboolib:provider:<版本>`（Bukkit）和 `top.wcpe.taboolib:provider:<版本>:velocity`（Velocity）获取。

代理和后端是不同的进程。给代理安装 Provider 后，需要它的每台后端仍要分别安装。两种平台的 JAR 不要混放。

## 安装与验收

1. 停服，备份现有插件和配置。将正确平台的 Provider 与业务插件一起放进该服务器的 `plugins/`，确保目录里只保留一份对应平台的 Provider。
2. 首次启动允许访问依赖仓库，并确保服务端进程能写入工作目录。正式 Provider 默认使用 `libraries/` 存放依赖，用 `assets/` 存放资源。
3. 在 Paper 或 Folia 控制台执行 `plugins`，确认 `TabooLib` 和业务插件已启用。Velocity 可用 `velocity plugins` 查看插件列表。
4. 验证至少一条业务操作，例如执行插件命令、打开菜单或读取配置。如果同服有多个共享插件，分别确认它们读取各自的数据目录，重启后数据仍在。

可用 JDK 的 `jar` 或压缩软件查看文件内容。下列命令在下载目录执行，适用于 Bukkit 版 6.4.3。

```bash
sha256sum TabooLibProvider-6.4.3.jar
unzip -p TabooLibProvider-6.4.3.jar plugin.yml
unzip -p TabooLibProvider-6.4.3.jar META-INF/taboolib/version.properties
unzip -p TabooLibProvider-6.4.3.jar META-INF/taboolib/env.properties
```

GitHub 发布的该附件 SHA-256 为 `f4a7ce4d1983e3330b3f5aa355070849627eeb81dab123c4daec037a9c87e5e8`。该值只适用于这一份下载文件。自行构建的 JAR 可能因打包环境而有不同的摘要。

## 升级时核对哪些版本

分别打开 Provider 和消费者的 `META-INF/taboolib/version.properties`。Bukkit 版 6.4.3 的三个关键值如下。

```properties
taboolib=6.4.3
kotlin=2.3.21
kotlin-coroutines=1.8.1
```

从 6.4.1 起，[共享框架入口](https://github.com/wcpe/taboolib/blob/v6.4.3/common/src/main/java/taboolib/common/SharedFrameworkCheck.java) 取消了版本字符串校验。旧消费者能够进入加载流程，实际兼容性仍取决于使用的类、方法和重定位包名。Kotlin 和协程版本会进入包名。例如上述版本对应 `kotlin2321` 和 `kotlin2321x.coroutines181`。

升级前按[变更记录](../CHANGELOG.md)确认目标版本及平台。在测试服上替换旧 Provider，完整重启并验收每个消费者。出现缺类或缺方法时，先恢复上一组验证通过的 Provider 和业务插件，再按[接入示例](getting-started.md)统一版本并重新编译。运行中替换 JAR 或热重载无法可靠地替换已加载的共享类。

## 插件作者如何选择打包模式

[Gradle 插件 3.0.0](https://github.com/wcpe/taboolib-gradle-plugin/blob/v3.0.0/src/main/groovy/io/izzel/taboolib/gradle/Env.groovy) 在 `taboolib { env { … } }` 中提供以下选择。

| 配置 | 打包结果 |
| --- | --- |
| 默认配置，或仅设置 `sharedTabooLib = true` | 生成瘦包，保留 `taboolib.*` 引用并自动声明对 `TabooLib` 的强依赖 |
| `sharedTabooLib = false` 且 `bundleModules = true` | 内嵌所选框架模块并重定位，适合不能部署前置插件的服务器 |
| 仅设置 `sharedTabooLib = false` | 自带核心引导，其他模块可在运行时下载 |
| 在共享模式下设置 `sharedTabooLibFallback = true` | 生成带引导代码的回退包。Paper 优先加载插件自身的类，不能据此保证多个插件共用框架 |

显式同时开启 `sharedTabooLib` 和 `bundleModules` 会导致构建失败。迁移到独立包时还要移除手工声明的 `TabooLib` 强依赖。共享模式保持 `enableIsolatedClassloader = false`。

共享瘦包仍须用 `install(...)` 声明使用的模块。框架会根据消费者的 `env.properties` 中的 `module` 清单补齐缺少的模块。Provider 自带模块可查其 `bundled-modules` 字段。Bukkit 版 6.4.3 已带 `kether.yml` 和 `datasource.yml` 两份默认资源，使用数据库功能仍需声明相应模块。首次启动还可能下载 Kotlin、协程和第三方库。

## 获取构建产物

自动化测试服可以从 [WCPE 框架仓库](https://maven.wcpe.top/repository/maven-tabooproject-release/) 解析 `top.wcpe.taboolib:provider:6.4.3`。把该 JAR 作为单独插件放进后端的 `plugins/`，避免将它打入业务插件。这个 Maven 坐标发布的是 Bukkit 版。

如果需要自行构建，下面的命令会将 6.4.3 源码检出到新目录。使用 JDK 21 和仓库自带的 Gradle Wrapper。

```bash
git clone --branch v6.4.3 --depth 1 https://github.com/wcpe/taboolib.git taboolib-6.4.3
cd taboolib-6.4.3
./gradlew :provider:providerJar :provider:providerVelocityJar
```

在 `provider/build/libs/` 中按平台选择 `TabooLibProvider-6.4.3.jar` 或 `TabooLibProvider-Velocity-6.4.3.jar`。模块清单及打包逻辑见 [Provider 构建脚本](https://github.com/wcpe/taboolib/blob/v6.4.3/provider/build.gradle.kts)。

## 排错顺序

| 现象 | 核对和处理 |
| --- | --- |
| Velocity 已显示启用，但读取配置时报错 | 检查插件自己的数据目录。旧版提供者可能留下零字节配置或把语言文件写到提供者目录。升级后先备份，移走空配置并重启，确认生成的文件属于各自的插件。 |
| Velocity 报缺少 `taboolib.platform.VelocityPlugin` | 确认代理已加载 Velocity 版 Provider。使用自定义 `velocity-plugin.json` 时，共享消费者必须显式声明 `taboolib` 为必需依赖，且入口类由消费者自身提供。 |
| Folia 报入口未继承 `JavaPlugin` | 检查 `plugin.yml` 的 `main` 是否指向本 JAR 内继承 `taboolib.platform.BukkitPlugin` 的引导类，避免与业务类重名。 |
| Bukkit 报缺少依赖 `TabooLib` | 检查本进程的 `plugins/` 中是否有 Bukkit 版 Provider。若已安装，先处理 Provider 自身最早的启动错误。 |
| 多个插件重复声明同名入口 | 检查有无重复 Provider，核对消费者的 `plugin.yml` 是否指向各自生成的启动类。 |
| `NoClassDefFoundError` 指向 `kotlin…` 或协程类 | 对照双方版本文件，检查启动期下载是否成功，按 Provider 的 Kotlin 和协程版本重建消费者。 |
| 缺少 `taboolib.*` 类或出现 `NoSuchMethodError` | 检查业务插件声明的模块、Provider 版本和实际下载结果。若消费者使用了新版 API，升级运行时或重编译消费者。 |
| 提示共享模块补全失败 | 核对消费者的模块清单、仓库连通性、依赖目录写权限和隔离加载器设置。 |
| 找不到 `kether.yml` 或 `datasource.yml` | 升级到 Bukkit 版 6.4.3，核对 JAR 根目录的资源，再检查消费者是否覆盖同名配置。保留已有业务数据。 |

提交问题时附上平台版本、Java 版本、两份版本元数据、启用顺序和最早的完整异常。先移除密码、令牌和连接串。涉及安全问题请按[安全政策](../SECURITY.md)反馈。
