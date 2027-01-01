# 维护文档站

[TabooLib 文档站](https://taboolib.wcpe.top/) 使用 Docusaurus 3.10.2。修改 [README](../README.md)、指南或模块说明时直接编辑原始 Markdown。站点没有第二套正文。

## 预览和验证

使用 Node.js 22 和 [package.json](https://github.com/wcpe/taboolib/blob/main/website/package.json) 指定的 pnpm 10.32.1。在仓库根目录安装依赖并启动开发服务器。

```bash
cd website
pnpm install --frozen-lockfile
pnpm start
```

停止开发服务器后，在 `website/` 下验证类型和链接并预览生产构建。

```bash
pnpm typecheck
pnpm test:scripts
pnpm build
pnpm test
pnpm serve
```

发布切换和生成器同步测试使用 Node.js 的测试运行器和锁定的归档解析工具，不调用 GitHub。`pnpm test` 使用 Playwright 启动本地生产预览，验证中文检索、结果去重和章节跳转。默认使用已安装的 Chrome，使用其他 Chromium 时可指定路径，例如 `CHROMIUM_PATH=/usr/bin/chromium pnpm test`。

构建时会分词并生成本地搜索索引。请在生产预览中搜索“共享”或“任务链”，打开结果并确认跳转到了对应小节。开发预览只用于检查正文和样式。

## 增加页面

1. 在仓库中合适的位置编写 Markdown。用一级标题命名页面，用相对路径链接其他已收录的 `.md` 文件。指向源码、未收录文件和仓库目录时使用 GitHub 完整网址。
2. 在 [navigation.ts](https://github.com/wcpe/taboolib/blob/main/website/navigation.ts) 对应分组中添加一条记录。填写相对仓库根目录的 `file`、唯一的 `slug` 和侧栏显示名 `label`。例如 `docs/provider.md` 的 `slug` 是 `provider`，对应 `/docs/provider/`。
3. 重新构建。只有清单中的页面会进入文档和搜索范围。文件迁移时保留原有 `slug`，同步修改 Markdown 相对链接。

## Docs Sync 如何发布

[Docs Sync](https://github.com/wcpe/taboolib/actions/workflows/docs-sync.yml) 在发往 `main` 的 PR 上构建站点。类型检查、章节链接和中文搜索测试通过后，运行记录会保留名为 `docs-pr-编号` 的静态站点压缩包。日常推送到 PR 不会改动正式站。下载并解压后，在已安装依赖的 `website/` 目录运行 `pnpm serve --dir <解压目录> --host 127.0.0.1 --port 8000`，再访问 `http://127.0.0.1:8000/`。

文档、网站或工作流改动推送到 `main` 后，工作流自动构建并发布。所有发布均通过 `main` 上的 `github-pages` 环境执行。

### 发布切换时的旧资源

CDN 可能仍在返回缓存的旧页面。即使两次构建使用相同的提交，中文搜索索引和主脚本的文件名也可能变化。自动发布、手动发布 PR 和恢复主站都会从上一次成功发布的 Pages 产物中补齐旧页面所需的带版本号的脚本、样式、许可证和搜索索引。新站的同名文件优先，旧页面、无版本号的索引和其他静态文件不会带回。

资源从被替换时起保留 30 分钟，连续发布不延长这个时间。到期后在下一次部署时清理。因此恢复主站后，原 PR 的版本化文件仍可能通过原网址直接访问。Pages 产物在 Actions 中保留 90 天，若上次产物已过期或被删除，工作流会提示警告并只发布本次构建。

### 手动将 PR 版发布到正式域名

**这会替换所有访客看到的正式站，包括页面脚本。** 发布前请确认 PR 作者、提交和构建产物可信。草稿 PR 也可以发布，操作不会合并 PR。

1. 先确认 PR 仍以 `main` 为目标，最新提交的 Docs Sync 已通过。
2. 进入 [Docs Sync](https://github.com/wcpe/taboolib/actions/workflows/docs-sync.yml)，点击“运行工作流”，分支保持 `main`。在 `pr_number` 输入纯数字编号并运行。
3. 在运行摘要核对提交和来源构建，等部署任务成功后访问正式站。后续推送到 PR 只更新构建产物，需要再次手动发布才能更新线上版本。

如需恢复当前 `main`，在同一入口选择 `main` 并留空编号重新运行。关闭 PR 不会自动回滚。下一次主分支文档部署也会替换当前站点。

也可使用 GitHub CLI。把示例中的 `123` 换成实际 PR 编号。

```bash
gh workflow run docs-sync.yml -R wcpe/taboolib --ref main -f pr_number=123
```

恢复主分支版本时执行以下命令。

```bash
gh workflow run docs-sync.yml -R wcpe/taboolib --ref main
```

工作流只取指定 PR 最新提交对应的成功构建。若产物缺失或过期，请在该 PR 的 Docs Sync 记录中重新运行构建，再手动发布。部署任务不会执行 PR 的构建脚本。

GitHub Pages 的来源应为 GitHub Actions，自定义域名为 `taboolib.wcpe.top`，DNS 的 `taboolib` CNAME 指向 `wcpe.github.io`。如需换域名，同步修改 Pages 设置、DNS、站点配置和静态目录的 CNAME，并在证书签发后核对 HTTPS。详见 [GitHub 自定义域名说明](https://docs.github.com/zh/pages/configuring-a-custom-domain-for-your-github-pages-site/managing-a-custom-domain-for-your-github-pages-site)。

## 维护中文搜索

站点使用 `docusaurus-lunr-search` 在构建时生成中文索引。3.6.0 的搜索框默认按空格切词，导致“任务链”等连续汉字查不到。随仓库提交的 [pnpm 补丁](https://github.com/wcpe/taboolib/tree/main/website/patches) 为支持 `Intl.Segmenter` 的浏览器启用中文分词，按章节合并重复结果，按命中词长度高亮并汉化搜索框。

升级搜索插件时，用生产预览检查中文复合词、英文类名、空结果和章节跳转。如果新版本已经支持相同行为，可同时移除补丁与 `pnpm-workspace.yaml` 中的对应项并更新锁文件。

## 插件生成器

首页和导航栏的「创建插件」指向 [生成器](/starter/)。页面按需加载随站点构建的 `@wcpe/taboolib-starter`，在浏览器中校验字段、预览并下载 ZIP。插件名、作者和包名只用于当前页面，不提交给服务端。

模板、依赖版本和参数校验由 [TabooLib Starter](https://github.com/wcpe/taboolib-starter) 维护。[Starter Sync](https://github.com/wcpe/taboolib/actions/workflows/starter-sync.yml) 每天凌晨 04:37（北京时间，UTC 20:37）检查最新正式版，也可从 `main` 手动运行。定时任务可能延迟。配置了可选的跨仓通知后，Starter 在发布成功时还会主动触发一次检查。

1. 仅接受比当前依赖更新的 `vX.Y.Z` 正式版，校验发布附件 SHA-256、包名、版本和入口。
2. 更新 `website/vendor/` 中的版本包、`package.json` 与 `pnpm-lock.yaml`，按版本创建草稿 PR。从 0.1.0 升级时，在草稿内一并撤下仅适用于该版本的补丁和配置。同一版本已有 PR（含已关闭的 PR）时跳过。只推送了分支时，内容完全相同才补建 PR。
3. 目标仓库需允许 GitHub Actions 创建 PR。若 GitHub 要求批准机器人 PR 的工作流，先批准运行检查。核对 Tests 和 Docs Sync 后，手动以 squash 方式合并，之后由主线部署站点。请勿用 Docs Sync 的手动部署入口代替检查。

在 `website/` 执行 `pnpm typecheck`、`pnpm build` 和 `pnpm test`。下载测试会比对浏览器生成的四种工程与同一预设的 ZIP。用 `pnpm test:scripts` 验证依赖同步和站点切换逻辑。

### 哪组版本会出现在站点

[推荐清单](static/starter-versions.json)的 `components` 记录框架、构建插件、独立 IoC 和 IoC 构建插件，`toolchain` 记录 Kotlin、协程、Gradle Wrapper 和 JDK。`starter` 记录生成器版本、归档和适用补丁的摘要。`providerSha256`、`paper`、`projects` 分别记录正式附件摘要、测试服版本和四个预设 ZIP 的摘要。站点只接受 `verified` 清单。启动和构建前还会用实际安装的生成器重新生成预设并核对摘要。

1. 主线的 Docs Sync 查询四个官方仓库的最新正式发布。仅接受 `vX.Y.Z`，同时检查框架对应的唯一 Provider 附件、上传状态和 SHA-256。候选写在仓库的 `.tmp/` 中，状态为 `candidate`。
2. 与仓库基线和上次成功发布的主线清单比较，拒绝降级。主线清单保存在 Actions 的 `starter-main` 产物中，保留 90 天。首次迁移或记录过期时，公开站点版本仅作为回退下限。无法确认基线时停止发布。定时任务和发布回调没有新组合时跳过部署。
3. 候选与提交中的版本不同，就用文档站锁定的生成器逐个生成、解压、构建四种工程。检查解析到的依赖、测试结果、JAR 元数据、独立 IoC 分析和索引。在两个全新 Paper 实例分别验证带匹配 Provider 的共享包和无 Provider 的内嵌包。两个实例都检查启用、命令返回值和注入的服务实例。
4. 全部通过后才在本次构建目录更新清单及入门示例。构建站点并验证浏览器预览、下载字节和手动接入示例。任一步失败都不部署，原站点继续服务。工作流不直接推送仓库。若要将线上清单同步到仓库，按下方步骤在独立分支验收并提交。
5. PR 使用仓库锁定版本。涉及生成器、清单、验收逻辑或锁文件的改动要通过四工程实测，结果必须与提交的清单一致。PR 不自动发布。升级 Starter 的草稿需要维护者先核对新版本原生支持四项覆盖，再在草稿分支补交实测清单和对应示例。缺少原生能力时保持现有模板，不得把 0.1.0 补丁套用到新版。

### 在本地复验

使用 Node.js 22、pnpm 10.32.1、JDK 21、curl 和 unzip。在独立工作树的仓库根目录执行以下命令。准备测试服需要具备 Minecraft 服务端的使用许可。构建和实服会下载公开依赖。

```bash
pnpm --dir website install --frozen-lockfile
./gradlew :e2e:harness:prepareE2eFull1201 -Pversion=6.5.0-e2e
cd website
node scripts/verify-starter.mjs --pinned
pnpm typecheck
pnpm test:scripts
pnpm build
pnpm test
```

若要验证新发布，改用以下两步替换上面的 `--pinned` 命令。本地以工作树基线为准。验收成功会更新工作树的推荐清单和入门示例。请检查差异，勿提交临时工程或原始日志。

```bash
node scripts/starter-versions.mjs
node scripts/verify-starter.mjs --latest
```

生成器补丁只用于 0.1.0。验收会逐项尝试不同于默认值的版本，核对预览数据和 ZIP 都发生变化。仅检查站点与已有回执是否一致时，用 `node scripts/verify-starter.mjs --check`，无需启动测试服。

### 维护历史兼容组合

新项目默认使用 `static/starter-versions.json`。旧项目可用的组合单独保存在 [历史验收清单](static/starter-compatibility.json)。[兼容表](../docs/compatibility.md)、网站生成器中的选项和浏览器下载测试都读取这两份清单。独立 Starter 发行包的默认版本由上游维护，站点的选择不会改写上游发行包。

新增历史组合时，先按上节准备依赖和 Paper 测试环境。在 `website/` 目录运行以下命令，参数依次为框架、构建插件、独立 IoC、IoC 构建插件。

```bash
node scripts/verify-starter.mjs --record 6.5.0 3.1.0 1.3.2 0.2.2
pnpm typecheck
pnpm test:scripts
pnpm build
pnpm test
```

- 命令逐项读取指定正式标签，检查 Provider 附件，再跑四工程构建和两组实服。成功后只追加历史验收记录，相同记录不会重复保存。失败不会改动推荐或历史清单。
- 提交前核对四份 ZIP、模板和 Provider 摘要。相同框架版本的 Provider 摘要必须一致。模板、补丁、工具链或测试服变化后，旧结果只供查阅。要重新开放下载，使用当前模板重新验收。
- 主线部署时合并上次成功发布的推荐组合与仓库清单，当前推荐始终排在首位。同一组可见版本因补丁变化出现多份记录时，优先展示可重现的一份。自动归档随主线 Actions 产物保留 90 天，长期支持的组合应使用 `--record` 将回执提交到仓库。主线产物过期时，线上清单只用作防降级下限。
- 在 PR 中提交历史清单及确有必要的迁移说明。附上实际构建与实服结论。浏览器会逐个核对可选组合的四种 ZIP 和预览。涉及生成器和清单的 PR 会验收推荐组合，`--replay` 将合并提交与第一父提交比较，对新增、变更及重新开放下载的组合复查正式标签并执行完整验收。整个过程串行执行，首次建立清单耗时较长。

新推荐组合还会逐个核对历史记录中的旧 IoC 运行库。已有相同模板、工具链、框架和构建插件的实测回执时复用记录，缺少时执行四工程构建和两组实服验收。任一失败都会阻止推荐更新。手动变更仓库推荐清单时，先运行 `--pinned`，将补测生成的兼容记录一起提交。

### 检查旧共享插件升级

推荐组合验收时，在相同包名体系内选一套可复现的旧组合。只构建一次旧版共享包和共享 IoC 包，分别放入旧版和目标 Provider 的全新实例，比较业务 JAR 摘要并验证命令和注入。可在准备好测试资源后，从 `website/` 指定两套已验收的组合复验。

```bash
node scripts/verify-starter.mjs --upgrade 6.5.0/3.1.0/1.3.0/0.2.2 6.5.1/3.2.0/1.3.2/0.2.2
```

该命令只测试指定的升级路径，不修改推荐或归档。跨越 6.4 到 6.5 的运行库包名变化时，需要先重打共享消费者。
