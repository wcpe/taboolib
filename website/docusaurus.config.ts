import path from 'node:path'
import type {Config} from '@docusaurus/types'
import current from './static/starter-versions.json'
import history from './static/starter-compatibility.json'
import {catalog, compatibilityTable} from './scripts/starter-catalog.mjs'
import {sections} from './navigation'

const repo = 'https://github.com/wcpe/taboolib'
const docsRoot = path.resolve(__dirname, '..')
const slugs = new Map(sections.flatMap(({pages}) => pages.map(({file, slug}) => [file, slug] as const)))

const config: Config = {
  title: 'TabooLib',
  tagline: 'Minecraft 跨平台插件开发框架',
  favicon: 'img/logo.svg',
  url: 'https://taboolib.wcpe.top',
  baseUrl: '/',
  trailingSlash: true,
  organizationName: 'wcpe',
  projectName: 'taboolib',
  i18n: {defaultLocale: 'zh-Hans', locales: ['zh-Hans']},
  onBrokenLinks: 'throw',
  markdown: {
    format: 'detect',
    hooks: {onBrokenMarkdownLinks: 'throw'},
    // 给仓库各目录的 README 分配稳定网址，保留 GitHub 上的相对链接和标题。
    async parseFrontMatter({defaultParseFrontMatter, ...params}) {
      const result = await defaultParseFrontMatter(params)
      const file = path.relative(docsRoot, params.filePath).split(path.sep).join('/')
      const slug = slugs.get(file)
      if (slug) result.frontMatter.slug = '/' + slug
      return result
    },
  },
  presets: [
    ['classic', {
      blog: false,
      docs: {
        path: docsRoot,
        beforeDefaultRemarkPlugins: [[compatibilityTable, {rows: catalog(current, history)}]],
        include: [...slugs.keys()],
        routeBasePath: 'docs',
        sidebarPath: './sidebars.ts',
        editUrl: ({docPath}: {docPath: string}) => `${repo}/edit/main/${docPath}`,
      },
      theme: {customCss: './src/css/custom.css'},
    }],
  ],
  plugins: [
    [require.resolve('docusaurus-lunr-search'), {languages: ['zh'], disableVersioning: true}],
  ],
  themeConfig: {
    colorMode: {respectPrefersColorScheme: true},
    navbar: {
      title: 'TabooLib',
      logo: {alt: '', src: 'img/logo.svg'},
      items: [
        {to: '/docs/overview/', label: '文档', position: 'left'},
        {to: '/starter/', label: '创建插件', position: 'left'},
        {to: '/docs/modules/', label: '模块指南', position: 'left'},
        {to: '/docs/provider/', label: '共享部署', position: 'left'},
        {to: '/docs/changelog/', label: '更新日志', position: 'left'},
        {href: repo, label: 'GitHub', position: 'right'},
      ],
    },
    footer: {
      links: [
        {label: '贡献指南', to: '/docs/contributing/'},
        {label: '问题反馈', href: repo + '/issues/new/choose'},
        {label: '安全报告', to: '/docs/security/'},
        {label: 'MIT 许可证', href: repo + '/blob/main/LICENSE'},
      ],
    },
    prism: {additionalLanguages: ['kotlin', 'java', 'bash', 'groovy', 'yaml', 'properties']},
    docs: {sidebar: {hideable: true}},
  },
}

export default config
