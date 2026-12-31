# Claude Code 工作入口

开始前先读 [AGENTS.md](AGENTS.md)，并检查 `.claude/rules/` 中适用的规则。所有对话、输出、代码注释和提交描述使用简体中文。临时文件统一放在仓库根目录的 `.tmp/` 下。

## 从哪里开始

- [项目首页](README.md)介绍框架用途和接入方式。[架构文档](docs/ARCHITECTURE.md)介绍启动链、类加载、平台抽象、共享提供者及验证流程。
- 修改依赖或发布配置时，先核对[项目清单](https://github.com/wcpe/taboolib/blob/main/settings.gradle.kts)、[根构建脚本](https://github.com/wcpe/taboolib/blob/main/build.gradle.kts)和 [Provider 构建脚本](https://github.com/wcpe/taboolib/blob/main/provider/build.gradle.kts)。框架分组为 `top.wcpe.taboolib`，发布版本与消费者使用的 Gradle 插件版本独立。
- 修改跨平台能力时，平台依赖限于 `common-platform-api`。Folia 操作需确认目标归属，保持旧 Bukkit 的行为不变。
- 排查共享部署时，先检查提供者与消费者的模块清单、Kotlin 和协程命名空间，再检查 `TabooLibContext` 绑定。共享框架仍需隔离每个插件的生命周期、资源与服务表。

## 本地验证

使用 JDK 21，在仓库根目录串行执行所需的 Gradle 命令。可先跑受影响模块的测试，再按改动范围选择完整验证。

```bash
./gradlew :common-platform-api:test
./gradlew test
./gradlew check
./gradlew build --parallel --max-workers=6 --profile
```

PR、主线、手动测试和发布前检查统一使用 `build`。其中 `check` 覆盖常规单测、通用提供者成品、`common` 发布坐标和 Incision 原生校验。

端到端测试与文档站构建各自独立，命令见[架构文档](docs/ARCHITECTURE.md)第 8 节。合并方式、版本标签和显式快照版本要求见[协作规范](AGENTS.md)。
