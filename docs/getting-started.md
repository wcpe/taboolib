# 开发第一个 Bukkit 插件

想先跑起来？可以[用生成器创建插件](starter.md)，直接下载带示例命令和测试的工程。本文从空项目开始，和站点生成器使用同一组经过四种工程构建及实服验证的版本。部署已下载的工程时，以工程里指定的 Provider 版本为准。

这个示例会生成 `Greeting-1.0.0.jar`。把它与 TabooLib Provider 一起装到 Paper 测试服，启动时可以看到业务插件自己的问候消息。只负责装服的读者可以直接阅读 [Provider 部署指南](provider.md)。

## 选择版本

准备 JDK 21 和带 Gradle Wrapper 的空项目。若从空目录开始，可从 [6.5.1 源码](https://github.com/wcpe/taboolib/tree/v6.5.1) 复制 `gradlew`、`gradlew.bat` 和 `gradle/wrapper/` 整个目录，保留原来的相对路径，使用 Gradle 9.9.3。以下配置全部写在**业务插件工程**里。

| 配置项 | 示例值 | 作用 |
| --- | --- | --- |
| `id("top.wcpe.taboolib")` | [3.2.0](https://github.com/wcpe/taboolib-gradle-plugin/releases/tag/v3.2.0) | 构建时安装模块、生成插件描述、处理重定位 |
| `frameworkVersion` | [6.5.1](https://github.com/wcpe/taboolib/releases/tag/v6.5.1) | 业务代码编译使用的框架模块版本，与示例服务器的 Provider 对齐 |
| `kotlin("jvm")` | `2.3.21` | 业务插件编译器版本，与 Provider 的 Kotlin 运行库对齐 |
| `coroutinesVersion` | `1.8.1` | 与 Provider 的协程版本对齐，也是构建插件 3.2.0 在共享模式下的默认值 |
| 项目的 `version` | `1.0.0` | 你自己的插件版本，可独立升级 |

从 6.5.0 起，Provider 和共享插件使用固定包名 `taboolib.kotlin` 与 `taboolib.kotlinx.coroutines`。如果旧共享包仍引用 `kotlin2321` 等版本化包名，请按[迁移说明](provider.md#迁移到固定包名)重新构建，并与 Provider 一起替换。新项目直接使用下方配置。

独立内嵌、独立按需加载和历史回退包默认使用版本化包名。共享瘦包使用固定包名时，版本仍影响可调用的 API。升级前核对[打包模式与迁移步骤](provider.md#迁移到固定包名)。

## 配置构建

先把 WCPE 插件仓库放进 `settings.gradle.kts` 的 `pluginManagement`。如果项目已经有这个块，把仓库合入原有配置。

```kotlin
pluginManagement {
    repositories {
        maven("https://maven.wcpe.top/repository/maven-releases/") {
            content {
                includeGroup("top.wcpe.taboolib")
                includeGroup("top.wcpe.taboolib.settings")
            }
        }
        gradlePluginPortal()
        mavenCentral()
    }
}

rootProject.name = "Greeting"
```

第二个分组供可选的[设置插件](gradle-projects.md)使用。单模块项目只需在 `build.gradle.kts` 中应用项目插件。这里的 `3.2.0` 是构建插件版本，`6.5.1` 是框架版本。

```kotlin
import io.izzel.taboolib.gradle.*
import io.izzel.taboolib.gradle.PackagingMode.*

plugins {
    kotlin("jvm") version "2.3.21"
    id("top.wcpe.taboolib") version "3.2.0"
}

group = "dev.example.greeting"
version = "1.0.0"

repositories {
    exclusiveContent {
        forRepository { maven("https://maven.wcpe.top/repository/maven-tabooproject-release/") }
        filter { includeGroup("top.wcpe.taboolib") }
    }
    mavenCentral()
    maven("https://libraries.minecraft.net/") {
        content { includeGroup("com.mojang") }
    }
}

kotlin {
    jvmToolchain(21)
}

taboolib {
    frameworkVersion = "6.5.1"
    coroutinesVersion = "1.8.1"
    install(Basic, Bukkit)
    packaging(SHARED)
}
```

`Basic` 安装配置和任务链模块，`Bukkit` 安装平台入口及实现。其余功能按需添加，例如在 `taboolib` 里加 `install(BukkitUI)`。从[模块选型与安装](modules.md)查找业务场景对应的组合，完整常量见 [3.2.0 模块定义](https://github.com/wcpe/taboolib-gradle-plugin/blob/v3.2.0/src/main/kotlin/io/izzel/taboolib/gradle/ModuleName.kt)。

[构建插件](https://github.com/wcpe/taboolib-gradle-plugin/blob/v3.2.0/src/main/groovy/io/izzel/taboolib/gradle/TabooLibPlugin.groovy) 默认注册平台和框架仓库。示例用 `exclusiveContent` 指定框架正式仓库，并为 Mojang 的 DataFixerUpper 保留 Minecraft 库。若业务代码直接导入 `org.bukkit.*` 或 Paper 专有 API，再按目标服务器版本添加对应 API 的 `compileOnly` 依赖。更多选项见 [Gradle DSL 配置参考](gradle-dsl.md)。

## 编写业务入口

创建 `src/main/kotlin/dev/example/greeting/Greeting.kt`。

```kotlin
package dev.example.greeting

import taboolib.common.platform.Plugin
import taboolib.common.platform.function.info

object Greeting : Plugin() {
    override fun onEnable() {
        info("Greeting 已启用")
    }
}
```

保留一个直接继承 `Plugin` 的业务入口。共享模式会生成 `dev.example.greeting.Greeting__TabooLibMain` 作为 Bukkit 的启动类，并自动写出 `plugin.yml` 和对 `TabooLib` 的强依赖。请将这个生成类名留给构建插件，移除模板里重复的手写平台描述文件。

## 按需选择依赖注入

上面的最小工程不需要容器。如果需要给命令注入业务服务，选择 Starter 的独立 `taboolib-ioc`。如果要管理每位玩家的对象或保存数据，选择框架的 `database-ioc`。先看[两套 IoC 的依赖和注解对照](starter.md#5-独立-taboolib-ioc-与-database-ioc-不是一回事)。

- **业务服务注入**。先在上述 `settings.gradle.kts` 的插件仓库过滤器中追加 `includeGroup("top.wcpe.taboolib.ioc")`。再在业务工程的 `repositories` 中新增同一个 `maven-releases` 仓库并放行此组，供注解与运行时依赖解析。按[已有工程迁移步骤](starter.md#6-修改已有工程)应用 `top.wcpe.taboolib.ioc` 构建插件，启用 `autoTakeover(true)` 并添加 `top.wcpe.taboolib.ioc:taboolib-ioc-annotation` 编译依赖。用 `top.wcpe.taboolib.ioc.annotation.Service` 标记服务，用同包的 `@field:Inject` 注入。独立 IoC 运行时随业务插件隔离，安装 Provider 不会替你安装它。
- **玩家作用域**。将示例改成 `install(Basic, Bukkit, IOC, PtcObject)`，用 `taboolib.expansion.ioc.annotation.Component` 和同包的 `@Resource`。只保留在线会话状态时，可以这样定义组件：

```kotlin
import taboolib.expansion.ioc.annotation.Component
import taboolib.expansion.ioc.bean.BeanScope

@Component(BeanScope.PLAYER)
class PlayerSession {
    var greetings = 0
}
```

这个计数随玩家退出清理，不会自动保存到数据库。6.5.1 解析 `@Resource` 字段时会先检查 `DataMapper`，因此即使只注入普通对象也要提供 `PtcObject`。要持久化，请按[玩家数据指南](../module/database/database-ioc/README.md)实现 `PlayerData`、配置存储。不要同时安装 `Ptc` 和 `PtcObject`。

## 构建和验收

在业务项目根目录执行以下命令。示例使用 JDK 的 `jar` 和常见的 `unzip` 工具，Windows PowerShell 可用 `.\gradlew.bat clean build` 构建，再用压缩软件查看相同条目。

```bash
./gradlew clean build
jar tf build/libs/Greeting-1.0.0.jar
unzip -p build/libs/Greeting-1.0.0.jar plugin.yml
unzip -p build/libs/Greeting-1.0.0.jar META-INF/taboolib/version.properties
```

1. 在 JAR 中确认有 `dev/example/greeting/Greeting.class` 和生成的 `Greeting__TabooLibMain.class`。共享瘦包里应找不到 `taboolib/common/PrimitiveLoader.class`。
2. 检查 `plugin.yml` 中的 `name` 为 `Greeting`，`main` 指向生成的启动类，`depend` 列出 `TabooLib`。确认版本文件包含 `taboolib=6.5.1` 和 `kotlin-relocation=shared`，再对照上表核对 `kotlin` 和 `kotlin-coroutines`。
3. 在使用 Java 21 的 Paper 测试服停服后，将业务 JAR 和 [TabooLibProvider-6.5.1.jar](https://github.com/wcpe/taboolib/releases/download/v6.5.1/TabooLibProvider-6.5.1.jar) 放入同一个 `plugins/`。首次启动保留网络访问权限，并确保运行账号能写入[依赖缓存](provider.md#在开发机上复用依赖)。
4. 启动服务器，确认 `TabooLib` 和 `Greeting` 均已启用，控制台出现 `Greeting 已启用`。再完整重启一次，确认插件仍正常加载。

接下来可以[注册命令和事件监听](commands-events.md)，再把问候语放进[配置文件](configuration.md)或[语言文件](chat-i18n.md)。如果需要定时或异步执行，先了解[调度和线程归属](scheduling.md)。

## 改为独立包

将上面的 `packaging(SHARED)` 换成 `packaging(EMBEDDED)`，再运行 `./gradlew clean build`。单独选择内嵌版时文件名仍为 `Greeting-1.0.0.jar`。检查包内的 `META-INF/taboolib/bundled.properties` 和 `plugin.yml`，确认没有对 Provider 的强依赖，再在未安装 Provider 的空白测试服上验收。

如果需要同时分发两种版本，改用 `packaging(SHARED, EMBEDDED)`。一次 `build` 会同时生成共享版 `Greeting-1.0.0.jar` 和独立版 `Greeting-1.0.0-embedded.jar`。**同一台服务器只装一个。** 内嵌框架后，Kotlin、协程和第三方库仍可能在启动时下载。

仍在使用构建插件 3.1.0 的工程可以保留 `env { install(Basic, Bukkit) }` 和 `version { ... }`。需要按需下载框架模块时，3.2.0 可用 `packaging(ON_DEMAND)`。完整对照见[打包模式说明](provider.md#插件作者如何选择打包模式)。

## 常见构建问题

| 现象 | 先检查什么 |
| --- | --- |
| 找不到 `top.wcpe.taboolib` 插件 | 核对 `settings.gradle.kts` 的插件仓库、插件 ID 和版本 `3.2.0`。子项目的普通依赖仓库不能代替插件仓库。 |
| 找不到 `top.wcpe.taboolib:common` | 核对框架版本 `6.5.1` 和项目的仓库集中管理规则。若统一管理仓库，请允许 [WCPE 框架仓库](https://maven.wcpe.top/repository/maven-tabooproject-release/) 解析 `top.wcpe.taboolib`。 |
| 找不到 `ink.ptms.core` 的指定 JAR | 确认 [TabooProject 发布仓库](https://repo.tabooproject.org/repository/releases/) 优先解析该组，避免只有 POM 的镜像提前接管。 |
| 多模块产物缺少启动类或描述文件 | 确认装配模块为 `ProjectRole.PLUGIN`，检查是否误用了库模块的 JAR。见[多模块与复合构建](gradle-projects.md)。 |

部署故障见 [Provider 排错](provider.md)，框架内部的启动过程见 [架构文档](ARCHITECTURE.md)。计划修改框架时，请阅读[贡献指南](../CONTRIBUTING.md)。
