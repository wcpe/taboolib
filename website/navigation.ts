// 这里同时决定哪些 Markdown 会公开、页面地址和侧栏顺序。
export const sections = [
  {
    label: '开始使用',
    pages: [
      {file: 'README.md', slug: 'overview', label: '项目概览'},
      {file: 'docs/starter.md', slug: 'starter', label: '用生成器创建插件'},
      {file: 'docs/compatibility.md', slug: 'compatibility', label: '版本组合与升级'},
      {file: 'docs/getting-started.md', slug: 'getting-started', label: '手动配置第一个插件'},
      {file: 'docs/gradle-dsl.md', slug: 'gradle-dsl', label: 'Gradle DSL 配置参考'},
      {file: 'docs/gradle-projects.md', slug: 'gradle-projects', label: '多模块与复合构建'},
      {file: 'docs/provider.md', slug: 'provider', label: '部署共享 Provider'},
      {file: 'docs/modules.md', slug: 'modules', label: '模块选型与安装'},
    ],
  },
  {
    label: '插件开发',
    pages: [
      {file: 'common/README.md', slug: 'modules/common', label: '引导与生命周期'},
      {file: 'docs/commands-events.md', slug: 'modules/commands-events', label: '命令与事件'},
      {file: 'docs/configuration.md', slug: 'modules/configuration', label: '配置与重载'},
      {file: 'docs/chat-i18n.md', slug: 'modules/chat-i18n', label: '聊天组件与多语言'},
      {file: 'docs/scheduling.md', slug: 'modules/scheduling', label: '调度与 Folia 线程归属'},
      {file: 'module/basic/basic-submit-chain/README.md', slug: 'modules/submit-chain', label: '任务链'},
    ],
  },
  {
    label: '菜单与服务端',
    pages: [
      {file: 'docs/bukkit-ui.md', slug: 'modules/bukkit-ui', label: '物品与箱子菜单'},
      {file: 'docs/bukkit-tools.md', slug: 'modules/bukkit-tools', label: 'Bukkit 工具与插件联动'},
      {file: 'docs/bukkit-nms.md', slug: 'modules/bukkit-nms', label: 'NMS 与版本适配'},
      {file: 'module/minecraft/minecraft-multiblocks/README.md', slug: 'modules/multiblocks', label: '多方块结构'},
      {file: 'docs/minecraft-tools.md', slug: 'modules/minecraft-tools', label: '粒子、统计与跨服通信'},
    ],
  },
  {
    label: '数据存储',
    pages: [
      {file: 'docs/database.md', slug: 'modules/database', label: '关系数据库与持久化'},
      {file: 'module/database/database-player/README.md', slug: 'modules/database-player', label: '玩家数据'},
      {file: 'docs/redis.md', slug: 'modules/redis', label: 'Redis 与玩家缓存'},
      {file: 'module/database/database-ioc/README.md', slug: 'modules/database-ioc', label: '玩家作用域与依赖注入'},
    ],
  },
  {
    label: '脚本与框架进阶',
    pages: [
      {file: 'docs/scripts.md', slug: 'modules/scripts', label: 'Kether、JEXL 与 JavaScript'},
      {file: 'docs/ARCHITECTURE.md', slug: 'architecture', label: '架构与平台适配'},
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
