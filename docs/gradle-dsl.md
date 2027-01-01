# Gradle DSL 配置参考

[Gradle 构建插件 3.2.0](https://github.com/wcpe/taboolib-gradle-plugin/releases/tag/v3.2.0) 增加了项目和设置两层配置。单个插件只用项目层就能生成共享版和独立内嵌版。已有工程可以保留旧写法，按需迁移。

| 想做什么 | 从哪里开始 |
| --- | --- |
| 从零创建第一个插件 | [手动配置第一个插件](getting-started.md)，包含仓库、入口代码和启动验证 |
| 给现有工程增加第二种发行包 | [一次构建两个包](#一次构建两个包) |
| 让多个项目共用版本和模块 | [多模块与复合构建](gradle-projects.md) |
| 查找功能对应的模块名 | [模块选型与安装](modules.md)中的 36 个预设 |
| 选择要放进服务器的文件 | [部署共享 Provider](provider.md) |

## 一次构建两个包

以下示例沿用[入门工程的插件仓库和依赖仓库](getting-started.md#配置构建)。在 `build.gradle.kts` 顶部导入模块和模式枚举，在原有 `plugins` 块中使用 `id("top.wcpe.taboolib") version "3.2.0"`。保留 JVM 编译插件、项目的 `group` 和 `version`，用下方的 `taboolib` 块替换原块。

```kotlin
import io.izzel.taboolib.gradle.*
import io.izzel.taboolib.gradle.PackagingMode.*

taboolib {
    frameworkVersion = "6.5.1"
    coroutinesVersion = "1.8.1"
    install(Basic, Bukkit)
    packaging(SHARED, EMBEDDED)

    plugin {
        name = "Greeting"
        description = "发送问候消息"
        authors("示例开发组")
        bukkit {
            apiVersion = "1.21"
            dependencies { optional("PlaceholderAPI") }
        }
    }
}
```

在项目根目录执行 `./gradlew build`，Windows PowerShell 使用 `.\gradlew.bat build`。若项目名为 `Greeting`、版本为 `1.0.0`，默认得到以下文件。

| 文件 | 安装条件 | 如何辨认 |
| --- | --- | --- |
| `build/libs/Greeting-1.0.0.jar` | 服务器已安装匹配的 Provider | `plugin.yml` 中主类以 `__TabooLibMain` 结尾，强依赖 `TabooLib` |
| `build/libs/Greeting-1.0.0-embedded.jar` | 本插件无需 Provider | JAR 内含 `META-INF/taboolib/bundled.properties`，入口指向私有包内的平台类 |

**一次构建得到两个文件，每台服务器只装其中一个。** 两种包都会保留业务插件自身的前置依赖。内嵌版首次启动仍可能下载 Kotlin、协程和第三方库。示例中的 `apiVersion` 应与目标服务器匹配。

## 打包方式和角色

`packaging` 决定生成哪些文件。`role` 决定当前项目承担的职责。每个 JAR 只有一种打包方式。

| 项目配置 | 效果 | 旧配置的对应写法 |
| --- | --- | --- |
| 省略或 `packaging(SHARED)` | 生成共享主包 | `env { sharedTabooLib = true }` |
| `packaging(EMBEDDED)` | 主包内嵌所选框架模块，单独选用时默认文件名没有额外后缀 | `env { bundleModules = true }` |
| `packaging(ON_DEMAND)` | 主包带核心引导，其他框架模块在运行期按需下载 | `env { sharedTabooLib = false }` |
| `packaging(SHARED, EMBEDDED)` | 共享主包和独立内嵌包各一份 | 3.2.0 新增 |
| `role = ProjectRole.PLUGIN` | 默认业务插件，根项目和子项目均可使用 | `subproject = false` |
| `role = ProjectRole.LIBRARY` | 库模块保留原始类名，不生成插件入口 | `subproject = true` |
| `role = ProjectRole.PROVIDER` | 自建提供者，内嵌框架并保留框架包名 | 旧内嵌模式配合 `version.skipTabooLibRelocate = true` |

`ON_DEMAND` 只能单选。库和自建提供者不设置 `packaging`。旧的 `sharedTabooLibFallback` 仍可配合旧共享开关使用，含义见[回退模式说明](provider.md#插件作者如何选择打包模式)。

迁移双包时，移除旧模式开关、手动声明的 Provider 依赖、外部 `taboolibMainTask.inJar` 和旧的额外 `classifier`。保留业务依赖。显式冲突时构建会报错。切换模式或修改归档名后先运行一次 `clean build`，避免拿到上次遗留的文件。

## 使用 Groovy DSL

使用 `build.gradle` 的工程也能生成双包。保留[入门工程](getting-started.md#配置构建)的 `settings.gradle.kts` 和入口类，下面是对应的 Groovy 构建脚本。这里直接使用模块的发布名，效果等同于 Kotlin 示例中的 `install(Basic, Bukkit)`。

```groovy
import io.izzel.taboolib.gradle.PackagingMode

plugins {
    id 'org.jetbrains.kotlin.jvm' version '2.3.21'
    id 'top.wcpe.taboolib' version '3.2.0'
}

group = 'dev.example.greeting'
version = '1.0.0'

repositories {
    exclusiveContent {
        forRepository { maven { url = uri('https://maven.wcpe.top/repository/maven-tabooproject-release/') } }
        filter { includeGroup('top.wcpe.taboolib') }
    }
    mavenCentral()
    maven {
        url = uri('https://libraries.minecraft.net/')
        content { includeGroup('com.mojang') }
    }
}

kotlin { jvmToolchain(21) }

taboolib {
    frameworkVersion = '6.5.1'
    coroutinesVersion = '1.8.1'
    install('basic-configuration', 'basic-submit-chain', 'platform-bukkit', 'platform-bukkit-impl')
    packaging(PackagingMode.SHARED, PackagingMode.EMBEDDED)
}
```

## 项目属性和依赖

| 写法 | 用途 |
| --- | --- |
| `frameworkVersion = "6.5.1"` | TabooLib 框架版本。原来写在 `version.taboolib`，与构建插件版本独立 |
| `coroutinesVersion = "1.8.1"` | 双包共用协程编译基线。默认共享配置为 1.8.1，独立内嵌和按需模式通常为 1.7.3。显式赋 `null` 时由业务项目管理 |
| `providerName = "TabooLib"` | 共享版依赖的提供者名称。Velocity 使用对应的小写 ID |
| `install(Basic, Bukkit)` | 选择框架能力，重复调用按顺序追加并去重。也可使用原始模块名 |
| `embedProjects(":api", ":core")` | 内联本构建中的项目依赖 |
| `embed("org.example:common:1.0")`、`embed(libs.common)` | 内联外部坐标或版本目录依赖，支持 Gradle 复合构建替换 |
| `plugin { dependencies { required("CoreLib") } }` | 声明部署时必须安装另一款插件。编译引用其 API 时仍需在 Gradle `dependencies` 中添加 `compileOnly` |

已有的 `taboo(...)` 依赖会内联进归档，无需再声明相同的 `embed`。`include(...)` 继承到 `implementation`。框架的 `IOC` 模块和独立的 `taboolibIoc` 构建插件请按[生成器的 IoC 说明](starter.md)区分。

## 插件描述和平台

在 `plugin` 中设置 `name`、`description`、`website` 和 `authors("作者甲", "作者乙")`。插件名默认取当前项目名，版本来自 Gradle 的 `project.version`。修改描述中的名称不会自动修改归档文件名。旧 `description` 块中的 `name(...)`、`desc(...)`、`contributors` 和主页链接分别对应新块的名称、简介、作者和主页。

```kotlin
plugin {
    dependencies {
        required("CoreLib")
        optional("Vault")
    }
    bukkit {
        apiVersion = "1.21"
        prefix = "Greeting"
        load = "POSTWORLD"
        dependencies { loadBefore("AnotherPlugin") }
    }
}
```

公共依赖写在外层。仅特定平台需要的依赖写在平台块里。平台块只配置描述文件，还要通过 `install` 选择对应的平台模块。

| 平台块 | 说明 |
| --- | --- |
| `bukkit`、`nukkit` | 支持 `apiVersion`、`prefix`、`load` 和平台依赖。Paper 和 Folia 使用 `bukkit` |
| `bungeeCord`、`velocity`、`afyBroker` | 使用 `required` 和 `optional`。Velocity 依赖填插件 ID |
| `sponge7`、`sponge8`、`cloudNetV3`、`hytale` | 构建插件还提供这些描述入口。使用前请核实目标框架版本的实际平台模块与字段支持 |

## 运行参数与重定位

通常可以保留默认值。以下键都在项目的 `taboolib { ... }` 中设置。

| 配置块 | 属性或方法 |
| --- | --- |
| `runtime` | `debug`、`forceDownloadInDev`、`isolatedClassLoader`、`legacyDependencyResolver`、`downloadKotlin` |
| `runtime.repositories` | `central` 和 `taboolib` 设置启动时的下载地址。Gradle 解析构建插件使用 `pluginManagement.repositories` |
| `runtime.directories` | `libraries`、`assets` 指定运行时依赖和资源目录 |
| `runtime.onSkippedVersion`、`runtime.onUnsupportedVersion` | 默认 `FailureAction.DISABLE_PLUGIN`，也可选 `CONTINUE` |
| `runtime.onLoaderError` | 默认 `FailureAction.CONTINUE`，也可选 `STOP_SERVER`，后者会影响整个服务端 |
| `relocation` | `rootPackage`、`kotlin`、`taboolib`、`relocate(from, to)`、`exclude(prefix)` |
| `metadata` | `generateVersionFile` 和 `generatePlatformFiles` 默认开启。关闭后须自行保证启动元数据和入口完整 |
| `artifacts` | 在 `shared`、`embedded` 中分别指定 `classifier`。分类名不得相同，也不能仅有大小写区别 |

```kotlin
taboolib {
    runtime {
        directories { libraries = "libraries" }
        onUnsupportedVersion = FailureAction.DISABLE_PLUGIN
    }
    relocation {
        relocate("org.example.codec", "dev.example.greeting.libs.codec")
        exclude("META-INF/example/")
    }
    artifacts {
        shared { classifier = "shared" }
        embedded { classifier = "standalone" }
    }
}
```

上例把两个包的名称改为 `Greeting-1.0.0-shared.jar` 和 `Greeting-1.0.0-standalone.jar`。重定位排除按归档内的路径前缀匹配。共享包由提供者管理运行库，双包模式下需保留框架重定位。旧 DSL 的反向开关和全部默认值见[构建插件 3.2.0 配置表](https://github.com/wcpe/taboolib-gradle-plugin/blob/v3.2.0/docs/gradle-dsl.md)。

## 构建任务与排错

- `jar` 保留主包。`taboolibEmbeddedJar` 生成双包中的内嵌包。`assemble` 汇总产物，`check` 通过 `verifyTabooLibPackaging` 核对入口、模块和运行库映射。`build` 包含以上两部分。
- `taboolibMainTask` 是兼容入口。禁用或排除它会保留未重定位的归档。`taboolibBuildApi` 用于开发 API 包。显式提供 `-PDeleteCode` 会启用删码，写成 `false` 也算提供了该属性。
- 定制 `jar.from` 的业务资源会进入两包。原先只修改最终主包的后处理任务需要单独接入内嵌包。
- 查找框架依赖时先检查仓库和分组过滤。`taboolibRefreshDependencies` 会清理当前版本的本地框架模块缓存，按需使用。

### 正式版与快照

本文示例固定使用正式版 `3.2.0`。Gradle 可以从配置好的 Maven 快照仓库解析带 `-SNAPSHOT` 后缀的插件。快照可能被重新发布，Gradle 也会缓存解析结果。正式交付请固定正式版本。

如果测试快照时提示找不到插件，按以下顺序排查。

1. 在 `settings.gradle.kts` 的 `pluginManagement.repositories` 中添加 `https://maven.wcpe.top/repository/maven-snapshots/`。仅在业务模块的 `repositories` 中添加仓库无法解决插件解析问题。
2. 仓库分组过滤需要允许 `top.wcpe.taboolib`，使用设置插件时还需要允许 `top.wcpe.taboolib.settings`。检查仓库中是否同时存在所用插件的标记 POM 和对应版本的实现构件。
3. 如果同一快照版本刚刚更新，用 `./gradlew build --refresh-dependencies` 刷新解析。

参见 Gradle 的[插件标记说明](https://docs.gradle.org/current/userguide/plugins_intermediate.html#sec:plugin_markers)和[依赖缓存说明](https://docs.gradle.org/current/userguide/dependency_caching.html)。
