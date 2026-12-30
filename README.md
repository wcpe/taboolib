# TabooLib

<p>
  <a href="https://github.com/wcpe/taboolib/releases/latest"><img src="https://img.shields.io/github/v/release/wcpe/taboolib?label=TabooLib&amp;color=1b58da" alt="TabooLib 正式版" height="20" loading="lazy" /></a>&nbsp;<a href="https://github.com/wcpe/taboolib-gradle-plugin/releases/latest"><img src="https://img.shields.io/github/v/release/wcpe/taboolib-gradle-plugin?label=Gradle%20%E6%8F%92%E4%BB%B6&amp;color=315585" alt="Gradle 插件正式版" height="20" loading="lazy" /></a>
  <a href="https://github.com/wcpe/taboolib/actions/workflows/test.yml?query=branch%3Amain+event%3Apush"><img src="https://github.com/wcpe/taboolib/actions/workflows/test.yml/badge.svg?branch=main&amp;event=push" alt="主线测试状态" height="20" loading="lazy" /></a>&nbsp;<a href="https://github.com/wcpe/taboolib/actions/workflows/docs-sync.yml?query=branch%3Amain+event%3Apush"><img src="https://github.com/wcpe/taboolib/actions/workflows/docs-sync.yml/badge.svg?branch=main&amp;event=push" alt="主线 Docs Sync 状态" height="20" loading="lazy" /></a>
</p>

TabooLib 是面向 Minecraft Java 版服务端的跨平台插件开发框架。用 Kotlin 或 Java 编写插件，通过统一的命令、事件和调度接口支持 Bukkit、Folia、BungeeCord、Velocity 和 AfyBroker。

TabooLib is a cross-platform Kotlin and Java framework for Minecraft server plugins. It provides common APIs for commands, events and scheduling across Bukkit, Folia, BungeeCord, Velocity and AfyBroker.

[文档站](https://taboolib.wcpe.top/) · [快速开始](docs/getting-started.md) · [部署 Provider](docs/provider.md) · [下载正式版](https://github.com/wcpe/taboolib/releases/latest) · [更新日志](CHANGELOG.md)

## 从哪里开始

[WCPE 版框架](https://github.com/wcpe/taboolib)与 Gradle 插件独立发布。入门示例使用 [TabooLib 6.4.7](https://github.com/wcpe/taboolib/releases/tag/v6.4.7) 和 [Gradle 插件 3.0.2](https://github.com/wcpe/taboolib-gradle-plugin/releases/tag/v3.0.2)。Kotlin `2.3.21` 和协程 `1.8.1` 与 通用 Provider 6.4.7 保持一致。

- **开发插件**　跟随[入门示例](docs/getting-started.md)配置 Gradle，在 Paper 上验证[业务入口](#一个最小的业务入口)，再按需查阅[模块指南](#模块指南)。
- **部署插件**　示例默认生成 Bukkit 共享瘦包，依赖名为 `TabooLib` 的前置插件。下载 [TabooLibProvider-6.4.7.jar](https://github.com/wcpe/taboolib/releases/download/v6.4.7/TabooLibProvider-6.4.7.jar)，与业务插件一起放进服务端的 `plugins/`。其他平台和升级步骤见 [Provider 部署指南](docs/provider.md)。
- **发布独立包**　在业务工程的 `env` 中设置 `sharedTabooLib = false` 和 `bundleModules = true`，再在未安装 Provider 的测试服验证。
- **维护框架**　先了解[模块分层与启动过程](docs/ARCHITECTURE.md)，再[构建框架](#构建框架)并按[贡献指南](CONTRIBUTING.md)选择测试。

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

Gradle 插件 ID 为 `top.wcpe.taboolib`，框架模块坐标形如 `top.wcpe.taboolib:common:6.4.7`。业务代码继续使用 `taboolib.*` 包名。

## 模块指南

- [引导与生命周期](common/README.md) · [任务链](module/basic/basic-submit-chain/README.md)
- [玩家数据](module/database/database-player/README.md) · [玩家作用域与依赖注入](module/database/database-ioc/README.md)
- [多方块结构](module/minecraft/minecraft-multiblocks/README.md) · [Incision](module/incision/README.md)

## 构建框架

在仓库根目录使用 JDK 21 和自带的 Gradle Wrapper，按需逐条执行。

```bash
./gradlew :common:test
./gradlew test
./gradlew :provider:providerJar
```

当前源码将 Bukkit（含 Folia）、BungeeCord、Velocity 和 AfyBroker 共用的 `TabooLibProvider-<版本>.jar` 输出到 `provider/build/libs/`。从 6.4.7 起，每个版本仅需下载一份 Provider。跨模块验证、真实服务端测试和文档站预览分别见[贡献指南](CONTRIBUTING.md)、[架构文档](docs/ARCHITECTURE.md)和[站点维护说明](website/README.md)。

## 参与项目

请先阅读[行为准则](CODE_OF_CONDUCT.md)。遇到普通缺陷、功能需求或文档错误时，请使用[议题表单](https://github.com/wcpe/taboolib/issues/new/choose)。涉及安全问题时，请按[安全报告指南](SECURITY.md)使用[私密漏洞报告](https://github.com/wcpe/taboolib/security/advisories/new)。

项目以 [MIT 许可证](https://github.com/wcpe/taboolib/blob/main/LICENSE)发布。感谢 [TabooLib 上游项目](https://github.com/TabooLib/TabooLib)和[所有贡献者](https://github.com/wcpe/taboolib/graphs/contributors)。
