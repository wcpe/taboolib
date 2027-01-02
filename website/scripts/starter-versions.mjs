// 只解析候选，不直接覆盖站点推荐版本。
import {appendFileSync, mkdirSync, readFileSync, rmSync, writeFileSync} from 'node:fs'
import {dirname, resolve} from 'node:path'
import {fileURLToPath, pathToFileURL} from 'node:url'
import {lastPublished} from './starter-history.mjs'

class ReleaseFailure extends Error {}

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
  if (typeof value !== 'string' || !VERSION.test(value)) throw new Error(`版本必须是 X.Y.Z 正式版本`)
  return value
}

export function parseTag(tag) {
  const match = typeof tag === 'string' && TAG.exec(tag)
  if (!match) throw new Error(`发布标签不是 vX.Y.Z 正式版本`)
  return parseVersion(match[1])
}

export function compareVersions(left, right) {
  const a = parseVersion(left).split('.').map(BigInt)
  const b = parseVersion(right).split('.').map(BigInt)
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

export async function loadRelease(repository, fetchImpl = globalThis.fetch, ref = 'latest') {
  if (typeof fetchImpl !== 'function') throw new Error('当前运行环境不支持 fetch')
  const token = process.env.GH_TOKEN || process.env.GITHUB_TOKEN
  const headers = {
    accept: 'application/vnd.github+json',
    'user-agent': 'wcpe-taboolib-docs-sync',
  }
  if (token) headers.authorization = `Bearer ${token}`
  const response = await fetchImpl(`https://api.github.com/repos/${repository}/releases/${ref}`, {headers})
  if (!response?.ok) throw new Error(`读取 ${repository} 发布信息失败，状态码 ${response?.status ?? '未知'}`)
  return response.json()
}

export const CANDIDATE = resolve(dirname(VERSION_FILE), '../../.tmp/starter-candidate.json')
export const digest = value => typeof value === 'string' && /^[a-f0-9]{64}$/.test(value)
export const readVerified = () => {
  const manifest = JSON.parse(readFileSync(VERSION_FILE, 'utf8'))
  if (manifest.status !== 'verified' || !digest(manifest.providerSha256)) throw new Error('缺少已验证的推荐版本')
  validateBaseline(manifest.components)
  return manifest
}

// 历史组合逐个核对指定的正式标签和附件，仅用于独立复验。
export async function historical(values, fetchRelease = loadRelease) {
  if (values.length !== KEYS.length) throw new Error('须提供四项正式版本')
  const components = validateBaseline(Object.fromEntries(KEYS.map((key, i) => [key, values[i]])))
  let providerSha256
  for (const key of KEYS) {
    const version = components[key]
    const release = await fetchRelease(REPOSITORIES[key], globalThis.fetch, 'tags/v' + version)
    if (releaseVersion(key, release, version) !== version) throw new Error('标签与指定版本不一致')
    if (key === 'taboolib') {
      providerSha256 = /^sha256:([a-f0-9]{64})$/.exec(providerAsset(release, version).digest)?.[1]
      if (!providerSha256) throw new Error('历史 Provider 缺少有效摘要')
    }
  }
  return {status: 'candidate', components, providerSha256}
}

export async function plan(previous, fetchRelease = loadRelease) {
  const releases = {}
  for (const key of KEYS) {
    try {
      releases[key] = await fetchRelease(REPOSITORIES[key])
      releaseVersion(key, releases[key], previous.components[key])
    } catch {
      const tag = releases[key]?.tag_name
      throw new ReleaseFailure(key + (typeof tag === 'string' && TAG.test(tag) ? ' ' + tag : '') + ' 正式版或附件不可用')
    }
  }
  const components = resolveVersions(releases, previous.components)
  const asset = providerAsset(releases.taboolib, components.taboolib)
  const hash = /^sha256:([a-f0-9]{64})$/.exec(asset.digest)?.[1]
  if (!hash || (components.taboolib === previous.components.taboolib && hash !== previous.providerSha256)) {
    throw new ReleaseFailure('Provider ' + components.taboolib + ' 缺少有效摘要或同版本附件发生变化')
  }
  return {status: 'candidate', components, providerSha256: hash}
}

export function comparePublished(candidate, previous, published) {
  const floor = validateBaseline(published.components)
  for (const key of KEYS) {
    if (compareVersions(candidate.components[key], floor[key]) < 0) {
      throw new ReleaseFailure(key + ' ' + candidate.components[key] + ' 低于站点已发布版本 ' + floor[key])
    }
  }
  if (candidate.components.taboolib === floor.taboolib && published.providerSha256 &&
      candidate.providerSha256 !== published.providerSha256) throw new ReleaseFailure('已发布的 Provider 摘要不一致')
  return {
    changed: KEYS.some(key => candidate.components[key] !== floor[key]),
    verify: KEYS.some(key => candidate.components[key] !== previous.components[key]),
  }
}

export function report(text) {
  console.log(text)
  if (process.env.GITHUB_STEP_SUMMARY) appendFileSync(process.env.GITHUB_STEP_SUMMARY, text + '\n\n')
}

if (import.meta.url === pathToFileURL(process.argv[1]).href) {
  try {
    rmSync(CANDIDATE, {force: true})
    const previous = readVerified()
    const candidate = await plan(previous)
    const published = process.env.GITHUB_ACTIONS === 'true' ? await lastPublished(dirname(CANDIDATE)) : previous
    const {changed, verify} = comparePublished(candidate, previous, published)
    mkdirSync(dirname(CANDIDATE), {recursive: true})
    const {promoted = [], ...live} = published
    const prior = live.status === 'verified' ? [live, ...promoted] : []
    writeFileSync(CANDIDATE, JSON.stringify({...candidate, prior}))
    if (process.env.GITHUB_OUTPUT) appendFileSync(process.env.GITHUB_OUTPUT, 'changed=' + changed + '\nverify=' + verify + '\n')
    report('候选版本 ' + JSON.stringify(candidate.components) + (changed ? '，与已发布版本不同' : '，版本无变化'))
  } catch (error) {
    const reason = error instanceof ReleaseFailure ? error.message : '无法核对已发布清单或写入候选'
    report(reason + '，保留原推荐组合')
    process.exitCode = 1
  }
}
