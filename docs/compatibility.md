# 版本组合与升级

新工程使用 [Starter](/starter/) 默认推荐的整套版本。维护旧工程时，先查框架版本和 Gradle 构建插件版本，再对照 IoC 和工具链。框架、构建插件、业务插件分别发布，版本号相互独立。

[独立 Starter 0.1.0](https://github.com/wcpe/taboolib-starter/tree/v0.1.0) 默认使用框架 6.4.4 和构建插件 3.0.0。这一组的四个预设 ZIP 已与[上游发行附件](https://github.com/wcpe/taboolib-starter/releases/tag/v0.1.0)逐个核对，SHA-256 一致。本站可以对同一模板按组合覆盖版本。维护已下载的工程时，请以工程实际使用的版本为准。

## 验证过的组合

[查看在线兼容表](https://taboolib.wcpe.top/docs/compatibility/)

[当前推荐清单](https://github.com/wcpe/taboolib/blob/main/website/static/starter-versions.json)和[历史实测记录](https://github.com/wcpe/taboolib/blob/main/website/static/starter-compatibility.json)包含生成器、Provider 和四个 ZIP 的摘要。仓库记录对应所在提交，在线站点可能已验证更新的正式版本。查看[线上推荐清单](https://taboolib.wcpe.top/starter-versions.json)可核对实际版本。

- **当前推荐**适合新工程。**历史实测**用于复现已有工程，可在 Starter 中整套选择。若生成器、工具链或测试环境已经改变，旧记录标为**仅供查阅**，需要重新验收后才能下载。
- **共享**使用表内同版 Provider，服务端只放一份。**内嵌**不需要 Provider。只有勾选独立 IoC 时才引入表中的 IoC 运行时和构建插件。
- 表中每行都覆盖共享、内嵌和这两种模式分别开启 IoC 的工程。验收逐个构建并检查产物，使用真实 Paper 测试启用、示例命令和服务注入。每张表上方是对应的测试环境，Paper 末尾数字为构建号。
- 这些结果只覆盖对应的 Starter 示例。跨版本 Provider、自定义模块、独立按需包、回退包、Folia 和代理平台，都需要按实际部署另做验证。未列出的组合尚无这里要求的完整验证记录。

## 旧工程先看这里

| 现有工程 | 建议 |
| --- | --- |
| 6.5.x 共享包，使用 3.1.0 构建插件 | 可保留原有 `env`、`version` 写法。需要一次输出共享版和内嵌版时，参考 [3.2.0 打包配置](gradle-dsl.md)。 |
| 6.4.7 与 3.0.2 | 这是[旧版接入示例](https://github.com/wcpe/taboolib-gradle-plugin/tree/v3.0.2)，使用通用 Provider 和版本化运行库包名。切换到固定包名时要重建旧共享消费者。 |
| 6.4.5、6.4.6 | Bukkit 与 Velocity 按平台分包，先核对[旧版附件](provider.md#正式版-645-和-646-仍按平台分发)，再安排升级。 |
| 6.4.0 至 6.4.4 | 使用对应版本的 Bukkit 附件。即使发行页另有代理平台的附件，这里的验收也仅覆盖 Paper。 |
| 独立包与自带引导的回退包 | 更新自身框架依赖并重打业务插件。替换服务端 Provider 无法更新包内的引导代码。 |

6.4 系列的共享组合使用版本化包名，6.5 系列的配套组合使用固定包名。从版本化包名迁移到固定包名时，按[迁移步骤](provider.md#迁移到固定包名)一起更换共享消费者与 Provider。完成后至少执行一次实际业务操作。需要回滚时恢复原先整套文件。框架主线中尚未发布的行为参见[正式版和主线统计差异](minecraft-tools.md#metricsbstats-自定义图表)。
