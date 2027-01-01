// 同时供静态文档和浏览器使用。只有同一套生成器和工具链能重现的组合才可下载。
export const componentKey = ({components: c}) => [c.taboolib, c.plugin, c.ioc, c.iocPlugin].join('/')
const environment = ({starter: s, toolchain: t, paper}) =>
  [s.version, s.sha256, s.patchSha256, t.kotlin, t.coroutines, t.gradle, t.jdk, paper].join('/')

export const canGenerate = (current, entry) => entry.status === 'verified' && environment(entry) === environment(current)

export function catalog(current, history) {
  const selected = new Set([componentKey(current)])
  const rows = [{entry: current, label: '当前推荐', available: true}]
  const ordered = [...history].sort((a, b) => componentKey(b).localeCompare(componentKey(a), 'en', {numeric: true}))
  for (const entry of ordered) {
    if (entry.status !== 'verified') throw new Error('历史组合缺少验收记录')
    const key = componentKey(entry)
    const available = canGenerate(current, entry)
    if (available && selected.has(key)) continue
    if (available) selected.add(key)
    rows.push({entry, label: available ? '历史实测' : '仅供查阅', available})
  }
  return rows
}

// 构建文档时按测试环境分组，直接用验收记录生成兼容表。
export function compatibilityTable({rows}) {
  const row = cells => ({
    type: 'tableRow',
    children: cells.map(value => ({type: 'tableCell', children: [{type: 'text', value}]})),
  })
  return tree => {
    const index = tree.children.findIndex(node => node.type === 'paragraph' && node.children.length === 1 &&
      node.children[0].url === 'https://taboolib.wcpe.top/docs/compatibility/')
    if (index < 0) return
    const groups = new Map()
    for (const {entry, label} of rows) {
      const {components: c, toolchain: t} = entry
      const context = 'Starter ' + entry.starter.version + ' · Paper ' + entry.paper +
        ' · JDK ' + t.jdk + ' · Gradle ' + t.gradle + ' · Kotlin ' + t.kotlin + ' · 协程 ' + t.coroutines
      if (!groups.has(context)) groups.set(context, [])
      groups.get(context).push(row([label, c.taboolib + ' / ' + c.plugin, c.ioc + ' / ' + c.iocPlugin]))
    }
    const blocks = []
    for (const [value, records] of groups) {
      blocks.push({type: 'paragraph', children: [{type: 'text', value}]}, {
        type: 'table', data: {hProperties: {className: ['starter-matrix']}},
        align: [null, null, null],
        children: [row(['用途', '框架 / 构建插件', 'IoC / 构建插件']), ...records],
      })
    }
    tree.children.splice(index, 1, ...blocks)
  }
}
