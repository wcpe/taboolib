// 这里同时决定哪些 Markdown 会公开、页面地址和侧栏顺序。
export const sections = [
  {
    label: '开始使用',
    pages: [
      {file: 'README.md', slug: 'overview', label: '项目概览'},
      {file: 'docs/getting-started.md', slug: 'getting-started', label: '开发第一个插件'},
      {file: 'docs/provider.md', slug: 'provider', label: '部署共享 Provider'},
    ],
  },
  {
    label: '框架与模块',
    pages: [
      {file: 'docs/ARCHITECTURE.md', slug: 'architecture', label: '架构与平台适配'},
      {file: 'common/README.md', slug: 'modules/common', label: '引导与生命周期'},
      {file: 'module/basic/basic-submit-chain/README.md', slug: 'modules/submit-chain', label: '任务链'},
      {file: 'module/database/database-player/README.md', slug: 'modules/database-player', label: '玩家数据'},
      {file: 'module/database/database-ioc/README.md', slug: 'modules/database-ioc', label: '玩家作用域与依赖注入'},
      {file: 'module/minecraft/minecraft-multiblocks/README.md', slug: 'modules/multiblocks', label: '多方块结构'},
      {file: 'module/incision/README.md', slug: 'modules/incision', label: 'Incision 使用指南'},
      {file: 'module/incision/SCOPE-TO-POINTCUT-MIGRATION.md', slug: 'modules/pointcut', label: '迁移到 Pointcut'},
    ],
  },
  {
    label: '项目与社区',
    pages: [
      {file: 'CHANGELOG.md', slug: 'changelog', label: '更新日志'},
      {file: 'CONTRIBUTING.md', slug: 'contributing', label: '贡献指南'},
      {file: 'website/README.md', slug: 'docs-sync', label: '维护文档站'},
      {file: 'CODE_OF_CONDUCT.md', slug: 'code-of-conduct', label: '行为准则'},
      {file: 'SECURITY.md', slug: 'security', label: '安全报告'},
    ],
  },
]
