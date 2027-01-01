// 验收站点安装的生成器及其实际下载包。构建和实服不继承工作流凭据。
import {execFileSync} from 'node:child_process'
import {isDeepStrictEqual} from 'node:util'
import {cpSync, existsSync, mkdirSync, mkdtempSync, readFileSync, renameSync, rmSync, writeFileSync} from 'node:fs'
import {dirname, join} from 'node:path'
import {pathToFileURL} from 'node:url'
import {createZip, filesFor, preset, presets, versions} from '@wcpe/taboolib-starter'
import {CANDIDATE, KEYS, VERSION_FILE, compareVersions, digest, readVerified, report, validateBaseline} from './starter-versions.mjs'
import {examples} from './starter-examples.mjs'
import {PAPER, PresetFailure, prepare, run, sha} from '../../e2e/starter/paper.mjs'

class VerificationFailure extends Error {}

const site = dirname(dirname(VERSION_FILE))
const root = dirname(site)
const ids = ['embedded', 'embedded-ioc', 'shared', 'shared-ioc']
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

function inputs(candidate) {
  if (candidate.status !== 'candidate' || !digest(candidate.providerSha256)) throw new Error('候选版本无效')
  if (![kotlin, coroutines, gradle].every(v => typeof v === 'string' && /^\d+\.\d+\.\d+$/.test(v)) ||
      typeof jdk !== 'string' || !/^\d+$/.test(jdk)) throw new Error('工具链版本无效')
  return {status: 'candidate', components: validateBaseline(candidate.components), toolchain,
    starter: generator(), providerSha256: candidate.providerSha256, paper: PAPER}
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
    if (error instanceof PresetFailure && ids.includes(error.id)) stage = error.id + ' 实服'
    throw new VerificationFailure(stage + '失败，保留原推荐组合')
  }
}

function buildProject(work, env, id, {project, zip}, plan) {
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
    GRADLE_USER_HOME: join(work, 'gradle')}
  if (process.env.GRADLE_RO_DEP_CACHE) buildEnv.GRADLE_RO_DEP_CACHE = process.env.GRADLE_RO_DEP_CACHE
  run('bash', ['gradlew', '--init-script', join(root, 'e2e/starter/verify.gradle'), '--max-workers=3',
    '--no-daemon', '-Pkotlin.compiler.execution.strategy=in-process', '--no-build-cache', '--console=plain', '-Dmaven.repo.local=' + join(work, 'maven'),
    'clean', 'build', 'verifyStarterCandidate'], dir, buildEnv)
  const jar = join(dir, 'build/libs/' + project.name + '-1.0.0.jar')
  if (!existsSync(jar) || readFileSync(join(dir, 'build/starter-verified'), 'utf8') !== id) throw new Error()
  return jar
}

async function main(mode) {
  const previous = readVerified()
  if (mode === '--check') return checkVerified(previous)
  if (!['--latest', '--pinned'].includes(mode)) throw new Error('需要指定版本来源')
  const candidate = mode === '--latest' ? JSON.parse(readFileSync(CANDIDATE)) : {...previous, status: 'candidate'}
  const plan = inputs(candidate)
  for (const key of KEYS) {
    if (compareVersions(plan.components[key], previous.components[key]) < 0) throw new Error('候选版本不能回退')
  }
  if (plan.components.taboolib === previous.components.taboolib && plan.providerSha256 !== previous.providerSha256) {
    throw new Error('同版本 Provider 摘要不匹配')
  }
  report('联合验收 ' + JSON.stringify(plan))
  mkdirSync(dirname(CANDIDATE), {recursive: true})
  const work = mkdtempSync(join(dirname(CANDIDATE), 'starter-'))
  const env = {PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, LANG: 'C.UTF-8', HOME: join(work, 'home')}
  mkdirSync(env.HOME)
  try {
    if (process.env.STARTER_GRADLE_DISTS) {
      cpSync(process.env.STARTER_GRADLE_DISTS, join(work, 'gradle/wrapper/dists'), {recursive: true})
    }
    let server
    try {
      server = prepare(work, plan, process.env.STARTER_SEED || join(root, 'e2e/harness/build/mc-testkit/run-v1201'), env)
    } catch {
      throw new VerificationFailure('Paper、Provider 或探针准备失败，保留原推荐组合')
    }
    await verify(candidate, {
      build: (id, data, current) => buildProject(work, env, id, data, current),
      launch: server,
      promote(result) {
        const files = ['docs/getting-started.md', 'docs/starter.md', 'README.md'].map(file => {
          const path = join(root, file)
          const source = readFileSync(path, 'utf8')
          return {path, source, text: examples(file, source, previous, result)}
        })
        for (const {path, source, text} of files) if (source !== text) writeFileSync(path, text)
        const temp = join(work, 'verified.json')
        writeFileSync(temp, JSON.stringify(result, null, 2) + '\n')
        renameSync(temp, VERSION_FILE)
      },
    })
  } finally {
    rmSync(work, {recursive: true, force: true})
  }
}

if (import.meta.url === pathToFileURL(process.argv[1]).href) {
  try {
    await main(process.argv[2])
  } catch (error) {
    report(error instanceof VerificationFailure ? error.message : '无法验证版本清单、生成器或工程摘要，请核对锁定依赖和验收环境')
    process.exitCode = 1
  }
}
