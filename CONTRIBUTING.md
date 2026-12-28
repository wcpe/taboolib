# 贡献指南

这里维护的是 [wcpe/taboolib](https://github.com/wcpe/taboolib)。如果不确定问题出在哪一层，先对照[架构文档](./docs/ARCHITECTURE.md)查找模块入口。

## 从问题开始

1. 搜索[已有议题](https://github.com/wcpe/taboolib/issues)，有相同问题时补充复现条件。新问题请按[缺陷、功能建议或文档问题](https://github.com/wcpe/taboolib/issues/new/choose)选择表单。涉及安全风险时请按[安全报告指南](./SECURITY.md)私下反馈。
2. 从最新的 `main` 新建分支。没有仓库写权限时，先将仓库派生到自己的账号。每个 PR 聚焦一个问题，提交前移除临时文件、凭证和个人数据。
3. 选用下方与改动相关的验证命令。向 `main` 提交 PR，说明原有行为、变更后的行为和验证结果。未运行的检查请注明原因。

## 修改代码

- 跨平台模块通过 `common-platform-api` 访问平台能力。新增需要初始化的模块时，在模块资源目录的 `META-INF/taboolib/extra.properties` 中声明入口。
- 修改 Folia 调度时保留旧 Bukkit 行为。操作实体或方块时按归属调用 `submitEntityOwned` 或 `submitLocationOwned`，需要返回值时使用对应的 `supply` 方法。
- 用 JUnit 5 直接断言返回值、异常、状态或回调参数。需要观察副作用时可注入内存中的记录器。禁止扫描源码、Markdown、YAML 或构建脚本来断言实现，禁止给全局日志器挂处理器匹配日志，禁止替换 `System.out` 或 `System.err` 抓取输出。

## 在仓库根目录验证

使用 JDK 21 和仓库自带的 Gradle Wrapper。一次只启动一条 Gradle 命令。以修改 `common` 模块的生命周期为例，可先跑一个测试类，再跑整个模块。

```bash
./gradlew :common:test --tests taboolib.common.platform.PluginLifecycleTest
./gradlew :common:test
```

跨模块改动可以复现 [PR 的 Gradle 步骤](https://github.com/wcpe/taboolib/blob/main/.github/workflows/test.yml)。

```bash
./gradlew ciUnitTest classes :provider:providerJar :module:incision:verifyNative --no-daemon --parallel --max-workers=6
```

`ciUnitTest` 选取有测试源码的项目，`classes` 检查主代码编译。主分支将 `ciUnitTest` 换成 `test`。CI 还会单独检查 Provider 包内的资源。单测报告位于各模块的 `build/reports/tests/test/index.html`。

涉及真实服务端行为时，参考 [E2E 工程](https://github.com/wcpe/taboolib/tree/main/userspace/e2e-harness)选择 Paper 或 Folia 场景，并在 PR 写明服务端版本和实测结果。默认单测不会启动服务端。

修改文档或站点时，按 [站点配置](https://github.com/wcpe/taboolib/blob/main/website/package.json)准备 Node.js 和 pnpm。安装依赖后构建并检查受影响页面的链接与示例。浏览器测试默认使用 Chrome，其他 Chromium 安装路径见[站点维护说明](website/README.md)。

```bash
pnpm --dir website install --frozen-lockfile
pnpm --dir website typecheck
pnpm --dir website build
pnpm --dir website test
```

文档工作流在 PR 中验证站点并保存可下载的预览包。合入 `main` 后自动部署到[文档站](https://taboolib.wcpe.top/)。维护者也可以从 `main` 手动发布已验证的 PR 版本，这会覆盖正式站。

## 提交与评审

使用简体中文编写说明和代码注释。提交标题采用 `类型(模块): 中文描述`，类型和模块名使用小写英文，模块名可省略，末尾不加句号。例如 `fix(platform): 修复实体卸载时的回调顺序`。正文说明改动原因和要点。讨论和评审时请遵守[行为准则](./CODE_OF_CONDUCT.md)。
