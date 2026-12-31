# 开发第一个 Bukkit 插件

想先跑起来？可以[用生成器创建插件](starter.md)，直接下载带示例命令和测试的工程。本文从空项目开始，使用一组固定的正式版演示手动接入。生成器会随正式版更新，部署共享工程时以下载工程里指定的 Provider 版本为准。

这个示例会生成 `Greeting-1.0.0.jar`。把它与 TabooLib Provider 一起装到 Paper 测试服，启动时可以看到业务插件自己的问候消息。只负责装服的读者可以直接阅读 [Provider 部署指南](provider.md)。

## 选择版本

准备 JDK 21 和带 Gradle Wrapper 的空项目。若从空目录开始，可从 [6.5.1 源码](https://github.com/wcpe/taboolib/tree/v6.5.1) 复制 `gradlew`、`gradlew.bat` 和 `gradle/wrapper/` 整个目录，保留原来的相对路径，使用 Gradle 9.9.3。以下配置全部写在**业务插件工程**里。

| 配置项 | 示例值 | 作用 |
| --- | --- | --- |
| `id("top.wcpe.taboolib")` | [3.1.0](https://github.com/wcpe/taboolib-gradle-plugin/releases/tag/v3.1.0) | 构建时安装模块、生成插件描述、处理重定位 |
| `version { taboolib = … }` | [6.5.1](https://github.com/wcpe/taboolib/releases/tag/v6.5.1) | 业务代码编译使用的框架模块版本，与示例服务器的 Provider 对齐 |
| `kotlin("jvm")` | `2.3.21` | 业务插件编译器版本，与 Provider 的 Kotlin 运行库对齐 |
| `version { coroutines = … }` | `1.8.1` | 与 Provider 的协程版本对齐，也是构建插件 3.1.0 在共享模式下的默认值 |
| 项目的 `version` | `1.0.0` | 你自己的插件版本，可独立升级 |

从 6.5.0 起，Provider 和共享插件使用固定包名 `taboolib.kotlin` 与 `taboolib.kotlinx.coroutines`。如果旧共享包仍引用 `kotlin2321` 等版本化包名，请按[迁移说明](provider.md#迁移到固定包名)重新构建，并与 Provider 一起替换。新项目直接使用下方配置。

## 配置构建

先把 WCPE 插件仓库放进 `settings.gradle.kts` 的 `pluginManagement`。如果项目已经有这个块，把仓库合入原有配置。

```kotlin
pluginManagement {
    repositories {
        maven("https://maven.wcpe.top/repository/maven-releases/") {
            content { includeGroup("top.wcpe.taboolib") }
        }
        gradlePluginPortal()
        mavenCentral()
    }
}

rootProject.name = "Greeting"
```

再创建 `build.gradle.kts`。新版插件 ID 与框架的 Maven 分组都是 `top.wcpe.taboolib`，Kotlin DSL 仍从 `io.izzel.taboolib.gradle` 导入。

```kotlin
import io.izzel.taboolib.gradle.*

plugins {
    kotlin("jvm") version "2.3.21"
    id("top.wcpe.taboolib") version "3.1.0"
}

group = "dev.example.greeting"
version = "1.0.0"

repositories {
    mavenCentral()
    maven("https://libraries.minecraft.net/") {
        content { includeGroup("com.mojang") }
    }
}

kotlin {
    jvmToolchain(21)
}

taboolib {
    env {
        install(Basic, Bukkit)
        sharedTabooLib = true
    }
    version {
        taboolib = "6.5.1"
        coroutines = "1.8.1"
    }
}
```

`Basic` 安装配置和任务链模块，`Bukkit` 安装平台入口及实现。其余功能按需添加，例如在 `env` 里加 `install(BukkitUI)`。从[模块选型与安装](modules.md)查找业务场景对应的组合，完整常量见 [3.1.0 模块定义](https://github.com/wcpe/taboolib-gradle-plugin/blob/v3.1.0/src/main/kotlin/io/izzel/taboolib/gradle/ModuleName.kt)。

[构建插件](https://github.com/wcpe/taboolib-gradle-plugin/blob/v3.1.0/src/main/groovy/io/izzel/taboolib/gradle/TabooLibPlugin.groovy) 会注册 TabooProject 上游仓库和只解析框架分组的 WCPE 仓库。它还会引入 Mojang 的 DataFixerUpper，所以示例保留了 Minecraft 库。若业务代码直接导入 `org.bukkit.*` 或 Paper 专有 API，再按目标服务器版本添加对应 API 的 `compileOnly` 依赖。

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

## 构建和验收

在业务项目根目录执行以下命令。示例使用 JDK 的 `jar` 和常见的 `unzip` 工具，Windows 上可用 `gradlew.bat` 构建，再用压缩软件查看相同条目。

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

当服务器无法安装前置插件时，将上面 `taboolib` 中的整个 `env` 块替换为以下内容，其他配置保持不变。

```kotlin
env {
    install(Basic, Bukkit)
    sharedTabooLib = false
    bundleModules = true
}
```

重新运行 `./gradlew clean build`。内嵌包会包含 `META-INF/taboolib/bundled.properties`，并重定位所选框架模块。确认 `plugin.yml` 没有对 `TabooLib` 的强依赖，再在未安装 Provider 的空白测试服上验证。Kotlin、协程和第三方库仍可能在启动时下载。

若希望独立插件在启动时按需下载框架模块，保留 `sharedTabooLib = false` 并将 `bundleModules` 改为 `false`。两种独立包都使用版本化的运行库包名。详见[打包模式对照](provider.md#插件作者如何选择打包模式)。

## 常见构建问题

| 现象 | 先检查什么 |
| --- | --- |
| 找不到 `top.wcpe.taboolib` 插件 | 核对 `settings.gradle.kts` 的插件仓库、插件 ID 和版本 `3.1.0`。子项目的普通依赖仓库不能代替插件仓库。 |
| 找不到 `top.wcpe.taboolib:common` | 核对框架版本 `6.5.1` 和项目的仓库集中管理规则。若统一管理仓库，请允许 [WCPE 框架仓库](https://maven.wcpe.top/repository/maven-tabooproject-release/) 解析 `top.wcpe.taboolib`。 |
| 找不到 `ink.ptms.core` 的指定 JAR | 确认 [TabooProject 发布仓库](https://repo.tabooproject.org/repository/releases/) 优先解析该组，避免只有 POM 的镜像提前接管。 |
| 多模块产物缺少启动类或描述文件 | 保持最终装配模块的 `subproject = false`，核对是否误用了库模块的 JAR。 |

部署故障见 [Provider 排错](provider.md)，框架内部的启动过程见 [架构文档](ARCHITECTURE.md)。计划修改框架时，请阅读[贡献指南](../CONTRIBUTING.md)。
