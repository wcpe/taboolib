// 仅同步入门示例。其他章节（特别是历史版本的行为与实测记录）不随推荐版本改写。
export function examples(file, source, before, after) {
  const pins = record => ({...record.components, ...record.toolchain, starter: record.starter.version})
  const old = pins(before)
  const next = pins(after)
  const keys = Object.keys(old)
  const replace = (match, value) => {
    const matches = keys.filter(key => old[key] === value)
    if (!matches.length) return match
    const values = new Set(matches.map(key => next[key]))
    if (values.size !== 1 || value === '1.0.0') throw new Error('示例版本有歧义，请手动核对')
    return next[matches[0]]
  }
  let section
  return source.split('\n').map(line => {
    if (line.startsWith('## ')) section = line.slice(3)
    if (file === 'README.md' && !line.startsWith('入门示例使用') && !line.startsWith('- **部署插件**')) return line
    if (file === 'docs/getting-started.md' && !['选择版本', '配置构建', '构建和验收', '改为独立包', '常见构建问题'].includes(section)) return line
    return line.replace(/(?<![\d.])(\d+\.\d+\.\d+)(?!\d|\.\d)/g, replace)
      .replace(/(jvmToolchain\(|JDK |Java |JDK `|JDK \/ Gradle Wrapper \| `)(\d+)/g,
        (match, label, value) => value === old.jdk ? label + next.jdk : match)
  }).join('\n')
}
