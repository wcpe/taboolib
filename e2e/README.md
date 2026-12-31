# 真实服务端测试

日常 `./gradlew build` 编译测试插件并运行常规单测，不启动服务器。独立的「实机测试」工作流可手动选择范围，每日运行一次完整矩阵。Incision 的性能用例另由手动工作流执行。

## 目录

- `harness` 负责启动、发现测试、等待玩家和写入本次结果。
- `probes` 仅在测试插件内编译。NMS、AI 和 Incision 的实机用例不随框架模块或 Provider 发行。
- `templates/folia` 设置多区域测试需要的线程数。

- [`shared-provider`](shared-provider/README.md) 独立构建五个测试插件，检查多消费者隔离、独立包混用、重连、菜单与告示牌。共享用例有单独的「共享 Provider 实机回归」工作流，不计入下表的 24 个直连场景。代理平台单独验证启动和插件交互。

## 本地执行

使用 JDK 21 构建。在隔离的测试环境中运行，先向临时 Maven 仓库发布当前提交的框架和模块，再运行场景。服务端是独立进程，需通过 `MAVEN_REPO_LOCAL` 指向同一仓库，避免读到用户目录中的同版本旧包。请串行执行。

```bash
export MC_TESTKIT_E2E_SERVER_TEMPLATE_DIR="$PWD/e2e/templates/paper"
export MAVEN_REPO_LOCAL="$PWD/.tmp/e2e-maven"
export TABOOLIB_CACHE_ROOT="$PWD/.tmp/e2e-cache"
./gradlew publishToMavenLocal -PdevLocal -Dmaven.repo.local="$MAVEN_REPO_LOCAL"
./gradlew :e2e:harness:e2eFull1211WithBot -Dmaven.repo.local="$MAVEN_REPO_LOCAL" --no-parallel
```

mc-testkit 0.28.0 负责准备后端和校验结果。玩家场景显式使用 mcbot v0.35.0，无需安装 Node 或 Go。可用 `-PmcbotBin=/绝对路径/mcbot` 指定同版本发行文件。首次执行需要下载服务端、原版运行库和机器人，相关平台与版本须有对应的可用构件。

| 工作流范围 | 对应的 `:e2e:harness:` 任务 | 覆盖 |
| --- | --- | --- |
| `quick` | `e2eFull1211WithBot`、`e2eFoliaThreadModelWithBot` | Paper 1.21.1 与 Folia 1.20.1 原生玩家交互 |
| `smoke` | `e2eMatrixNmsSmokeOnly` | 20 个 Paper 版本的无人服检查 |
| `paper` | 上述无人服矩阵、`e2eFull1201WithBot`、`e2eFull1211WithBot` | Paper 矩阵及两个玩家场景 |
| `folia` | `e2eFoliaThreadModelWithBot`、`e2eFoliaMultiRegion` | 玩家线程归属、Kether 续体、生命周期、多区域竞争及迁移 |
| `all` | `paper` 与 `folia` 的并集 | 24 个场景 |

无人服矩阵的版本列表由 [构建脚本](harness/build.gradle.kts) 维护。可以用 `e2eSmoke1201` 等任务单独验证。矩阵内的 `e2eMatrixNms` 和 `e2eMatrixNmsSmokeOnly` 都仅跑无人服；原生玩家场景独立声明。当前原生机器人支持协议 763 和 767，原先使用脚本机器人的 1.18.2、1.19.4、1.20.6、1.21.8 仍有无人服验证，不能据此推断这些版本的玩家交互通过。

旧版 Paper 需要设置 `MC_TESTKIT_JAVA_HOME_1_12` 至 `MC_TESTKIT_JAVA_HOME_1_16` 对应的 Java 8 目录，1.17–1.19 选择 Java 17，26.x 选择 Java 25。可用 `MC_TESTKIT_E2E_PAPER_JAR` 或 `MC_TESTKIT_E2E_FOLIA_JAR` 指定单个版本的本地服务端，跑多版本矩阵前请取消固定的 JAR 路径。

## 判定

每个场景只认 `harness/build/mc-testkit/results/<场景>.properties` 中的本次回执和 Gradle 任务状态。服务端断言出错、必需类缺失、无有效断言、等待超时或客户端回执不符均失败。无人服提前跳过明确依赖在线玩家的检查。玩家场景要求 mcbot 收到当次就绪通知和实际动作栏消息，再切换快捷栏并发送确认命令，服务端检查实际槽位。工作流摘要只展示场景、状态与计数。

需要排查时，在隔离目录查看服务端的 `plugins/TabooLibE2E/result.json`。该文件包含异常详情，不要原样上传。
