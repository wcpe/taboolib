# 用生成器创建插件

[TabooLib Starter](/starter/) 会在浏览器中生成可直接构建的 Kotlin Bukkit / Paper 插件工程。它不是一个运行时下载器：填写表单后，工程文件和 ZIP 都在浏览器本地生成，不会上传你的项目配置。

已有工程可先查[版本组合与升级](compatibility.md)，再在表单内切换整套依赖。下表和手动接入指南使用当前推荐组合。

本文对应 Starter 模板 `0.1.0`。站点使用下列正式版本生成示例工程。每次更新组合前，先对候选版本生成的四种工程逐个解压和构建，再在 Paper 上验证插件启用、命令响应和服务注入。可以从[站点推荐清单](https://taboolib.wcpe.top/starter-versions.json)核对生成器、Provider 及四个预设 ZIP 的 SHA-256。自定义工程与预设的摘要不同。

| 项目 | 版本 |
| --- | --- |
| TabooLib 框架 | `6.5.1` |
| TabooLib Gradle 构建插件 | `3.2.0` |
| 独立 IoC 运行时与注解 | `1.3.2` |
| `taboolib-ioc` Gradle 插件 | `0.2.2` |
| Kotlin / 协程 | `2.3.21` / `1.8.1` |
| JDK / Gradle Wrapper | `21` / `9.9.3` |

这里的**工程版本是你自己的插件版本**，例如 `1.0.0`；它写入生成工程的 `gradle.properties`，与 TabooLib `6.5.1`、构建插件 `3.2.0` 不是同一个版本号。

如果你想手动从空目录配置工程，请阅读[手动配置第一个插件](getting-started.md)；共享运行时的部署方式见[部署共享 Provider](provider.md)，模块选择见[模块选型与安装](modules.md)。

模板仍生成兼容的 `env` 和 `version` 块。构建插件 3.2.0 可以直接构建这些工程。若想一次输出两种插件包，下载工程后按 [Gradle DSL 配置参考](gradle-dsl.md)迁移打包配置。生成器的表单每次仍选择一种部署方式。

## 1. 先选打包方式

生成器把两个选项组合成四种预设：

| 预设 | 默认工程名 | 默认命令 | Provider | IoC |
| --- | --- | --- | --- | --- |
| 内嵌 | `GreetingEmbedded` | `/helloembedded` | 不需要 | 否 |
| 内嵌 + IoC | `GreetingEmbeddedIoc` | `/helloembeddedioc` | 不需要 | 是 |
| 共享 | `GreetingShared` | `/helloshared` | 需要 `6.5.1` | 否 |
| 共享 + IoC | `GreetingSharedIoc` | `/hellosharedioc` | 需要 `6.5.1` | 是 |

### 共享模式

适合可以控制服务器插件目录，或同一台服务器会部署多个 TabooLib 插件的情况。生成工程使用 `sharedTabooLib = true`，框架不重复打进每个业务插件；服务器只安装一份 [TabooLibProvider-6.5.1.jar](https://github.com/wcpe/taboolib/releases/download/v6.5.1/TabooLibProvider-6.5.1.jar)。

共享插件的 JAR 会由构建插件生成对 `TabooLib` 的强依赖。Provider 和业务插件都放进服务器的 `plugins/` 后，完整重启服务器再验收。

### 内嵌模式

适合不能安装前置插件，或希望插件单独交付的情况。生成工程使用 `sharedTabooLib = false` 和 `bundleModules = true`，选定的框架模块随插件打包，因此不需要 Provider。

“内嵌”不代表完全离线：Kotlin、协程或其他运行库首次启动时仍可能需要下载。若服务器不能联网，请先在同一运行账号下预热依赖缓存，再部署插件。

## 2. 填写表单

打开[插件生成器](/starter/)，填写以下项目：

- **插件名称**：以英文字母开头，最多 32 位，只能使用英文字母和数字。不要使用 `Bukkit`、`Paper`、`TabooLib` 等保留名称。它也会成为 ZIP 目录名和默认 JAR 名称的一部分。
- **插件版本**：填写你自己的完整版本，例如 `1.0.0`。此处只控制业务插件的版本和输出文件名。
- **基础包名**：至少两段小写包名，例如 `dev.example.garden`。每段以字母开头，可使用数字和下划线；不要使用 `java`、`kotlin`、`taboolib`、`org.bukkit` 或 `top.wcpe.taboolib.ioc` 作为自己的包名。
- **作者**：填写作者或团队名，最多 40 个字符，可含空格、点、下划线和短横线。
- **示例命令**：只填命令本体，不要写 `/`；以小写字母开头，最多 32 位，可使用数字、下划线和短横线。填写 `garden` 后，生成的命令就是 `/garden`。
- **打包方式**：选择“共享模式”或“内嵌模式”。
- **启用 IoC 依赖注入**：只在需要独立 IoC 容器、服务注入或 IoC 测试时开启。

输入插件名称时，页面会自动把基础包名填为 `dev.example.<小写名称>`，并把示例命令填为小写名称。只要你手动修改过包名或命令，之后改插件名称就不会覆盖你的自定义值。

### 一个实际填写例子

可以填写：

```text
插件名称：SkyGarden
插件版本：1.0.0
基础包名：dev.example.garden
作者：示例开发组
示例命令：garden
打包方式：共享模式
IoC：开启
```

下载后，工程会生成 `SkyGarden-1.0.0.jar`，服务器上验收的命令为 `/garden`。如果选择共享模式，先在同一服务器安装 Provider 6.5.1。

## 3. ZIP 里有什么

解压后，进入含有 `gradlew` 的目录。四种预设都会包含：

```text
build.gradle.kts
settings.gradle.kts
gradle.properties
gradlew / gradlew.bat
gradle/wrapper/
README.md
src/main/kotlin/<基础包名>/Entry.kt
src/main/kotlin/<基础包名>/GreetingCommand.kt
src/main/kotlin/<基础包名>/GreetingService.kt
src/test/kotlin/<基础包名>/GreetingServiceTest.kt
```

`plugin.yml` 不作为手写源文件放在 ZIP 中，而是在构建时由 TabooLib Gradle 插件生成。`Entry.kt` 负责生命周期提示，`GreetingCommand.kt` 注册命令，`GreetingService.kt` 负责返回问候语，测试文件验证服务逻辑。

## 4. 构建、部署和验收

生成器使用 JDK 21。解压后在工程根目录执行：

```bash
./gradlew clean build
./gradlew test
```

Windows 使用：

```bat
gradlew.bat clean build
gradlew.bat test
```

成功后，插件位于 `build/libs/<插件名称>-<工程版本>.jar`。以 `SkyGarden` 为例：

```text
build/libs/SkyGarden-1.0.0.jar
```

部署步骤：

1. 停止 Paper / Bukkit 测试服，把 JAR 放入 `plugins/`。
2. 共享模式额外放入 `TabooLibProvider-6.5.1.jar`；内嵌模式不放 Provider。
3. 完整启动服务器，不要用热重载代替首次验收。
4. 控制台确认 TabooLib（共享模式）和业务插件均已启用。
5. 在游戏或控制台执行生成的命令，例如 `/garden`。
6. 预设命令会发送类似 `你好，小明！` 的问候消息。

可以在构建后快速检查描述文件和类：

```bash
jar tf build/libs/SkyGarden-1.0.0.jar | grep -E 'Entry|Greeting|plugin.yml'
unzip -p build/libs/SkyGarden-1.0.0.jar plugin.yml
```

共享包应声明对 `TabooLib` 的依赖；内嵌包应能在没有 Provider 的测试服上启动。具体版本文件和 Provider 验收步骤见[部署共享 Provider](provider.md)。

## 5. 独立 `taboolib-ioc` 与 `database-ioc` 不是一回事

生成器里的 IoC 是独立的 `taboolib-ioc` 插件，不是框架的 `database-ioc` 模块。两者用途、坐标、注解包和校验任务都不同：

| 项目 | 生成器的独立 IoC | `database-ioc` |
| --- | --- | --- |
| 主要用途 | 在业务插件内注册服务并注入依赖 | 玩家作用域、玩家数据和持久化生命周期 |
| Gradle 插件 | `top.wcpe.taboolib.ioc` `0.2.2` | TabooLib 的数据库模块配置 |
| 运行时版本 | `1.3.2` | 随所用 TabooLib 数据库模块版本 |
| 常用注解 | `top.wcpe.taboolib.ioc.annotation.Service`、`Inject` | `taboolib.expansion.ioc.annotation.Component`、`Resource` |
| 生成器校验 | `verifyTaboolibIoc`、`analyzeTaboolibIocBeans` | 不使用以上两个任务 |
| 数据库能力 | 不负责玩家数据持久化 | 可配合 `database-ptc-object` 保存玩家数据 |

需要玩家数据、`BeanScope.PLAYER`、`PlayerData` 或自动保存时，请阅读[`database-ioc` 指南](../module/database/database-ioc/README.md)，不要因为名称都含有 IoC 就把两套 API 混用。

### 生成器 IoC 示例

启用 IoC 后，模板会应用独立插件，并在 `gradle.properties` 写入：

```properties
iocVersion=1.3.2
```

业务服务使用独立插件的注解：

```kotlin
import top.wcpe.taboolib.ioc.annotation.Service

@Service
class GreetingService {
    fun greet(name: String): String {
        val recipient = name.trim().ifBlank { "朋友" }
        return "你好，$recipient！"
    }
}
```

命令对象不再直接 `GreetingService()`，而是由容器注入：

```kotlin
import top.wcpe.taboolib.ioc.annotation.Inject

object GreetingCommand {
    @field:Inject
    lateinit var service: GreetingService
}
```

模板会自动生成 Bean 索引。不要把这里的 `@Service` 改成 `database-ioc` 的 `@Component`，也不要把 `@field:Inject` 改成 `@Resource` 后期待同一套独立 IoC 校验继续工作。

### IoC 工程的校验任务

IoC 预设的 `build.gradle.kts` 会启用接管和分析失败即失败配置。除了普通测试外，在工程根目录执行：

```bash
./gradlew verifyTaboolibIoc analyzeTaboolibIocBeans
```

这两个任务用于检查独立 `taboolib-ioc` 的接管、Bean 索引和注入关系。非 IoC 预设没有这些任务，这是预期行为，不是构建缺失。

模板的 `GreetingServiceTest.kt` 还会使用 `IocTestContext` 注册服务并初始化容器；因此 IoC 工程可以先用 `./gradlew test` 验证注入前的服务逻辑，再用上面的两个任务检查工程接入。

## 6. 修改已有工程

生成器适合新工程。已有项目不要把整个 ZIP 覆盖进去，建议按下面顺序迁移：

1. 先备份工程和 `gradle.properties`，确认业务插件自己的 `version`。
2. 把 Kotlin、JDK 和框架基线对齐到 Kotlin `2.3.21`、JDK `21`、TabooLib `6.5.1`、Gradle 插件 `3.2.0`。框架版本和 Gradle 插件版本分别配置，不要把业务插件版本改成 `6.5.1`。
3. 共享部署使用 `sharedTabooLib = true`；不能安装前置时使用 `sharedTabooLib = false` 和 `bundleModules = true`。修改共享模式后，按[Provider 升级说明](provider.md#迁移到固定包名)重新构建所有仍使用旧版本化 Kotlin 包名的共享插件。
4. 若要加入独立 IoC，只添加 `id("top.wcpe.taboolib.ioc") version "0.2.2"`，并在 `settings.gradle.kts` 的插件仓库允许 `top.wcpe.taboolib.ioc`，在 `gradle.properties` 写入 `iocVersion=1.3.2`。再复制模板中的 `taboolibIoc { ... }` 配置和注解依赖，不要引入 `database-ioc` 来替代它。
5. 修改 `group` 后，同时移动 `src/main/kotlin`、`src/test/kotlin` 下的目录并更新每个 Kotlin 文件的 `package` 声明。修改 `rootProject.name` 会影响插件名和 JAR 文件名。
6. 逐个检查命令、资源路径、插件描述文件和测试。模板中的 `plugin.yml` 由构建插件生成，已有项目不要同时保留互相冲突的手写描述文件。

一个已有项目改名的最小例子是：

```properties
group=dev.example.garden
version=1.0.0
```

然后把包目录改为 `dev/example/garden`，把命令注解中的名称改为 `garden`，再运行 `./gradlew clean test build`。这里的 `version=1.0.0` 仍然只是业务插件版本。

## 7. 常见排错

| 现象 | 处理顺序 |
| --- | --- |
| 表单无法下载 | 先看红色字段提示。插件名、包名、版本和命令必须符合表单规则；命令不要带 `/`。 |
| 找不到 `top.wcpe.taboolib` 插件 | 检查 `settings.gradle.kts` 的 `pluginManagement`，确认包含 `https://maven.wcpe.top/repository/maven-releases/`，并使用 Gradle 插件 `3.2.0`。普通 `repositories` 不能替代插件仓库。 |
| 找不到 `top.wcpe.taboolib.ioc` 插件 | 只有 IoC 工程需要该插件；确认插件仓库允许 `top.wcpe.taboolib.ioc`，版本为 `0.2.2`。不要只添加 `compileOnly` 注解依赖而漏掉 Gradle 插件。 |
| 共享插件启动时找不到 TabooLib | 确认 Provider 是 `6.5.1`，与业务插件一起放入 `plugins/`，并且服务器中没有混用旧 Provider。 |
| 内嵌插件仍尝试下载文件 | 这是正常现象；内嵌的是框架模块，Kotlin、协程和其他外部运行库仍可能按需下载。 |
| `@field:Inject` 没有注入 | 确认服务类使用 `top.wcpe.taboolib.ioc.annotation.Service`，字段使用独立 IoC 的 `Inject`，并先通过 `verifyTaboolibIoc analyzeTaboolibIocBeans`。不要在构造函数里读取尚未注入的字段。 |
| IoC 校验任务不存在 | 你可能生成了无 IoC 预设，或已有工程尚未应用 `top.wcpe.taboolib.ioc` 插件。无 IoC 工程没有这些任务是预期行为。 |
| `database-ioc` 示例无法直接套用 | 两套 IoC 的注解和生命周期不同。需要玩家数据时按[`database-ioc` 指南](../module/database/database-ioc/README.md)配置对应模块；只需要服务注入时保留独立 `taboolib-ioc`。 |
| 修改插件名称后包名没有变化 | 页面在你手动编辑包名或命令后会保留自定义值；需要重新自动生成时点击“重置”，再填写插件名称。 |
| 服务器识别不到命令 | 检查插件是否真正启用、命令是否使用小写且没有前导 `/`，然后完整重启服务器，不要只依赖热重载。 |

## 8. 提交前检查清单

- [ ] `version` 是业务插件自己的版本，不是 `6.5.1` 的别名。
- [ ] 已决定共享或内嵌，并准备了对应的 Provider 部署方案。
- [ ] 包名没有使用框架或 Bukkit 的保留前缀。
- [ ] 已运行 `./gradlew clean test build`。
- [ ] IoC 工程额外通过 `verifyTaboolibIoc` 和 `analyzeTaboolibIocBeans`。
- [ ] 已在测试服执行生成的示例命令，并确认共享 / 内嵌模式与预期一致。
- [ ] 需要玩家作用域或持久化时，已改读[`database-ioc` 指南](../module/database/database-ioc/README.md)，没有把独立 IoC 与数据库 IoC 混用。
