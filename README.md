![](https://wiki.ptms.ink/images/6/69/Taboolib-png-blue-v2.png)

## TabooLib Framework

[![](https://app.codacy.com/project/badge/Grade/3e9c747cd4aa484ab7cd74b7666c4c43)](https://www.codacy.com/gh/TabooLib/TabooLib/dashboard?utm_source=github.com&amp;utm_medium=referral&amp;utm_content=TabooLib/TabooLib&amp;utm_campaign=Badge_Grade)
[![](https://www.codefactor.io/repository/github/taboolib/taboolib/badge)](https://www.codefactor.io/repository/github/taboolib/taboolib)
![](https://img.shields.io/github/contributors/taboolib/taboolib)
![](https://img.shields.io/github/languages/code-size/taboolib/taboolib)

TabooLib 正式创建于 2018/02/06, 为 Minecraft（Java 版）提供一个跨平台的插件开发框架，旨在替代频繁的操作，以及解决一些令人头疼的问题。

+ 基于 `Kotlin` 独特的语法。
+ 仅占 `30+ KB` 插件体积。
+ 魔术般的工具。

## 版本信息

| 构建版本                                                                                                                                                               | 发行时间                                                                                                                                                              | 发行者                                                                                                                                                                   | 插件版本                                                                                                                                                                            |
|--------------------------------------------------------------------------------------------------------------------------------------------------------------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| ![](https://img.shields.io/badge/dynamic/json?label=Version&query=%24.tag_name&url=https%3A%2F%2Fapi.github.com%2Frepos%2FTabooLib%2FTabooLib%2Freleases%2Flatest) | ![](https://img.shields.io/badge/dynamic/json?label=Date&query=%24.created_at&url=https%3A%2F%2Fapi.github.com%2Frepos%2FTabooLib%2FTabooLib%2Freleases%2Flatest) | ![](https://img.shields.io/badge/dynamic/json?label=Author&query=%24.author.login&url=https%3A%2F%2Fapi.github.com%2Frepos%2FTabooLib%2FTabooLib%2Freleases%2Flatest) | ![](https://img.shields.io/badge/dynamic/json?label=Plugin&query=%24.tag_name&url=https%3A%2F%2Fapi.github.com%2Frepos%2FTabooLib%2Ftaboolib-gradle-plugin%2Freleases%2Flatest) |

## 配套插件

可下载由 [kirraObj](https://github.com/CziSKY) 主导开发的 [IntelliJ IDEA 插件](https://github.com/TabooLib/taboolib-development)，快速创建项目。

![](.assets/idea-plugin.png)

## 构件仓库

**目标版（尚未发布）**：框架 `top.wcpe.taboolib:common:6.4.0`，Gradle 插件 `top.wcpe.taboolib:taboolib-gradle-plugin:3.0.0`。两仓独立按 `vX.Y.Z` 标签发布，不再每次提交都发版。旧版 `io.izzel.taboolib`（如 `6.3.0-<短哈希>`）请继续配套旧插件使用，已发布版本见 [Releases](https://github.com/wcpe/taboolib/releases/latest)。

发布后，在 `settings.gradle.kts` 的 `pluginManagement.repositories` 中添加 `maven("https://maven.wcpe.top/repository/maven-releases/")`。在已有 Kotlin/JVM 工程的 `build.gradle.kts` 中添加以下配置。框架版本须显式指定，DSL 导入和业务代码的 `taboolib.*` 包名不变：

```kotlin
import io.izzel.taboolib.gradle.*

plugins { id("top.wcpe.taboolib") version "3.0.0" }

taboolib {
    env {
        install(Basic, Bukkit)
        repoTabooLib = "https://maven.wcpe.top/repository/maven-public/"
    }
    version { taboolib = "6.4.0" }
}
```

**默认构建共享瘦包**（`sharedTabooLib = true`，Bukkit 产物强依赖 `TabooLib` 提供者）。`env` 中可用 `sharedTabooLib = false` 关闭共享、沿用运行期按需下载，或用 `bundleModules = true` 内嵌所选模块（默认重定位，无需前置）；仅声明 `bundleModules = true` 时自动按独立包处理，显式同时开启共享与自打包会报错。构建提供者时使用独立包模式，并在 `version` 中设置 `skipTabooLibRelocate = true`。在共享模式下加 `sharedTabooLibFallback = true` 会改为自托管，不等于内嵌全部模块；第三方依赖仍可能联网下载。共享服务端需手动安装 `TabooLib` 提供者插件：每次框架 GitHub Release 会附带同版本的 `TabooLibProvider-<version>.jar`，更新框架时替换 `plugins/` 中的提供者并重启服务器。详见[架构文档](docs/ARCHITECTURE.md)第 6.7 节。

## 相关链接

+ [TabooLib 版本迁移文档 (6.1 -> 6.2)](https://docs.tabooproject.org/migration/migration-6-1-to-6-2)
+ [TabooLib 主页](https://tabooproject.org)
+ [TabooLib 文档](https://docs.tabooproject.org)
+ [TabooLib 构件仓库](https://repo.tabooproject.org)
+ [TabooLib 非官方文档 (枫溪文档)](https://taboolib.feishu.cn/wiki/Lzf8wFEsfiHclskCuGkctoUNn9b)

## 使用统计

![](https://bstats.org/signatures/bukkit/taboolib-6.svg)