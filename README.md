# TabooLib

<p>
  <a href="https://github.com/wcpe/taboolib/releases/latest"><img src="https://img.shields.io/github/v/release/wcpe/taboolib?label=TabooLib&amp;color=1b58da" alt="TabooLib 正式版" height="20" loading="lazy" /></a>&nbsp;<a href="https://github.com/wcpe/taboolib-gradle-plugin/releases/latest"><img src="https://img.shields.io/github/v/release/wcpe/taboolib-gradle-plugin?label=Gradle%20%E6%8F%92%E4%BB%B6&amp;color=315585" alt="Gradle 插件正式版" height="20" loading="lazy" /></a>
  <a href="https://github.com/wcpe/taboolib/actions/workflows/test.yml?query=branch%3Amain+event%3Apush"><img src="https://github.com/wcpe/taboolib/actions/workflows/test.yml/badge.svg?branch=main&amp;event=push" alt="主线测试状态" height="20" loading="lazy" /></a>&nbsp;<a href="https://github.com/wcpe/taboolib/actions/workflows/docs-sync.yml?query=branch%3Amain+event%3Apush"><img src="https://github.com/wcpe/taboolib/actions/workflows/docs-sync.yml/badge.svg?branch=main&amp;event=push" alt="主线 Docs Sync 状态" height="20" loading="lazy" /></a>
</p>

TabooLib 是面向 Minecraft Java 版服务端的跨平台插件开发框架。用 Kotlin 或 Java 编写插件，通过统一的命令、事件和调度接口支持 Bukkit、Folia、BungeeCord、Velocity 和 AfyBroker。

TabooLib is a cross-platform Kotlin and Java framework for Minecraft server plugins. It provides common APIs for commands, events and scheduling across Bukkit, Folia, BungeeCord, Velocity and AfyBroker.

[文档站](https://taboolib.wcpe.top/) · [快速开始](docs/getting-started.md) · [部署 Provider](docs/provider.md) · [下载正式版](https://github.com/wcpe/taboolib/releases/latest) · [更新日志](CHANGELOG.md)

## 从哪里开始

入门示例使用 [TabooLib 6.5.1](https://github.com/wcpe/taboolib/releases/tag/v6.5.1) 和 [Gradle 插件 3.2.0](https://github.com/wcpe/taboolib-gradle-plugin/releases/tag/v3.2.0)。两者独立发布。示例使用的 Kotlin `2.3.21` 和协程 `1.8.1` 与通用 Provider 一致。

**从 6.4.x 或更早的共享版本升级时**，请先按[迁移说明](docs/provider.md#迁移到固定包名)重新打包仍使用版本化 Kotlin 包名的共享插件，再与 Provider 一起停服替换。已采用固定包名的 6.5.0 共享插件可在确认二进制兼容后保留原 JAR。

- **开发插件**　可以[用生成器下载示例工程](docs/starter.md)，也可以[手动配置 Gradle](docs/getting-started.md)。在 Paper 上验证[业务入口](#一个最小的业务入口)后，再按需查阅[模块指南](#模块指南)。
- **部署插件**　示例默认生成 Bukkit 共享瘦包，依赖名为 `TabooLib` 的前置插件。下载 [TabooLibProvider-6.5.1.jar](https://github.com/wcpe/taboolib/releases/download/v6.5.1/TabooLibProvider-6.5.1.jar)，与业务插件一起放进服务端的 `plugins/`。其他平台和升级步骤见 [Provider 部署指南](docs/provider.md)。
- **选择发行包**　用 `packaging(EMBEDDED)` 构建独立版，或用 `packaging(SHARED, EMBEDDED)` 在一次构建中同时生成两种包。部署时二选一。枚举导入与文件名见 [Gradle DSL 配置参考](docs/gradle-dsl.md)。
- **管理多个模块**　用设置插件分配项目角色、复用公共配置，或继续沿用自己的约定插件。详见[多模块与复合构建](docs/gradle-projects.md)。
- **维护框架**　先了解[模块分层与启动过程](docs/ARCHITECTURE.md)，再[构建框架](#构建框架)并按[贡献指南](CONTRIBUTING.md)选择测试。

6.5.1 默认复用同一系统账号下的 Maven 和 Gradle 依赖。需要将缓存限定在单个实例时，在启动服务端前设置 `TABOOLIB_CACHE_MODE=instance`。详见[依赖缓存与多服部署](docs/provider.md#在开发机上复用依赖)。

### 一个最小的业务入口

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

Gradle 插件 ID 为 `top.wcpe.taboolib`，框架模块坐标形如 `top.wcpe.taboolib:common:6.5.1`。业务代码继续使用 `taboolib.*` 包名。

## 模块指南

从[模块选型与安装](docs/modules.md)查找 `install(...)` 组合、适用平台和需要另装的依赖。已经选好模块时，可以直接看例子：

- **插件基础**：[引导与生命周期](common/README.md) · [命令与事件](docs/commands-events.md) · [配置与重载](docs/configuration.md) · [聊天与多语言](docs/chat-i18n.md)
- **调度**：[异步任务与 Folia 线程归属](docs/scheduling.md) · [协程任务链](module/basic/basic-submit-chain/README.md)
- **服务端**：[箱子菜单](docs/bukkit-ui.md) · [Bukkit 工具与插件联动](docs/bukkit-tools.md) · [NMS](docs/bukkit-nms.md) · [多方块结构](module/minecraft/minecraft-multiblocks/README.md) · [粒子、统计与跨服通信](docs/minecraft-tools.md)
- **数据存储**：[关系数据库与持久化](docs/database.md) · [玩家数据](module/database/database-player/README.md) · [Redis](docs/redis.md) · [玩家作用域与依赖注入](module/database/database-ioc/README.md)
- **进阶**：[脚本引擎](docs/scripts.md) · [Incision](module/incision/README.md)

## 查看共享运行时状态

> **主线功能，尚未发布。** 6.5.1 的 Provider 没有下列命令。使用正式版时，请按[安装与验收](docs/provider.md#安装与验收)检查插件和启动日志。

在 Bukkit 系列服务端（包括 Paper 和 Folia）安装共享 Provider 后，输入 `/taboolib` 即可查看运行概况。需要明细时，输入 `/taboolib help` 查看分组帮助，或按 Tab 补全一级子命令。本机控制台省略开头的 `/`。玩家需要 `taboolib.diagnostics` 权限，默认授予管理员。代理端和独立插件不注册此命令。

| 分类 | 命令 | 用途 |
|---|---|---|
| 概况 | `/taboolib` | 查看框架与平台版本、共享插件数、内嵌和补全模块数、缓存模式及启动时远程下载的 JAR 数量 |
| 帮助 | `/taboolib help` | 查看分组帮助 |
| 运行环境 | `/taboolib version` | 查看框架实际运行版本和平台版本 |
| 共享插件 | `/taboolib plugins` | 查看共享消费者及各自声明的框架版本 |
| 模块与缓存 | `/taboolib modules` | 查看内嵌模块和实际按需加载的模块 |
| 模块与缓存 | `/taboolib cache` | 查看缓存模式和启动阶段的 JAR 命中计数 |

消费者卸载后会从列表移除，已加载的模块仍由 Provider 持有。版本不同本身不代表不兼容，无法确认的值显示为“未知”。

命令只读内存快照，不加载新模块、不联网、不检查更新、不写配置，也不上报统计。

## 构建框架

在仓库根目录使用 JDK 21 和自带的 Gradle Wrapper，按需逐条执行。

```bash
./gradlew :common:test
./gradlew build
```

`./gradlew build` 执行常规测试和构件校验，将各平台共用的 `TabooLibProvider-<版本>.jar` 输出到 `provider/build/libs/`。跨模块验证、真实服务端测试和文档站预览分别见[贡献指南](CONTRIBUTING.md)、[架构文档](docs/ARCHITECTURE.md)和[站点维护说明](website/README.md)。

## 参与项目

请先阅读[行为准则](CODE_OF_CONDUCT.md)。遇到普通缺陷、功能需求或文档错误时，请使用[议题表单](https://github.com/wcpe/taboolib/issues/new/choose)。涉及安全问题时，请按[安全报告指南](SECURITY.md)使用[私密漏洞报告](https://github.com/wcpe/taboolib/security/advisories/new)。

项目以 [MIT 许可证](https://github.com/wcpe/taboolib/blob/main/LICENSE)发布。感谢 [TabooLib 上游项目](https://github.com/TabooLib/TabooLib)和[所有贡献者](https://github.com/wcpe/taboolib/graphs/contributors)。
