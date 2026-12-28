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
pnpm build
pnpm test
pnpm serve
```

`pnpm test` 使用 Playwright 启动本地生产预览，验证中文检索、结果去重和章节跳转。默认使用已安装的 Chrome，使用其他 Chromium 时可指定路径，例如 `CHROMIUM_PATH=/usr/bin/chromium pnpm test`。

构建时会分词并生成本地搜索索引。请在生产预览中搜索“共享”或“任务链”，打开结果并确认跳转到了对应小节。开发预览只用于检查正文和样式。

## 增加页面

1. 在仓库中合适的位置编写 Markdown。用一级标题命名页面，用相对路径链接其他已收录的 `.md` 文件。指向源码、未收录文件和仓库目录时使用 GitHub 完整网址。
2. 在 [navigation.ts](https://github.com/wcpe/taboolib/blob/main/website/navigation.ts) 对应分组中添加一条记录。填写相对仓库根目录的 `file`、唯一的 `slug` 和侧栏显示名 `label`。例如 `docs/provider.md` 的 `slug` 是 `provider`，对应 `/docs/provider/`。
3. 重新构建。只有清单中的页面会进入文档和搜索范围。文件迁移时保留原有 `slug`，同步修改 Markdown 相对链接。

## Docs Sync 如何发布

[Docs Sync](https://github.com/wcpe/taboolib/actions/workflows/docs-sync.yml) 在发往 `main` 的 PR 中用只读权限检查类型、构建页面、校验站内链接并用浏览器验证搜索。PR 不上传 Pages 产物，没有部署权限。

文档、网站或工作流改动推送到 `main` 后，构建任务才会上传 `website/build/`。独立的部署任务使用 `github-pages` 环境发布。部署失败时请检查该次运行的构建与部署记录。

GitHub Pages 的来源应为 GitHub Actions，自定义域名为 `taboolib.wcpe.top`，DNS 的 `taboolib` CNAME 指向 `wcpe.github.io`。如需换域名，同步修改 Pages 设置、DNS、站点配置和静态目录的 CNAME，并在证书签发后核对 HTTPS。详见 [GitHub 自定义域名说明](https://docs.github.com/zh/pages/configuring-a-custom-domain-for-your-github-pages-site/managing-a-custom-domain-for-your-github-pages-site)。

## 维护中文搜索

站点使用 `docusaurus-lunr-search` 在构建时生成中文索引。3.6.0 的搜索框默认按空格切词，导致“任务链”等连续汉字查不到。随仓库提交的 [pnpm 补丁](https://github.com/wcpe/taboolib/tree/main/website/patches) 为支持 `Intl.Segmenter` 的浏览器启用中文分词，按章节合并重复结果，按命中词长度高亮并汉化搜索框。

升级搜索插件时，用生产预览检查中文复合词、英文类名、空结果和章节跳转。如果新版本已经支持相同行为，可同时移除补丁与 `pnpm-workspace.yaml` 中的对应项并更新锁文件。
