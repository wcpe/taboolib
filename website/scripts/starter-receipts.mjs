// 回执会原样公开。包括只供查阅的旧版记录在内，均只接受固定字段。
import {isDeepStrictEqual} from 'node:util'
import {canGenerate, componentKey} from './starter-catalog.mjs'
import {compareVersions, digest, parseVersion, validateBaseline} from './starter-versions.mjs'

export const ids = ['embedded', 'embedded-ioc', 'shared', 'shared-ioc']

function exact(value, keys) {
  if (!value || Array.isArray(value) || !isDeepStrictEqual(Object.keys(value).sort(), [...keys].sort())) {
    throw new Error('回执含有未声明字段或缺少字段')
  }
}

export function validateReceipt(entry) {
  exact(entry, ['status', 'components', 'toolchain', 'starter', 'providerSha256', 'paper', 'projects'])
  const {starter, toolchain, projects} = entry
  validateBaseline(entry.components)
  exact(toolchain, ['kotlin', 'coroutines', 'gradle', 'jdk'])
  exact(starter, starter?.patchSha256 === undefined ? ['version', 'sha256'] : ['version', 'sha256', 'patchSha256'])
  exact(projects, ids)
  for (const version of [starter.version, toolchain.kotlin, toolchain.coroutines, toolchain.gradle]) parseVersion(version)
  if (entry.status !== 'verified' || typeof entry.paper !== 'string' || !/^\d+\.\d+\.\d+-\d+$/.test(entry.paper) ||
      typeof toolchain.jdk !== 'string' || !/^\d+$/.test(toolchain.jdk) ||
      ![entry.providerSha256, starter.sha256, ...Object.values(projects)].every(digest) ||
      (starter.patchSha256 !== undefined && !digest(starter.patchSha256))) {
    throw new Error('验收状态、工具链或摘要无效')
  }
}

export function mergeHistory(current, ...sources) {
  validateReceipt(current)
  const providers = new Map([[current.components.taboolib, current.providerSha256]])
  const result = []
  for (const source of sources) {
    if (!Array.isArray(source)) throw new Error('历史清单格式错误')
    for (const entry of source) {
      validateReceipt(entry)
      const version = entry.components.taboolib
      if (providers.has(version) && providers.get(version) !== entry.providerSha256) throw new Error('同版 Provider 摘要冲突')
      providers.set(version, entry.providerSha256)
      if (!isDeepStrictEqual(current, entry) && !result.some(item => isDeepStrictEqual(item, entry))) result.push(entry)
    }
  }
  return result
}

// PR 中新增、修改或重新开放下载的组合要重跑验收，不能只信任自报的 ZIP 摘要。
export function changedReceipts(current, history, base, oldHistory) {
  const known = [base, ...oldHistory]
  return mergeHistory(current, history).filter(entry => {
    const existed = known.some(item => isDeepStrictEqual(entry, item))
    if (canGenerate(current, entry)) return !existed || !canGenerate(base, entry)
    if (!existed) throw new Error('不能直接导入无法复验的旧模板记录')
    return false
  })
}

// 保留经过可信主线发布的旧推荐。人工维护的历史组合仍以仓库清单为准。
export function retained(current, pinned, prior, manual) {
  const promoted = mergeHistory(current, [pinned], prior)
  return {promoted, history: mergeHistory(current, manual, promoted)}
}

// 新推荐也要能构建清单里仍在使用的旧 IoC。复用目标环境中已经实测的组合。
export function missingRuntimes(current, history) {
  const covered = new Set(history.filter(entry => canGenerate(current, entry)).map(componentKey))
  const versions = new Set(history.map(entry => entry.components.ioc))
  const candidates = []
  for (const ioc of versions) {
    if (compareVersions(ioc, current.components.ioc) >= 0) continue
    const components = {...current.components, ioc}
    if (!covered.has(componentKey({components}))) {
      candidates.push({status: 'candidate', components, providerSha256: current.providerSha256})
    }
  }
  return candidates
}
