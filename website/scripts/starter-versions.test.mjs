import assert from 'node:assert/strict'
import test from 'node:test'
import {examples} from './starter-examples.mjs'
import {checkVerified, verify} from './verify-starter.mjs'
import {PresetFailure} from '../../e2e/starter/paper.mjs'
import {publishedRun} from './starter-history.mjs'
import {comparePublished, KEYS, REPOSITORIES, parseTag, releaseVersion, plan, resolveVersions, validateBaseline} from './starter-versions.mjs'

const baseline = {taboolib: '6.5.1', plugin: '3.1.0', ioc: '1.3.2', iocPlugin: '0.2.2'}
const release = (version, assets = []) => ({tag_name: 'v' + version, draft: false, prerelease: false, assets})
const provider = version => ({digest: 'sha256:' + 'a'.repeat(64), name: `TabooLibProvider-${version}.jar`, state: 'uploaded'})
const currentReleases = Object.fromEntries([
  ['taboolib', release(baseline.taboolib, [provider(baseline.taboolib)])],
  ['plugin', release(baseline.plugin)],
  ['ioc', release(baseline.ioc)],
  ['iocPlugin', release(baseline.iocPlugin)],
])

function releases(next = {}) {
  return Object.fromEntries(KEYS.map(key => [key, next[key] ?? currentReleases[key]]))
}

test('只接受严格的 vX.Y.Z 正式标签和四键基线', () => {
  assert.equal(parseTag('v6.5.1'), '6.5.1')
  for (const value of ['6.5.1', 'v01.2.3', 'v1.2', 'v1.2.3-rc.1', 'v1.2.3\nbranch']) {
    assert.throws(() => parseTag(value))
  }
  assert.deepEqual(validateBaseline(baseline), baseline)
  assert.throws(() => validateBaseline({...baseline, kotlin: '2.3.21'}))
  assert.throws(() => validateBaseline({...baseline, iocPlugin: '0.2'}))
})

test('正式版按数字比较并拒绝回退', () => {
  assert.equal(releaseVersion('plugin', release('3.10.0'), '3.1.0'), '3.10.0')
  assert.throws(() => releaseVersion('plugin', release('3.0.9'), '3.1.0'), /低于当前基线/)
  assert.throws(() => releaseVersion('plugin', release('3.1.0-rc.1'), '3.1.0'))
  assert.throws(() => releaseVersion('plugin', {...release('3.2.0'), prerelease: true}, '3.1.0'), /正式版/)
})

test('框架必须有唯一且上传完成的对应 Provider 附件', () => {
  assert.equal(releaseVersion('taboolib', release('6.5.1', [provider('6.5.1')]), '6.5.1'), '6.5.1')
  for (const assets of [[], [provider('6.5.1'), provider('6.5.1')], [{...provider('6.5.1'), state: 'new'}], [provider('6.5.0')]]) {
    assert.throws(() => releaseVersion('taboolib', release('6.5.1', assets), '6.5.1'))
  }
})

test('四个正式版全部有效时返回新组合', () => {
  const next = resolveVersions(releases({
    taboolib: release('6.5.2', [provider('6.5.2')]),
    plugin: release('3.2.0'),
  }), baseline)
  assert.deepEqual(next, {taboolib: '6.5.2', plugin: '3.2.0', ioc: '1.3.2', iocPlugin: '0.2.2'})
  assert.throws(() => resolveVersions(releases({ioc: release('1.3.1')}), baseline), /低于当前基线/)
})

const previous = {status: 'verified', components: baseline, providerSha256: 'a'.repeat(64)}
const load = data => repo => data[KEYS.find(key => REPOSITORIES[key] === repo)]

test('候选与已验证清单分离，拒绝缺少摘要、同版本替换和异常发布数据', async () => {
  const same = await plan(previous, load(currentReleases))
  assert.equal(same.status, 'candidate')
  assert.deepEqual(same.components, baseline)
  for (const digest of ['', 'sha256:' + 'b'.repeat(64)]) {
    const taboolib = release(baseline.taboolib, [{...provider(baseline.taboolib), digest}])
    await assert.rejects(plan(previous, load(releases({taboolib}))), /Provider/)
  }
  await assert.rejects(plan(previous, load(releases({ioc: release('非法输入')}))), /^Error: ioc 正式版或附件不可用$/)
  await assert.rejects(plan(previous, load(releases({taboolib: release('6.5.2')}))), /taboolib v6.5.2/)
  assert.equal(previous.status, 'verified')
})

test('只有四种工程构建和两组实服全部通过后才提升，缺失或篡改的回执不能构建站点', async () => {
  const candidate = await plan(previous, load(releases({iocPlugin: release('0.2.3')})))
  const steps = []
  const log = () => {}
  let output = previous
  const build = id => { steps.push(id); return id }
  const launch = (mode, jars) => { steps.push(mode + ' 实服'); assert.deepEqual(jars, [mode, mode + '-ioc']) }
  const promote = result => { steps.push('提升'); output = result }
  await verify(candidate, {build, launch, promote, log})
  assert.deepEqual(steps, ['embedded', 'embedded-ioc', 'shared', 'shared-ioc', 'embedded 实服', 'shared 实服', '提升'])
  assert.equal(output.components.iocPlugin, '0.2.3')
  assert.equal(candidate.status, 'candidate')
  checkVerified(output)
  assert.throws(() => checkVerified({...output, status: 'candidate'}))
  assert.throws(() => checkVerified({...output, projects: {}}))
  assert.throws(() => checkVerified({...output, toolchain: {...output.toolchain, kotlin: '0.0.1'}}))
})

test('构建、实服失败时保留原推荐，报告仅含具体预设与阶段', async () => {
  const candidate = await plan(previous, load(currentReleases))
  for (const [id, name] of [
    ['embedded', 'GreetingEmbedded'], ['embedded-ioc', 'GreetingEmbeddedIoc'],
    ['shared', 'GreetingShared'], ['shared-ioc', 'GreetingSharedIoc'],
  ]) {
    let writes = 0
    const methods = {promote: () => writes++, log: () => {}, build: value => value, launch() {}}
    await assert.rejects(verify(candidate, {...methods, build(value) {
      if (value === id) throw new Error('不可公开的原始输出')
      return value
    }}), {message: id + ' 生成和构建失败，保留原推荐组合'})
    await assert.rejects(verify(candidate, {...methods, launch(mode) {
      if (id.startsWith(mode)) throw new PresetFailure(name)
    }}), {message: id + ' 实服失败，保留原推荐组合'})
    assert.equal(writes, 0)
  }
})

test('入门示例同步依赖和下载地址，保留工程版本和历史章节', () => {
  const before = {...previous, toolchain: {jdk: '21'}, starter: {version: '0.1.0'}}
  const after = {...before, components: {...baseline, taboolib: '6.5.2'}, toolchain: {jdk: '23'}}
  const sample = '## 选择版本\nJDK 21 jvmToolchain(21) v6.5.1/TabooLibProvider-6.5.1.jar 1.0.0\n## 历史实测\n6.5.1'
  assert.equal(examples('docs/getting-started.md', sample, before, after),
    '## 选择版本\nJDK 23 jvmToolchain(23) v6.5.2/TabooLibProvider-6.5.2.jar 1.0.0\n## 历史实测\n6.5.1')
})

test('已发布组合领先仓库后拒绝上游撤回，定时检查不重复部署，主线构建仍需验收', async () => {
  const live = {...previous, components: {...baseline, iocPlugin: '0.2.3'}}
  const reverted = await plan(previous, load(currentReleases))
  assert.throws(() => comparePublished(reverted, previous, live), /iocPlugin 0.2.2 低于站点已发布版本 0.2.3/)
  const same = await plan(previous, load(releases({iocPlugin: release('0.2.3')})))
  assert.deepEqual(comparePublished(same, previous, live), {changed: false, verify: true})
  const run = {head_repository: {full_name: 'wcpe/taboolib'}, head_branch: 'main',
    path: '.github/workflows/docs-sync.yml', conclusion: 'success', event: 'schedule'}
  assert.equal(publishedRun(run), true)
  assert.equal(publishedRun({...run, event: 'workflow_run'}), true)
  for (const value of [{event: 'pull_request'}, {head_branch: 'test'}, {path: 'other'}, {conclusion: 'failure'}, {head_repository: {}}]) {
    assert.equal(publishedRun({...run, ...value}), false)
  }
})

test('历史验收锁定四个正式标签，拒绝缺失的附件和错版响应', async () => {
  const {historical} = await import('./starter-versions.mjs')
  const values = KEYS.map(key => baseline[key])
  const candidate = await historical(values, (repo, _fetch, ref) => {
    const release = load(currentReleases)(repo)
    assert.equal(ref, 'tags/' + release.tag_name)
    return release
  })
  assert.deepEqual(candidate.components, baseline)
  assert.equal(candidate.status, 'candidate')
  await assert.rejects(historical(values, load(releases({taboolib: release('6.5.1')}))))
  await assert.rejects(historical(values, load(releases({plugin: release('3.2.0')}))))
  await assert.rejects(historical(values.slice(1), load(currentReleases)))
})

test('仅同模板同工具链的实测组合可选，候选、摘要冲突与损坏记录不可发布', async () => {
  const {catalog} = await import('./starter-catalog.mjs')
  const {checkCatalog} = await import('./verify-starter.mjs')
  const {readVerified} = await import('./starter-versions.mjs')
  const current = readVerified()
  const old = {...current, starter: {...current.starter, version: '0.0.1'}}
  const other = {...current, toolchain: {...current.toolchain, jdk: '17'}}
  assert.deepEqual(catalog(current, [current, old, other]).map(row => row.available), [true, false, false])
  checkCatalog(current, [current, old, other])
  assert.throws(() => checkCatalog(current, [{...current, status: 'candidate'}]))
  assert.throws(() => checkCatalog(current, [{...current, providerSha256: 'a'.repeat(64)}]))
  assert.throws(() => checkCatalog(current, [{...current, projects: {...current.projects, shared: 'b'.repeat(64)}}]))
})

test('旧模板也执行字段白名单，不向站点带出额外字段', async () => {
  const {checkCatalog} = await import('./verify-starter.mjs')
  const {readVerified} = await import('./starter-versions.mjs')
  const current = readVerified()
  const archived = {...current, starter: {...current.starter, version: '0.0.1'}}
  for (const key of ['components', 'starter', 'toolchain', 'projects']) {
    assert.throws(() => checkCatalog(current, [{...archived, [key]: {...archived[key], extra: '保留字段'}}]))
  }
  assert.throws(() => checkCatalog(current, [{...archived, extra: '保留字段'}]))
})

test('同版本补丁更新后优先可下载的回执，候选和重复组合不进新增复验列表', async () => {
  const {catalog} = await import('./starter-catalog.mjs')
  const {changedReceipts} = await import('./starter-receipts.mjs')
  const {readVerified} = await import('./starter-versions.mjs')
  const current = readVerified()
  const patched = {...current, starter: {...current.starter, patchSha256: 'c'.repeat(64)}}
  const old = {...current, components: {...current.components, ioc: '1.3.0'}}
  const next = {...old, starter: patched.starter}
  assert.deepEqual(catalog(patched, [current, old, next]).map(row => row.entry), [patched, next])
  assert.deepEqual(changedReceipts(patched, [old, next, next], current, [old]), [next])
  assert.deepEqual(changedReceipts(patched, [next], patched, [next]), [])
  assert.throws(() => changedReceipts(patched, [old], patched, []), /无法复验/)
  assert.throws(() => changedReceipts(patched, [{...next, status: 'candidate'}], current, []))
})

test('连续提升 IoC 和框架时，旧推荐一直可选，人工维护的组合可以独立撤下', async () => {
  const {retained} = await import('./starter-receipts.mjs')
  const {readVerified} = await import('./starter-versions.mjs')
  const {catalog} = await import('./starter-catalog.mjs')
  const first = readVerified()
  const second = {...first, components: {...first.components, iocPlugin: '0.3.0'}}
  const third = {...second, components: {...second.components, taboolib: '6.6.0'}}
  const manual = {...first, components: {...first.components, ioc: '1.3.0'}}
  const once = retained(second, first, [first], [manual])
  assert.deepEqual(once.history, [manual, first])
  const twice = retained(third, first, [second, ...once.promoted], [])
  assert.deepEqual(catalog(third, twice.history).map(row => row.entry), [third, second, first])
  assert.deepEqual(retained(third, third, [third, ...twice.promoted], []).history, twice.history)
})

test('升级检查保留旧共享组合，不能跨过 6.4 到 6.5 的包名迁移边界', async () => {
  const {upgradeSource} = await import('./verify-starter.mjs')
  const {readVerified} = await import('./starter-versions.mjs')
  const target = readVerified()
  const older = {...target, components: {...target.components, taboolib: '6.5.0', ioc: '1.3.0'}}
  const legacy = {...older, components: {...older.components, taboolib: '6.4.7'}}
  assert.equal(upgradeSource(target, [legacy, target, older]), older)
  assert.equal(upgradeSource(target, [legacy]), undefined)
  assert.equal(upgradeSource(older, [target]), undefined)
})

test('升级框架时逐个复验旧 IoC，保留新构建插件并去重已覆盖的组合', async () => {
  const {missingRuntimes} = await import('./starter-receipts.mjs')
  const {readVerified} = await import('./starter-versions.mjs')
  const first = readVerified()
  const current = {...first, components: {...first.components, taboolib: '8.0.0', ioc: '2.0.0', iocPlugin: '1.0.0'}}
  const old = {...first, components: {...first.components, ioc: '1.0.0'}}
  const covered = {...current, components: {...current.components, ioc: first.components.ioc}}
  assert.deepEqual(missingRuntimes(current, [first, old, old, covered]), [{
    status: 'candidate', components: {...current.components, ioc: '1.0.0'}, providerSha256: current.providerSha256,
  }])
  const stale = {...covered, starter: {...covered.starter, version: '0.0.1'}}
  assert.equal(missingRuntimes(current, [first, stale]).length, 1)
})
