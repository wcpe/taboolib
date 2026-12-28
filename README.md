# TabooLib

TabooLib 是面向 Minecraft Java 版服务端的跨平台插件开发框架。用 Kotlin 或 Java 编写插件，通过统一的命令、事件和调度接口支持 Bukkit、Folia、BungeeCord、Velocity 和 AfyBroker。

TabooLib is a cross-platform Kotlin and Java framework for Minecraft server plugins. It provides common APIs for commands, events and scheduling across Bukkit, Folia, BungeeCord, Velocity and AfyBroker.

[文档站](https://taboolib.wcpe.top/) · [快速开始](docs/getting-started.md) · [部署 Provider](docs/provider.md) · [下载正式版](https://github.com/wcpe/taboolib/releases/latest) · [更新日志](CHANGELOG.md)

## 从哪里开始

| 你的目标 | 建议步骤 |
| --- | --- |
| 开发第一个插件 | 跟随[入门示例](docs/getting-started.md)配置 Gradle、编写入口，在 Paper 上验证产物。 |
| 为多个插件共享框架 | 按 [Provider 部署指南](docs/provider.md)核对版本，安装前置插件，检查插件加载顺序。 |
| 发布无需前置的插件 | 在业务工程的 `env` 中设置 `sharedTabooLib = false` 和 `bundleModules = true`，再在空白测试服验证。 |
| 维护框架 | 先了解[模块分层与启动过程](docs/ARCHITECTURE.md)，再按[贡献指南](CONTRIBUTING.md)选择测试。 |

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

本仓库维护 [WCPE 版本](https://github.com/wcpe/taboolib)。[Gradle 插件 3.0.0](https://github.com/wcpe/taboolib-gradle-plugin/releases/tag/v3.0.0) 的 ID 为 `top.wcpe.taboolib`，框架模块坐标形如 `top.wcpe.taboolib:common:6.4.3`。两者独立发布，业务代码继续使用 `taboolib.*` 包名。完整仓库配置、Kotlin 与协程版本见[示例工程](docs/getting-started.md)。

默认的 Bukkit 共享瘦包依赖名为 `TabooLib` 的前置插件。使用示例版本时，请从 [v6.4.3 发布页](https://github.com/wcpe/taboolib/releases/tag/v6.4.3) 下载 `TabooLibProvider-6.4.3.jar`，与业务插件一同放入服务端的 `plugins/` 目录。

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

Bukkit Provider 输出到 `provider/build/libs/`。跨模块验证、真实服务端测试和文档站预览分别见[贡献指南](CONTRIBUTING.md)、[架构文档](docs/ARCHITECTURE.md)和[站点维护说明](website/README.md)。

## 参与项目

请先阅读[行为准则](CODE_OF_CONDUCT.md)。遇到普通缺陷、功能需求或文档错误时，请使用[议题表单](https://github.com/wcpe/taboolib/issues/new/choose)。涉及安全问题时，请按[安全报告指南](SECURITY.md)使用[私密漏洞报告](https://github.com/wcpe/taboolib/security/advisories/new)。

项目以 [MIT 许可证](https://github.com/wcpe/taboolib/blob/main/LICENSE)发布。感谢 [TabooLib 上游项目](https://github.com/TabooLib/TabooLib)和[所有贡献者](https://github.com/wcpe/taboolib/graphs/contributors)。
