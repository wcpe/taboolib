# 多模块与复合构建

假设 `Greeting` 插件有一份可复用的问候逻辑。把逻辑放在 `:core`，把 Bukkit 入口放在 `:server`，执行一次 `build` 就能从同一个装配项目生成共享版和独立内嵌版。

| 工程结构 | 推荐配置位置 |
| --- | --- |
| 单模块，根项目就是插件 | 在 `build.gradle.kts` 应用项目插件，见[第一个 Bukkit 插件](getting-started.md) |
| 一个根项目管理多个模块或多个平台插件 | 在 `settings.gradle.kts` 应用设置插件，按路径声明角色和依赖 |
| 已有 `buildSrc` 或 `build-logic` | 在构建约定中复用项目 DSL，见[约定插件和版本目录](#约定插件和版本目录) |
| 公共库有自己的 `settings.gradle.kts` | 用 `includeBuild` 接入，再通过坐标引用，见[复合构建依赖替换](#复合构建依赖替换) |

## 建立最小多模块工程

使用 JDK 21、Gradle Wrapper 9.9.3 和[构建插件 3.2.0](https://github.com/wcpe/taboolib-gradle-plugin/releases/tag/v3.2.0)。以下工程的根目录只做聚合，不需要额外的根 `build.gradle.kts`。从[入门工程](getting-started.md#选择版本)沿用 Wrapper 文件。

```text
Greeting/
├── settings.gradle.kts
├── core/
│   ├── build.gradle.kts
│   └── src/main/java/dev/example/core/Messages.java
└── server/
    ├── build.gradle.kts
    └── src/main/kotlin/dev/example/greeting/Greeting.kt
```

### 在设置脚本中分配角色

将以下内容放入根目录的 `settings.gradle.kts`。设置插件会自动为选中的项目应用 TabooLib 项目插件，不用在每个模块重复声明版本。

```kotlin
import io.izzel.taboolib.gradle.*
import io.izzel.taboolib.gradle.PackagingMode.*

pluginManagement {
    repositories {
        maven("https://maven.wcpe.top/repository/maven-releases/") {
            content {
                includeGroup("top.wcpe.taboolib")
                includeGroup("top.wcpe.taboolib.settings")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

plugins {
    id("top.wcpe.taboolib.settings") version "3.2.0"
}

rootProject.name = "Greeting"
include(":core", ":server")

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        maven("https://maven.wcpe.top/repository/maven-tabooproject-release/") {
            content { includeGroup("top.wcpe.taboolib") }
        }
        maven("https://libraries.minecraft.net/") {
            content { includeGroup("com.mojang") }
        }
        mavenCentral()
    }
}

taboolib {
    defaults {
        frameworkVersion = "6.5.1"
        coroutinesVersion = "1.8.1"
        install(Basic)
        packaging(SHARED, EMBEDDED)
    }
    library(":core")
    plugin(":server") {
        install(Bukkit)
        embedProjects(":core")
    }
}
```

`pluginManagement.repositories` 负责解析 Gradle 插件。设置插件标记的分组是 `top.wcpe.taboolib.settings`，实现构件仍在 `top.wcpe.taboolib`。只允许后一个分组会漏掉设置插件标记。

`dependencyResolutionManagement.repositories` 管理框架模块和普通依赖。使用设置插件时，`FAIL_ON_PROJECT_REPOS` 或 `PREFER_SETTINGS` 会让 TabooLib 跳过项目仓库注册。只接入项目插件的工程可在本构建的 `gradle.properties` 写入 `taboolib.projectRepositories=false`，并自行在设置脚本里提供所需仓库。

### 编写库模块

`core/build.gradle.kts` 使用标准 Java 库插件。

```kotlin
plugins { `java-library` }

group = "dev.example"
version = "1.0.0"
```

将下面的类放到 `core/src/main/java/dev/example/core/Messages.java`。

```java
package dev.example.core;

public final class Messages {
    public static String greeting() {
        return "来自公共模块的问候";
    }
}
```

`library(":core")` 让该项目可以使用公共 TabooLib 模块，保留类名并跳过平台入口生成。如果库只用 JDK，例如上面的 `Messages`，也可以省略 `library(":core")`，只保留 Gradle 的 `include(":core", ":server")` 和装配模块中的 `embedProjects(":core")`。

### 编写插件模块

`server/build.gradle.kts` 只声明平台项目需要的编译插件和局部信息。

```kotlin
plugins {
    kotlin("jvm") version "2.3.21"
}

group = "dev.example.greeting"
version = "1.0.0"

kotlin {
    jvmToolchain(21)
}

taboolib {
    plugin {
        name = "Greeting"
        authors("示例开发组")
    }
}
```

在 `server/src/main/kotlin/dev/example/greeting/Greeting.kt` 调用库模块。

```kotlin
package dev.example.greeting

import dev.example.core.Messages
import taboolib.common.platform.Plugin
import taboolib.common.platform.function.info

object Greeting : Plugin() {
    override fun onEnable() {
        info(Messages.greeting())
    }
}
```

在根目录运行 `./gradlew build`。只构建这个插件及所需依赖时，运行 `./gradlew :server:build`，Windows PowerShell 使用 `.\gradlew.bat :server:build`。

- 到 `server/build/libs/` 找 `server-1.0.0.jar` 和 `server-1.0.0-embedded.jar`。文件名跟随 Gradle 模块名，服务器中显示的插件名是 `Greeting`。
- 两份 JAR 都应包含 `dev/example/core/Messages.class` 和 `dev/example/greeting/Greeting.class`。只把其中一份装到测试服，按[部署说明](provider.md#插件作者如何选择打包模式)检查对应的 Provider 要求。
- 不要把 `core/build/libs/` 中的库当作独立插件安装。

## 公共配置与局部覆盖

| 设置层入口 | 可配置的内容 |
| --- | --- |
| `defaults { ... }` | `frameworkVersion`、`coroutinesVersion`、`providerName`、`install` 和 `packaging` |
| `library(":api", ":core")` | 可一次声明多个库项目，也能用 `library(":core") { ... }` 单独配置 |
| `plugin(":server") { ... }` | 配置插件项目，按需覆盖公共值，追加平台模块和内联依赖 |
| `provider(":runtime") { ... }` | 配置自建共享提供者 |

设置层在具体项目块中用 `embedProjects` 指定项目路径，或用 `embed` 指定依赖坐标字符串。从 Gradle 属性读取版本时可用 `frameworkVersion = providers.gradleProperty("taboolibVersion").get()`。直接传入版本目录的写法见[项目层示例](#约定插件和版本目录)。

设置层先应用 `defaults`，再应用指定项目的配置块，最后由项目的 `build.gradle.kts` 补充。多次 `install` 会合并去重，后设置的版本、提供者名和打包选择覆盖前值。只有声明为 `plugin` 的项目继承公共打包选择。

例如在同一仓库增加代理插件时，先创建对应目录并使用 `include(":platform:proxy")` 注册，再把下面的片段加到设置层的 `taboolib` 中。只在代理项目安装 Velocity，保持其共享单包输出。

```kotlin
plugin(":platform:proxy") {
    install(Velocity)
    packaging(SHARED)
    embedProjects(":core")
}
```

路径使用当前构建内的绝对项目路径。一个项目只能声明一种角色。普通工具模块无需列入配置。自建提供者使用 `provider(":runtime")`，不要再对它设置消费者的打包方式。服务器通常可以直接安装[通用 Provider](provider.md)。

## 复合构建依赖替换

独立构建拥有自己的设置、仓库和版本目录。例如已有公共库位于相邻目录 `../common`，其项目名为 `common`、组名为 `dev.example`，对外坐标为 `dev.example:common:1.0.0`。

在消费方已有的 `settings.gradle.kts` 的 `plugins` 块后加入以下声明。

```kotlin
includeBuild("../common")
```

在原有的 `plugin(":server")` 内加入依赖，替换由 Gradle 按组名和模块名完成。

```kotlin
embed("dev.example:common:1.0.0")
```

如果库的发布名与工程名不同，可用下面的显式替换代替上面的 `includeBuild`。这里假设目标为独立构建的根项目。

```kotlin
includeBuild("../common") {
    dependencySubstitution {
        substitute(module("dev.example:common")).using(project(":"))
    }
}
```

不要把独立构建的目录写成 `embedProjects(":common")`。移除 `includeBuild` 后，坐标会交给依赖仓库解析。此时还需确保该库已发布，且消费工程配置了相应仓库。

## 约定插件和版本目录

已经通过 `buildSrc` 或 `pluginManagement { includeBuild("build-logic") }` 复用构建规则时，可以只用项目插件。下面是另一种接入方式，避免和上面的设置脚本重复指定角色。

1. 在约定插件自己的构建中声明 WCPE 正式仓库，并添加 `implementation("top.wcpe.taboolib:taboolib-gradle-plugin:3.2.0")`。
2. 在预编译脚本中应用 `id("top.wcpe.taboolib")`，不再指定插件版本。采用下列公共配置，在消费工程的 `gradle.properties` 中设置 `taboolibVersion=6.5.1`。
3. 在最终装配模块中改为 `ProjectRole.PLUGIN`，按需追加模块、依赖和产物选择。

```kotlin
import io.izzel.taboolib.gradle.*

plugins {
    java
    id("top.wcpe.taboolib")
}

configure<TabooLibExtension> {
    role = ProjectRole.LIBRARY
    frameworkVersion(providers.gradleProperty("taboolibVersion"))
    install(Basic)
}
```

项目层可直接使用自己的版本目录。例如已定义 `libs.versions.taboolib` 和 `libs.common` 时，装配模块应用上述约定后可以这样配置。

```kotlin
import io.izzel.taboolib.gradle.*
import io.izzel.taboolib.gradle.PackagingMode.*

taboolib {
    role = ProjectRole.PLUGIN
    frameworkVersion(libs.versions.taboolib)
    install(Bukkit)
    packaging(SHARED, EMBEDDED)
    embed(libs.common)
}
```

独立的 `build-logic` 若也需要相同的版本目录，须在自己的设置中显式导入。连续两次执行 `./gradlew :server:build --configuration-cache --configuration-cache-problems=fail` 可以检查配置缓存是否复用。字段含义和旧写法见 [Gradle DSL 配置参考](gradle-dsl.md)。
