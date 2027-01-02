# 仓库构建插件

根工程通过 `pluginManagement.includeBuild("build-logic")` 加载独立的 Gradle 构建。`conventions` 提供 `taboolib.build-conventions`，与 `abi` 提供的 [`taboolib.abi`](abi/README.md) 一起应用于根项目。构建插件使用 JDK 21，不向框架或 Provider 的运行时类路径添加依赖，也不参与框架的 Maven 发布。

## 版本规则

- 显式的 `-Pversion` 优先。其次取当前提交上的有效版本标签，再使用有有效标签的提交历史计算开发版本。没有相关历史时回退到 `0.0.0-dev`。
- `buildVersions.headTags` 供现有发布检查使用。ABI 检查和候选清单通过 `buildVersions.previousRelease` 读取第一父提交可达的最高稳定版本。预发布标签不能作为基线，缺少历史时检查失败。
- `buildVersions.revision` 将候选清单绑定到当前提交。远程发布仍由原有工作流和发布前校验控制。

## 本地检查

在仓库根目录使用 Wrapper。运行全量检查和组装候选前需要完整 Git 历史及发布标签。下列命令按顺序运行，最后一步需要一个新的输出目录。

| 检查 | Linux | Windows PowerShell |
| --- | --- | --- |
| 单独验证插件和 TestKit 场景 | `./gradlew -p build-logic check` | `.\gradlew.bat -p build-logic check` |
| 包含插件检查的全量构建 | `./gradlew build` | `.\gradlew.bat build` |
| 组装并回读本地候选清单 | `./gradlew verifyStagedRelease --no-parallel -PreleaseDir=.tmp/check-release` | `.\gradlew.bat verifyStagedRelease --no-parallel "-PreleaseDir=.tmp/check-release"` |

测试工作流分别在 Windows 和 Linux 执行全量构建、ABI 检查、Provider 成品检查、Incision 本机加载与候选校验。每个平台独立报告。验收各自的实际构件，未要求不同平台生成的全部 JAR 摘要一致。

`verifyStagedRelease` 会执行 `stageRelease` 并用已有的 ReleaseGate 核对版本、提交、历史基线、构件路径、数量与 SHA-256。它不启动游戏服、不上传 Maven 或创建 Release。完整发布预演、实机回归及正式发布仍沿用各自工作流。
