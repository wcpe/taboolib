// 从四个官方仓库的最新正式版刷新插件生成器依赖版本。
import {appendFileSync, readFileSync, writeFileSync} from 'node:fs'
import {dirname, resolve} from 'node:path'
import {fileURLToPath, pathToFileURL} from 'node:url'

export const KEYS = Object.freeze(['taboolib', 'plugin', 'ioc', 'iocPlugin'])
export const REPOSITORIES = Object.freeze({
  taboolib: 'wcpe/taboolib',
  plugin: 'wcpe/taboolib-gradle-plugin',
  ioc: 'wcpe/taboolib-ioc',
  iocPlugin: 'wcpe/taboolib-ioc-gradle-plugin',
})
export const VERSION_FILE = resolve(dirname(fileURLToPath(import.meta.url)), '..', 'static', 'starter-versions.json')
const VERSION = /^(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$/
const TAG = new RegExp('^v(' + VERSION.source.slice(1, -1) + ')$')
const PROVIDER = version => `TabooLibProvider-${version}.jar`

function sameKeys(value) {
  return Array.isArray(value) && value.length === KEYS.length && KEYS.every(key => value.includes(key))
}

export function parseVersion(value) {
  if (typeof value !== 'string' || !VERSION.test(value)) throw new Error(`版本必须是 X.Y.Z 正式版本：${value ?? ''}`)
  return value
}

export function parseTag(tag) {
  const match = typeof tag === 'string' && TAG.exec(tag)
  if (!match) throw new Error(`发布标签不是 vX.Y.Z 正式版本：${tag ?? ''}`)
  return parseVersion(match[1])
}

export function compareVersions(left, right) {
  const a = parseVersion(left).split('.').map(Number)
  const b = parseVersion(right).split('.').map(Number)
  for (let index = 0; index < a.length; index++) {
    if (a[index] !== b[index]) return a[index] > b[index] ? 1 : -1
  }
  return 0
}

export function validateBaseline(value) {
  if (!value || typeof value !== 'object' || Array.isArray(value) || !sameKeys(Object.keys(value))) {
    throw new Error(`版本基线必须只包含 ${KEYS.join('、')}`)
  }
  return Object.fromEntries(KEYS.map(key => [key, parseVersion(value[key])]))
}

function providerAsset(release, version) {
  const assets = Array.isArray(release?.assets)
    ? release.assets.filter(asset => asset?.name === PROVIDER(version))
    : []
  if (assets.length !== 1 || assets[0].state !== 'uploaded') {
    throw new Error(`框架 v${version} 缺少唯一且上传完成的 ${PROVIDER(version)} 附件`)
  }
  return assets[0]
}

export function releaseVersion(key, release, current) {
  if (!KEYS.includes(key)) throw new Error(`未知版本键：${key}`)
  if (!release || release.draft === true || release.prerelease === true) {
    throw new Error(`${key} 的最新发布不是正式版`)
  }
  const version = parseTag(release.tag_name)
  const baseline = parseVersion(current)
  if (compareVersions(version, baseline) < 0) {
    throw new Error(`${key} 的最新版本 v${version} 低于当前基线 v${baseline}`)
  }
  if (key === 'taboolib') providerAsset(release, version)
  return version
}

export function resolveVersions(releases, baseline) {
  const current = validateBaseline(baseline)
  if (!releases || typeof releases !== 'object' || Array.isArray(releases) || !sameKeys(Object.keys(releases))) {
    throw new Error(`发布数据必须只包含 ${KEYS.join('、')}`)
  }
  return Object.fromEntries(KEYS.map(key => [key, releaseVersion(key, releases[key], current[key])]))
}

export async function loadRelease(repository, fetchImpl = globalThis.fetch) {
  if (typeof fetchImpl !== 'function') throw new Error('当前运行环境不支持 fetch')
  const token = process.env.GH_TOKEN || process.env.GITHUB_TOKEN
  const headers = {
    accept: 'application/vnd.github+json',
    'user-agent': 'wcpe-taboolib-docs-sync',
  }
  if (token) headers.authorization = `Bearer ${token}`
  const response = await fetchImpl(`https://api.github.com/repos/${repository}/releases/latest`, {headers})
  if (!response?.ok) throw new Error(`读取 ${repository} 最新发布失败，状态码 ${response?.status ?? '未知'}`)
  return response.json()
}

export async function refresh({
  file = VERSION_FILE,
  read = path => readFileSync(path, 'utf8'),
  write = (path, data) => writeFileSync(path, data),
  fetchRelease = loadRelease,
} = {}) {
  const baseline = validateBaseline(JSON.parse(String(await read(file))))
  const releases = Object.fromEntries(await Promise.all(
    KEYS.map(async key => [key, await fetchRelease(REPOSITORIES[key])]),
  ))
  const versions = resolveVersions(releases, baseline)
  const changed = KEYS.some(key => versions[key] !== baseline[key])
  if (changed) await write(file, JSON.stringify(versions, null, 2) + '\n')
  return {changed, previous: baseline, versions}
}

function writeGithubOutput(result) {
  if (!process.env.GITHUB_OUTPUT) return
  appendFileSync(process.env.GITHUB_OUTPUT, `changed=${result.changed}\n`)
}

if (import.meta.url === pathToFileURL(process.argv[1]).href) {
  const result = await refresh()
  writeGithubOutput(result)
  console.log(result.changed
    ? `已刷新生成器正式依赖版本：${JSON.stringify(result.versions)}`
    : '四个生成器正式依赖版本均无更新，跳过部署')
}
