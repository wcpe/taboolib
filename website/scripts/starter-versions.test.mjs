import assert from 'node:assert/strict'
import test from 'node:test'
import {KEYS, REPOSITORIES, parseTag, releaseVersion, refresh, resolveVersions, validateBaseline} from './starter-versions.mjs'

const baseline = {taboolib: '6.5.1', plugin: '3.1.0', ioc: '1.3.2', iocPlugin: '0.2.2'}
const release = (version, assets = []) => ({tag_name: 'v' + version, draft: false, prerelease: false, assets})
const provider = version => ({name: `TabooLibProvider-${version}.jar`, state: 'uploaded'})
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

test('无变化时不写入，出现新组合时只写入一次', async () => {
  let writes = 0
  const read = () => JSON.stringify(baseline)
  const fetchRelease = repository => currentReleases[KEYS.find(key => REPOSITORIES[key] === repository)]
  const same = await refresh({read, write: () => writes++, fetchRelease})
  assert.equal(same.changed, false)
  assert.equal(writes, 0)

  const nextReleases = releases({iocPlugin: release('0.2.3')})
  let output
  const changed = await refresh({
    read,
    write: (path, value) => { output = {path, value} },
    fetchRelease: repository => nextReleases[KEYS.find(key => REPOSITORIES[key] === repository)],
  })
  assert.equal(changed.changed, true)
  assert.deepEqual(changed.versions, {...baseline, iocPlugin: '0.2.3'})
  assert.match(output.value, /"iocPlugin": "0\.2\.3"/)
})
