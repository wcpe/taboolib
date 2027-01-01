import assert from 'node:assert/strict'
import {createHash} from 'node:crypto'
import test from 'node:test'
import {gzipSync} from 'node:zlib'
import {archive} from './archive-fixture.mjs'
import {alreadyProposed, currentVersion, PACKAGE, propose, upgrade, verifyPackage} from './starter-sync.mjs'

const version = '0.10.0'
const filename = value => `vendor/wcpe-taboolib-starter-${value}.tgz`
const manifest = value => ({dependencies: {[PACKAGE]: 'file:' + filename(value)}})
const asset = {name: 'wcpe-taboolib-starter-0.10.0.tgz', state: 'uploaded', digest: 'sha256:' + 'a'.repeat(64)}
const release = {tag_name: 'v' + version, draft: false, prerelease: false, assets: [asset]}
const digest = data => 'sha256:' + createHash('sha256').update(data).digest('hex')
const files = [
  ['package/package.json', JSON.stringify({name: PACKAGE, version})],
  ['package/dist/index.js', 'js'],
  ['package/dist/index.d.ts', 'ts'],
]
const data = gzipSync(archive(files))

test('正式版本按数字比较，不得降级', () => {
  assert.equal(currentVersion(manifest(version)), version)
  assert.deepEqual(upgrade(release, '0.9.9'), {version, digest: asset.digest})
  for (const current of [version, '1.0.0']) assert.equal(upgrade(release, current), undefined)
})

test('跳过草稿、预发布和不规范的标签', () => {
  for (const extra of [{draft: true}, {prerelease: true}, {tag_name: 'v1.0.0-rc.1'},
    {tag_name: 'latest'}, {tag_name: 'v1.2.3\nbranch=main'}, {tag_name: 'v01.2.3'}]) {
    assert.equal(upgrade({...release, ...extra}, '0.1.0'), undefined)
  }
})

test('必须有唯一且上传完成的附件及其摘要', () => {
  for (const assets of [[], [asset, asset], [{...asset, state: 'new'}], [{...asset, digest: null}]]) {
    assert.throws(() => upgrade({...release, assets}, '0.1.0'))
  }
})

test('核对摘要、包名、版本和入口，拒绝重复条目、越界路径和链接', () => {
  verifyPackage(data, version, digest(data))
  assert.throws(() => verifyPackage(Buffer.concat([data, Buffer.from('!')]), version, digest(data)))
  assert.throws(() => verifyPackage(data, '0.9.0', digest(data)))
  for (const contents of [files.slice(0, 2), [...files, files[1]], [...files, ['package/../x', '']],
    [...files, ['package/link', '', 'index.html']],
    [['package/package.json', JSON.stringify({name: 'other', version})], ...files.slice(1)]]) {
    const invalid = gzipSync(archive(contents))
    assert.throws(() => verifyPackage(invalid, version, digest(invalid)))
  }
})

test('已打开和已关闭的 PR 均不再创建', () => {
  for (const state of ['open', 'closed']) {
    assert.ok(alreadyProposed(version, (cmd, method, query) => {
      assert.deepEqual([cmd, method, query], ['gh', 'api',
        'repos/wcpe/taboolib/pulls?state=all&base=main&head=wcpe:chore/starter-v0.10.0'])
      return JSON.stringify([{state}])
    }))
  }
  assert.equal(alreadyProposed(version, () => '[]'), false)
})

test('首次升级只额外允许移除旧补丁和对应配置，同名分支必须内容相同才可补建草稿', () => {
  const read = path => path === 'website/package.json' ? JSON.stringify(manifest(version)) : data
  const staged = ['website/package.json', 'website/pnpm-lock.yaml', 'website/' + filename(version), 'website/' + filename('0.1.0')]
  staged.push('website/pnpm-workspace.yaml', 'website/patches/@wcpe+taboolib-starter@0.1.0.patch')
  let tree = 'different'
  const calls = []
  const execute = (...args) => {
    calls.push(args)
    if (args[0] === 'gh' && args[1] === 'api') return '[]'
    if (args[1] === 'show') return JSON.stringify(manifest('0.1.0'))
    if (args[1] === 'diff') return staged.join('\n')
    if (args.includes('ls-remote')) return 'ref'
    if (args.includes('rev-parse')) return tree
    if (args.includes('write-tree')) return 'same'
  }
  const draft = () => propose(version, digest(data), execute, read)
  staged.push('extra')
  assert.throws(draft, /暂存区/)
  staged.pop()
  assert.throws(draft, /同名分支/)
  tree = 'same'
  draft()
  assert.equal(calls.filter(args => args.includes('--draft')).length, 1)
  assert.ok(calls.every(args => !args.includes('push')))
})
