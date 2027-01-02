# 仓库构建插件

根工程通过 `pluginManagement.includeBuild("build-logic")` 加载独立的 Gradle 构建。根项目应用 `taboolib.build-conventions`、[`taboolib.abi`](abi/README.md) 和 `taboolib.release`。构建插件使用 JDK 21，不向框架或 Provider 的运行时类路径添加依赖，也不参与框架的 Maven 发布。

## 版本规则

- 显式的 `-Pversion` 优先。其次取当前提交上的有效版本标签，再使用有有效标签的提交历史计算开发版本。没有相关历史时回退到 `0.0.0-dev`。
- `buildVersions.headTags` 供现有发布检查使用。ABI 检查和候选清单通过 `buildVersions.previousRelease` 读取第一父提交可达的最高稳定版本。预发布标签不能作为基线，缺少历史时检查失败。
- `buildVersions.revision` 将候选清单绑定到当前提交。远程发布仍由原有工作流和发布前校验控制。

## 构件归属与摘要

`conventions` 从各子模块名为 `maven` 的发布对象读取最终构件，按 `artifactId` 归属。每个坐标必须有唯一的无分类 JAR。ABI 只构建这些主包。发布验收还收集 POM 和源码包，Provider 没有源码包。重复坐标、缺件和无法识别的发布类型都会阻断验收。

`artifacts` 是组合构建内的 Java 库，供构建插件、ABI 检查器、发布验收器和回执库共用。清单使用 UTF-8、LF、正斜杠和按 Maven 相对路径排序的记录。摘要覆盖原始字节。版本、提交、历史基线和交付内容一起绑定到本轮验收。

## 发布验收

[`taboolib.release`](release/src/main/groovy/taboolib.release.gradle) 保留 `-Pversion`、`-PreleaseDir` 和 `-PreleaseRehearsal`。版本与目录在同一轮中必须保持一致。验收器和协议库作为插件资源提供，兼容入口 `releaseToolsClasses` 负责准备独立 JVM 所需的两个 JAR。工作流只调用以下 Gradle 任务。

| 阶段 | 任务与输入 |
| --- | --- |
| 组装 | `stageRelease` 生成候选包和清单。`verifyStagedRelease` 自动执行组装并回读清单，需要新目录。 |
| 实机 | `verifyRelease` 验证服务端与回执并生成脱敏证明。 |
| 交接 | `verifyReleaseHandoff` 验证归档清单、证明及附件。正式上传前 `preflightRelease` 还会检查远端坐标空位。两者和实机验收都会先运行 `checkReleaseInputs`。 |
| 交付 | `publishCandidate` 配合 `-PreleaseRehearsal` 仅写入工作目录的 `delivery` 仓库。正式发布由标签工作流控制。 |
| 回读 | 预演使用 `verifyRehearsalDelivery`，正式交付使用 `verifyPublishedRelease`。两者均重新验证交接并逐件比对，不触发上传。 |

[回执协议](release-receipt/src/main/java/taboolib/release/ReleaseReceipt.java) 由验收器与共享回归驱动共同使用。后者通过组合构建引入本地库，不需要先发布协议。参见[完整预演流程](../docs/ARCHITECTURE.md#正式候选验收)。

## 本地检查

在仓库根目录使用 Wrapper。运行全量检查和组装候选前需要完整 Git 历史及发布标签。下列命令按顺序运行，最后一步需要一个新的输出目录。

| 检查 | Linux | Windows PowerShell |
| --- | --- | --- |
| 单独验证插件和 TestKit 场景 | `./gradlew -p build-logic check` | `.\gradlew.bat -p build-logic check` |
| 包含插件检查的全量构建 | `./gradlew build` | `.\gradlew.bat build` |
| 组装并回读本地候选清单 | `./gradlew verifyStagedRelease --no-parallel -PreleaseDir=.tmp/check-release` | `.\gradlew.bat verifyStagedRelease --no-parallel "-PreleaseDir=.tmp/check-release"` |

测试工作流分别在 Windows 和 Linux 执行全量构建、ABI 检查、Provider 成品检查、Incision 本机加载与候选校验。每个平台独立报告。两个平台通过后再核对候选集合与内容。

`verifyStagedRelease` 会执行 `stageRelease` 并用已有的 ReleaseGate 核对版本、提交、历史基线、构件路径、数量与 SHA-256。它不启动游戏服、不上传 Maven 或创建 Release。完整发布预演、实机回归及正式发布仍沿用各自工作流。

## 双平台候选对照

测试工作流为 `verifyStagedRelease` 增加 `-PcandidateComparison`。它在原始清单校验通过后另写 `comparison.tsv`。文件只含版本、提交、历史基线、公开构件路径和分类摘要。测试报告不收集候选包、归档内部文件名或源码。两个系统都通过后，`双平台候选对照` 作业先检查版本、提交、历史基线和构件集合是否一致，不一致即失败。

- 对照逐件覆盖主包、源码包和 POM。先比较原始摘要，再比较按条目名排序的类文件和资源内容。Provider 平台补充包也要展开。类文件按字节比对，不能用文本规则处理。
- 仅文本中的 CRLF 与 LF 不同时标为换行差异。解压后的文件名和内容一致时，归档差异可能来自压缩、条目顺序或时间等元数据。其余差异按类文件或资源内容列出，需要单独复核。
- 平台间不要求所有归档字节相同。**正式交付必须逐字节一致**，包括已验收清单、独立重建、上传输入、仓库回读以及对应的 Provider 附件。对照数据不参与验收授权，也不能代替原始 SHA-256。

本地复核时，将同一运行的两个测试报告分别解压到 `.tmp/comparison/test-reports-Linux` 和 `.tmp/comparison/test-reports-Windows`，保留其中的 `build/reports/comparison.tsv`。在仓库根目录运行 `./gradlew -p build-logic :release:compareCandidates`。Windows 使用 `.\gradlew.bat`。
