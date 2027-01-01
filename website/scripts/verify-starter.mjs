// 验收站点安装的生成器及其实际下载包。构建和实服不继承工作流凭据。
import {execFileSync} from 'node:child_process'
import {isDeepStrictEqual} from 'node:util'
import {cpSync, existsSync, mkdirSync, mkdtempSync, readFileSync, renameSync, rmSync, writeFileSync} from 'node:fs'
import {dirname, join} from 'node:path'
import {pathToFileURL} from 'node:url'
import {createZip, filesFor, preset, presets, versions} from '@wcpe/taboolib-starter'
import {CANDIDATE, KEYS, VERSION_FILE, compareVersions, digest, historical, loadRelease, readVerified, report, validateBaseline} from './starter-versions.mjs'
import {canGenerate, componentKey} from './starter-catalog.mjs'
import {changedReceipts, ids, mergeHistory, missingRuntimes, retained} from './starter-receipts.mjs'
import {examples} from './starter-examples.mjs'
import {PAPER, PresetFailure, prepare, run, sha} from '../../e2e/starter/paper.mjs'

class VerificationFailure extends Error {}

const site = dirname(dirname(VERSION_FILE))
const root = dirname(site)
const archive = join(site, 'static/starter-compatibility.json')

const {kotlin, coroutines, gradle, jdk} = versions
const toolchain = {kotlin, coroutines, gradle, jdk}

function generator() {
  const spec = JSON.parse(readFileSync(join(site, 'package.json'))).dependencies['@wcpe/taboolib-starter']
  const version = /^file:vendor\/wcpe-taboolib-starter-(\d+\.\d+\.\d+)\.tgz$/.exec(spec)?.[1]
  if (!version || !isDeepStrictEqual([...presets].sort(), ids)) throw new Error('生成器或预设不匹配')
  const starter = {version, sha256: sha(readFileSync(join(site, spec.slice(5))))}
  if (version === '0.1.0') starter.patchSha256 = sha(readFileSync(join(site, 'patches/@wcpe+taboolib-starter@0.1.0.patch')))
  const project = preset('shared-ioc')
  for (const key of KEYS) {
    const override = {[key]: versions[key] === '9.9.9' ? '8.8.8' : '9.9.9'}
    if (isDeepStrictEqual(filesFor(project), filesFor(project, override)) ||
        sha(createZip(project)) === sha(createZip(project, override))) throw new Error('生成器不支持覆盖 ' + key)
  }
  return starter
}

// 一次站点校验中所有记录使用同一个安装目录，模板能力只需探测一次。
let installed
function inputs(candidate) {
  if (candidate.status !== 'candidate' || !digest(candidate.providerSha256)) throw new Error('候选版本无效')
  if (![kotlin, coroutines, gradle].every(v => typeof v === 'string' && /^\d+\.\d+\.\d+$/.test(v)) ||
      typeof jdk !== 'string' || !/^\d+$/.test(jdk)) throw new Error('工具链版本无效')
  installed ??= generator()
  return {status: 'candidate', components: validateBaseline(candidate.components), toolchain,
    starter: installed, providerSha256: candidate.providerSha256, paper: PAPER}
}

function generate(id, components) {
  const project = preset(id)
  const zip = createZip(project, components)
  return {project, zip, hash: sha(zip)}
}

export function checkVerified(manifest) {
  const expected = inputs({...manifest, status: 'candidate'})
  const projects = Object.fromEntries(ids.map(id => [id, generate(id, expected.components).hash]))
  if (!isDeepStrictEqual(manifest, {...expected, status: 'verified', projects})) {
    throw new Error('生成器、工具链或预设工程与验收记录不一致，请重新联合验收')
  }
}

// 历史组合只用于显式选择。相同框架版本必须指向同一份正式附件。
export function checkCatalog(current, history) {
  checkVerified(current)
  for (const entry of mergeHistory(current, history)) {
    if (canGenerate(current, entry)) checkVerified(entry)
  }
}

export async function verify(candidate, {build, launch, promote, log = report}) {
  const plan = inputs(candidate)
  let stage = '预设'
  const projects = {}
  const jars = {}
  try {
    for (const id of ids) {
      stage = id + ' 生成和构建'
      const data = generate(id, plan.components)
      jars[id] = await build(id, data, plan)
      if (!jars[id]) throw new Error()
      projects[id] = data.hash
      log(stage + '通过')
    }
    for (const mode of ['embedded', 'shared']) {
      stage = mode + ' 和 ' + mode + '-ioc 实服'
      await launch(mode, [jars[mode], jars[mode + '-ioc']], plan)
      log(stage + '通过')
    }
    stage = '更新推荐版本'
    const result = {...plan, status: 'verified', projects}
    checkVerified(result)
    await promote(result)
  } catch (error) {
    if (error instanceof VerificationFailure) throw error
    if (error instanceof PresetFailure && ids.includes(error.id)) stage = error.id + ' 实服'
    throw new VerificationFailure(stage + '失败，保留原推荐组合')
  }
}

function buildProject(work, env, id, {project, zip}, plan, cache = work) {
  const folder = join(work, id)
  mkdirSync(folder)
  const file = join(folder, 'project.zip')
  writeFileSync(file, zip)
  const names = execFileSync('unzip', ['-Z1', file], {env, encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore']})
  const expected = Object.keys(filesFor(project, plan.components)).map(name => project.name + '/' + name)
  if (!/^[A-Za-z]+$/.test(project.name) || expected.some(p => p.includes('..') || p.includes('\\')) ||
      !isDeepStrictEqual(names.trimEnd().split('\n').sort(), expected.sort())) throw new Error()
  run('unzip', ['-q', file], folder, env)
  const dir = join(folder, project.name)
  const local = join(work, 'plan.json')
  writeFileSync(local, JSON.stringify(plan))
  const buildEnv = {...env, STARTER_PLAN: local, STARTER_PRESET: id,
    JAVA_TOOL_OPTIONS: '-XX:ActiveProcessorCount=4 -Dfile.encoding=UTF-8 -Duser.home=' + env.HOME,
    GRADLE_USER_HOME: join(cache, 'gradle')}
  if (process.env.GRADLE_RO_DEP_CACHE) buildEnv.GRADLE_RO_DEP_CACHE = process.env.GRADLE_RO_DEP_CACHE
  run('bash', ['gradlew', '--init-script', join(root, 'e2e/starter/verify.gradle'), '--max-workers=3',
    '--no-daemon', '-Pkotlin.compiler.execution.strategy=in-process', '--no-build-cache', '--console=plain', '-Dmaven.repo.local=' + join(work, 'maven'),
    'clean', 'build', 'verifyStarterCandidate'], dir, buildEnv)
  const jar = join(dir, 'build/libs/' + project.name + '-1.0.0.jar')
  if (!existsSync(jar) || readFileSync(join(dir, 'build/starter-verified'), 'utf8') !== id) throw new Error()
  return jar
}

const readHistory = () => JSON.parse(readFileSync(archive, 'utf8'))
const readCandidate = () => JSON.parse(readFileSync(CANDIDATE, 'utf8'))

function save(work, file, data) {
  const temp = join(work, 'next.json')
  writeFileSync(temp, JSON.stringify(data, null, 2) + '\n')
  renameSync(temp, file)
}

async function isolated(action) {
  mkdirSync(dirname(CANDIDATE), {recursive: true})
  const work = mkdtempSync(join(dirname(CANDIDATE), 'starter-'))
  try {
    const env = {PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, LANG: 'C.UTF-8', HOME: join(work, 'home')}
    mkdirSync(env.HOME)
    if (process.env.STARTER_GRADLE_DISTS) {
      cpSync(process.env.STARTER_GRADLE_DISTS, join(work, 'gradle/wrapper/dists'), {recursive: true})
    }
    return await action(work, env)
  } finally {
    rmSync(work, {recursive: true, force: true})
  }
}

function server(work, plan, env) {
  mkdirSync(work, {recursive: true})
  try {
    return prepare(work, plan, process.env.STARTER_SEED || join(root, 'e2e/harness/build/mc-testkit/run-v1201'), env)
  } catch {
    throw new VerificationFailure('Paper、Provider 或探针准备失败，保留原推荐组合')
  }
}

// 旧共享插件只构建一次。对照旧环境和目标环境，两个实例使用完全相同的业务 JAR。
export function upgradeSource(target, records) {
  const version = target.components.taboolib
  const legacy = version.startsWith('6.4.')
  return records.find(entry => entry && canGenerate(target, entry) &&
    entry.components.taboolib.startsWith('6.4.') === legacy &&
    compareVersions(entry.components.taboolib, version) < 0)
}

async function upgrade(work, env, source, target, launch) {
  if (!source) return
  checkVerified(source)
  const dir = join(work, 'consumer')
  mkdirSync(dir)
  const name = componentKey(source) + ' → Provider ' + target.components.taboolib
  try {
    const jars = ['shared', 'shared-ioc'].map(id =>
      buildProject(dir, env, id, generate(id, source.components), source, work))
    const hashes = () => jars.map(file => sha(readFileSync(file)))
    const before = hashes()
    const original = server(join(dir, 'original'), source, env)
    await original('shared', jars)
    if (!isDeepStrictEqual(before, hashes())) throw new Error()
    await launch('shared', jars)
    if (!isDeepStrictEqual(before, hashes())) throw new Error()
    report('旧共享包升级通过 ' + name)
  } catch {
    throw new VerificationFailure('旧共享包升级失败 ' + name + '，保留原推荐组合')
  }
}

function fromBase(name) {
  const git = (...args) => execFileSync('git', args, {cwd: root, encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe']})
  const file = 'website/static/' + name + '.json'
  if (!git('ls-tree', '--name-only', 'HEAD^', '--', file).trim()) return []
  return JSON.parse(git('show', 'HEAD^:' + file))
}

// 仅在 PR 的合并提交中对照第一父提交。按正式标签复核，不信任新清单自报的摘要。
async function replay(current) {
  const history = readHistory()
  checkCatalog(current, history)
  const entries = changedReceipts(current, history, fromBase('starter-versions'), fromBase('starter-compatibility'))
  if (!entries.length) return
  const releases = new Map()
  const lookup = (repo, fetchImpl, ref) => {
    const key = repo + '/' + ref
    if (!releases.has(key)) releases.set(key, loadRelease(repo, fetchImpl, ref))
    return releases.get(key)
  }
  await isolated(async (cache, env) => {
    for (const entry of entries) {
      const work = mkdtempSync(join(cache, 'replay-'))
      report('复核历史组合 ' + componentKey(entry))
      try {
        const candidate = await historical(KEYS.map(key => entry.components[key]), lookup)
        if (candidate.providerSha256 !== entry.providerSha256) throw new Error()
        await verify(candidate, {
          build: (id, data, plan) => buildProject(work, env, id, data, plan, cache),
          launch: server(work, candidate, env),
          promote: result => { if (!isDeepStrictEqual(entry, result)) throw new Error() },
        })
      } catch (error) {
        if (error instanceof VerificationFailure) throw error
        throw new VerificationFailure('正式标签、附件或实测结果不符 ' + componentKey(entry))
      } finally {
        rmSync(work, {recursive: true, force: true})
      }
    }
  })
}

function retainPublished(current, pinned, candidate, work, extra = []) {
  const {history, promoted} = retained(current, pinned, [...(candidate.prior ?? []), ...extra], readHistory())
  checkCatalog(current, history)
  save(work, archive, history)
  if (process.env.GITHUB_ACTIONS === 'true') {
    const dir = join(dirname(CANDIDATE), 'starter-main')
    mkdirSync(dir, {recursive: true})
    save(work, join(dir, 'starter-promoted.json'), promoted)
    save(work, join(dir, 'starter-versions.json'), current)
  }
}

async function main(mode) {
  const previous = readVerified()
  if (mode === '--check') return checkCatalog(previous, readHistory())
  if (mode === '--replay') return replay(previous)
  if (mode === '--restore') {
    return isolated(work => retainPublished(previous, previous, readCandidate(), work))
  }
  const record = mode === '--record'
  if (!record && !['--latest', '--pinned', '--upgrade'].includes(mode)) throw new Error('需要指定版本来源')
  const candidate = record ? await historical(process.argv.slice(3)) :
    mode === '--latest' ? readCandidate() : {...previous, status: 'candidate'}
  const plan = inputs(candidate)
  if (!record && KEYS.some(key => compareVersions(plan.components[key], previous.components[key]) < 0)) {
    throw new Error('候选版本不能回退')
  }
  if (plan.components.taboolib === previous.components.taboolib && plan.providerSha256 !== previous.providerSha256) {
    throw new Error('同版本 Provider 摘要不匹配')
  }
  if (mode !== '--upgrade') report('联合验收 ' + JSON.stringify(plan))
  await isolated(async (work, env) => {
    const history = readHistory()
    if (mode === '--upgrade') {
      checkCatalog(previous, history)
      const find = key => [previous, ...history].find(item => componentKey(item) === key && canGenerate(previous, item))
      const target = find(process.argv[4])
      if (!target) throw new Error('目标组合未验收')
      const source = upgradeSource(target, [find(process.argv[3])])
      if (!source) throw new Error('需选择同一包名体系的已验证版本')
      return upgrade(work, env, source, target, server(work, target, env))
    }
    const launch = server(work, plan, env)
    await verify(candidate, {
      build: (id, data, current) => buildProject(work, env, id, data, current),
      launch,
      async promote(result) {
        if (record) {
          const entries = mergeHistory(previous, history, [result])
          checkCatalog(previous, entries)
          save(work, archive, entries)
          return
        }
        const prior = mergeHistory(result, candidate.prior ?? [], [previous], history)
        await upgrade(work, env, upgradeSource(result, prior), result, launch)
        const extra = []
        for (const compat of missingRuntimes(result, prior)) {
          const dir = mkdtempSync(join(work, 'ioc-'))
          report('验证旧 IoC 运行库 ' + componentKey(compat))
          await verify(compat, {
            build: (id, data, plan) => buildProject(dir, env, id, data, plan, work),
            launch,
            promote: receipt => extra.push(receipt),
          })
        }
        if (mode === '--latest') retainPublished(result, previous, candidate, work, extra)
        else if (extra.length) save(work, archive, mergeHistory(result, history, extra))
        const files = ['docs/getting-started.md', 'docs/starter.md', 'README.md'].map(file => {
          const path = join(root, file)
          const source = readFileSync(path, 'utf8')
          return {path, source, text: examples(file, source, previous, result)}
        })
        for (const {path, source, text} of files) if (source !== text) writeFileSync(path, text)
        save(work, VERSION_FILE, result)
      },
    })
  })
}

if (import.meta.url === pathToFileURL(process.argv[1]).href) {
  try {
    await main(process.argv[2])
  } catch (error) {
    report(error instanceof VerificationFailure ? error.message : '无法验证版本清单、生成器或工程摘要，请核对锁定依赖和验收环境')
    process.exitCode = 1
  }
}
