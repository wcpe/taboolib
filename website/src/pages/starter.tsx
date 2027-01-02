import React, {useMemo, useState} from 'react'
import Layout from '@theme/Layout'
import Head from '@docusaurus/Head'
import Link from '@docusaurus/Link'
import useIsBrowser from '@docusaurus/useIsBrowser'
import history from '../../static/starter-compatibility.json'
import {catalog, componentKey} from '../../scripts/starter-catalog.mjs'
import starterVersionsData from '../../static/starter-versions.json'
import {createZip, filesFor, validate, type Project, type VersionOverrides} from '@wcpe/taboolib-starter'
import styles from './starter.module.css'

const initial: Project = {
  name: 'MyPlugin', packageName: 'dev.example.myplugin', author: 'WCPE', version: '1.0.0',
  command: 'myplugin', mode: 'shared', ioc: true,
}
const paths = {
  reset: 'M3 11a9 9 0 1 1 2 7M3 4v7h7',
  book: 'M12 6q-4-3-10-1v14q6-2 10 1 4-3 10-1V5q-6-2-10 1v14',
  embedded: 'M12 2 2 7v10l10 5 10-5V7zM2 7l10 5 10-5M12 12v10M7 4.5l10 5',
  shared: 'M12 2 2 7l10 5 10-5zM2 12l10 5 10-5M2 17l10 5 10-5',
  download: 'M12 3v12m-5-5 5 5 5-5M4 15v5h16v-5',
  folder: 'M2 18V5h7l2 3h11v10a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2z',
  file: 'M14 2H5v20h14V7L14 2v5h5M8 12h8m-8 4h6',
  lock: 'M5 10h14v11H5zM8 10V7a4 4 0 0 1 8 0v3M12 14v3',
  check: 'm4 12 5 5L20 6',
  arrow: 'M6 18 18 6M6 6h12v12',
}
function Icon({name}: {name: keyof typeof paths}) {
  return <svg aria-hidden="true" width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round"><path d={paths[name]} /></svg>
}

type Field = 'name' | 'version' | 'author' | 'packageName' | 'command'
const fields: [Field, string, string][] = [
  ['name', '插件名称', 'MyPlugin'], ['version', '插件版本', '1.0.0'],
  ['packageName', '基础包名', 'dev.example.myplugin'],
  ['author', '作者', 'WCPE'], ['command', '示例命令', 'myplugin'],
]
const modes = [
  {key: 'shared', title: '共享模式', hint: '在同一台服务器上复用 Provider'},
  {key: 'embedded', title: '内嵌模式', hint: '框架随插件打包，无需前置'},
] as const

type StarterVersions = Required<VersionOverrides>
const versionKeys = ['taboolib', 'plugin', 'ioc', 'iocPlugin'] as const
function parseStarterVersions(value: unknown): StarterVersions {
  if (!value || typeof value !== 'object') throw new Error('版本配置格式错误')
  const record = value as Record<string, unknown>
  if (!versionKeys.every(key => typeof record[key] === 'string' && record[key])) throw new Error('版本配置不完整')
  return Object.fromEntries(versionKeys.map(key => [key, record[key]])) as StarterVersions
}
if (starterVersionsData.status !== 'verified') throw new Error('生成器需要经过验收的版本清单')
const combinations = catalog(starterVersionsData, history).filter(row => row.available)
const sameIocPlugin = combinations.every(({entry}) =>
  entry.components.iocPlugin === starterVersionsData.components.iocPlugin)

function ProjectPreview({config, valid, starterVersions}: {config: Project; valid: boolean; starterVersions: StarterVersions}) {
  const [view, setView] = useState<'tree' | 'script'>('tree')
  const data = useMemo(() => valid ? filesFor(config, starterVersions) : null, [config, valid, starterVersions])
  const entries = data ? Object.keys(data) : []
  const packagePath = config.packageName.replaceAll('.', '/')
  const rows = [
    ['gradle/wrapper/', 1], ['src/main/kotlin/' + packagePath + '/', 1],
    ...entries.filter(path => path.startsWith('src/main/')).map(path => [path.split('/').pop()!, 2] as const),
    ['src/test/kotlin/', 1], ['build.gradle.kts', 1], ['settings.gradle.kts', 1],
    ['gradle.properties', 1], ['gradlew', 1], ['gradlew.bat', 1], ['README.md', 1],
  ] as const
  return <div className={styles.preview}>
    <div className={styles.tabs}>
      <button type="button" aria-pressed={view === 'tree'} onClick={() => setView('tree')}>目录结构</button>
      <button type="button" aria-pressed={view === 'script'} onClick={() => setView('script')}>构建脚本</button>
      <span>{data ? entries.length + ' 个文件' : '待修正'}</span>
    </div>
    {!data ? <div className={styles.empty}>修正表单后即可预览工程</div> :
      view === 'script' ? <pre className={styles.code} tabIndex={0} aria-label="构建脚本内容">{String(data['build.gradle.kts'])}</pre> :
      <div className={styles.tree} tabIndex={0} aria-label="主要文件">
        <div className={styles.root}><Icon name="folder" />{config.name}/</div>
        {rows.map(([file, level]) => <div key={file} className={level === 2 ? styles.child : styles.item}>
          <Icon name={file.endsWith('/') ? 'folder' : 'file'} />
          <span title={file}>{file}</span>
        </div>)}
      </div>}
  </div>
}

export default function Starter() {
  // React 接管静态页面前，原生控件的变化不会写入用于预览和下载的配置。
  const ready = useIsBrowser()
  const [selection, setSelection] = useState(0)
  const selected = combinations[selection].entry
  const starterVersions = useMemo(() => parseStarterVersions(selected.components), [selected])
  const versions = selected.toolchain
  const [config, setConfig] = useState<Project>(initial)
  const [status, setStatus] = useState<'idle' | 'saved' | 'failed'>('idle')
  const [manual, setManual] = useState({packageName: false, command: false})
  const errors = validate(config)
  const valid = !Object.keys(errors).length
  function update(patch: Partial<Project>) {
    setStatus('idle')
    setConfig(current => ({...current, ...patch}))
  }
  function change(field: Field, value: string) {
    if (field === 'name') {
      const lower = value.toLowerCase()
      update({name: value, ...(!manual.packageName && {packageName: 'dev.example.' + lower}),
        ...(!manual.command && {command: lower})})
    } else {
      if (field === 'packageName' || field === 'command') setManual(prev => ({...prev, [field]: true}))
      update({[field]: value})
    }
  }
  function download() {
    if (!ready || !valid) return
    try {
      const zip = createZip(config, starterVersions)
      const url = URL.createObjectURL(new Blob([zip], {type: 'application/zip'}))
      const link = document.createElement('a')
      link.href = url
      link.download = config.name + '.zip'
      document.body.appendChild(link)
      link.click()
      link.remove()
      window.setTimeout(() => URL.revokeObjectURL(url), 30000)
      setStatus('saved')
    } catch {
      setStatus('failed')
    }
  }
  const shared = config.mode === 'shared'
  const dependencies = [['TabooLib', starterVersions.taboolib], ['Gradle 插件', starterVersions.plugin]]
  if (config.ioc) dependencies.push(['IoC', starterVersions.ioc], ['IoC Gradle 插件', starterVersions.iocPlugin])
  return <Layout>
    <Head>
      <title>创建插件 · TabooLib Starter</title>
      <meta name="description" content="选择内嵌或共享模式，按需启用 IoC，在浏览器中生成可直接构建的 Kotlin 插件工程。" />
    </Head>
    <main className={styles.page}>
      <fieldset className={styles.shell} disabled={!ready}>
        <header className={styles.head}>
          <div>
            <h1>创建插件</h1>
            <p>配置你的 Bukkit / Paper 插件，下载可直接在 IntelliJ IDEA 中打开的 Kotlin 工程。</p>
          </div>
          <Link to="/docs/starter/"><Icon name="book" />入门指南<Icon name="arrow" /></Link>
        </header>
        {/* 静态页也不允许浏览器原生提交表单。 */}
        <div role="form" aria-label="创建插件" aria-busy={!ready} className={styles.columns}>
          <div className={styles.form}>
            <section>
              <div className={styles.heading}>
                <h2>项目信息</h2>
                <button type="button" className={styles.reset} onClick={() => {
                  setManual({packageName: false, command: false})
                  setConfig(initial)
                  setSelection(0)
                  setStatus('idle')
                }}><Icon name="reset" />重置</button>
              </div>
              <div className={styles.fields}>
                {fields.map(([key, label, placeholder]) => <div key={key} className={key === 'packageName' ? styles.full : undefined}>
                  <label htmlFor={'starter-' + key}>{label}</label>
                  <div className={styles.input} data-invalid={Boolean(errors[key])}>
                    {key === 'command' && <span>/</span>}
                    <input id={'starter-' + key} value={config[key]} placeholder={placeholder}
                      autoComplete="off" spellCheck={false} autoCapitalize="none" required
                      aria-invalid={!!errors[key]} aria-describedby={errors[key] ? key+'-error' : undefined}
                      onKeyDown={event => {
                        if (event.key === 'Enter' && !event.nativeEvent.isComposing && !event.repeat) download()
                      }}
                      onChange={event => change(key, event.target.value)} />
                  </div>
                  {errors[key] && <small className={styles.error} id={key+'-error'}>{errors[key]}</small>}
                </div>)}
              </div>
            </section>
            <section>
              <div className={styles.combination}>
                <div className={styles.heading}>
                  <label htmlFor="starter-combination">版本组合</label>
                  <Link to="/docs/compatibility/">兼容与升级说明</Link>
                </div>
                <select id="starter-combination" value={selection} onChange={event => {
                  setSelection(Number(event.target.value))
                  setStatus('idle')
                }}>
                  {combinations.map(({entry, label}, index) =>
                    <option key={componentKey(entry)} value={index}>
                      {label} · {entry.components.taboolib} / {entry.components.plugin}
                      {' · IoC ' + entry.components.ioc}{!sameIocPlugin && ' / ' + entry.components.iocPlugin}
                    </option>)}
                </select>
                <small>框架 / 构建插件 · IoC 构建插件 {starterVersions.iocPlugin}</small>
                {starterVersions.taboolib.startsWith('6.4.') && config.mode === 'shared' &&
                  <small>旧共享包使用版本化包名，勿与 6.5 系列 Provider 混装。</small>}
              </div>
              <h2>打包方式</h2>
              <div role="radiogroup" aria-label="打包方式" className={styles.modes}>
                {modes.map(({key, title, hint}) => <label key={key} className={styles.mode} data-active={config.mode === key}>
                  <input type="radio" name="mode" aria-label={title} value={key} checked={config.mode === key}
                    onChange={() => update({mode: key})} />
                  <span><Icon name={key} />{title}</span>
                  <small>{hint}</small>
                </label>)}
              </div>
              <label className={styles.toggle}>
                <span><strong>启用 IoC 依赖注入</strong>
                  <small>{config.ioc ? '自动生成 Bean 索引，每个插件独立管理自己的服务。' : '直接创建服务对象，工程不引入 IoC 依赖。'}</small>
                </span>
                <input aria-label="启用 IoC 依赖注入" id="starter-ioc" type="checkbox" role="switch"
                  checked={config.ioc} onChange={event => update({ioc: event.target.checked})} />
              </label>
            </section>
          </div>
          <aside className={styles.summary} aria-label="工程预览">
            <ProjectPreview config={config} valid={valid} starterVersions={starterVersions} />
            <div className={styles.dependencies}>
              <div className={styles.heading}>
                <h2>依赖版本</h2>
                <span>JDK {versions.jdk} · Kotlin {versions.kotlin} · Gradle {versions.gradle} · 协程 {versions.coroutines}</span>
              </div>
              <dl>{dependencies.map(([name, version]) => <div key={name}><dt>{name}</dt><dd>{version}</dd></div>)}</dl>
              <div className={styles.notice}>
                <Icon name={shared ? 'shared' : 'embedded'} />
                {shared ? <span>需安装 <a href={'https://github.com/wcpe/taboolib/releases/download/v'+starterVersions.taboolib+'/TabooLibProvider-'+starterVersions.taboolib+'.jar'}>Provider {starterVersions.taboolib}</a>，同服只需一份。</span> :
                  <span>无需安装 Provider，首次启动可能下载运行库。</span>}
              </div>
              <button type="button" onClick={download} className={styles.submit} disabled={!valid}><Icon name="download" />下载工程 ZIP</button>
              <div role="status" className={styles.status}>
                {!ready ? '正在加载生成器，请确保已启用 JavaScript。' :
                  status === 'saved' ? <><Icon name="check" />已生成 {config.name}.zip</> : status === 'failed' ? '生成失败，请重试或更换浏览器。' :
                  <><Icon name="lock" />仅在浏览器中生成，不上传表单内容</>}
              </div>
            </div>
          </aside>
        </div>
      </fieldset>
    </main>
  </Layout>
}
