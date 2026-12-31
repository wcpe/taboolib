import assert from 'node:assert/strict'
import {mkdtempSync, readFileSync, rmSync, symlinkSync, writeFileSync} from 'node:fs'
import {join} from 'node:path'
import {tmpdir} from 'node:os'
import test from 'node:test'
import {carryOver, GRACE_SECONDS, HISTORY, lastDeployment, prepare} from './pages-assets.mjs'
import {archive} from './archive-fixture.mjs'

const script = 'assets/js/main.be856853.js'
const chunk = 'assets/js/905.2aceec40.js'
const style = 'assets/css/styles.9b17bfac.css'
const now = 10000

test('上次部署只取当前仓库主线推送或手动发布的最新成功记录', () => {
  const repo = 'wcpe/taboolib'
  const push = {event: 'push', head_branch: 'main', conclusion: 'success',
    head_repository: {full_name: repo}, updated_at: '2026-12-28T07:05:00Z'}
  const manual = {...push, event: 'workflow_dispatch', updated_at: '2026-12-28T07:08:00Z'}
  const newer = {...push, updated_at: '2026-12-28T07:11:00Z'}
  const skipped = [{...newer, event: 'pull_request'}, {...newer, head_branch: 'preview'},
    {...newer, conclusion: 'failure'}, {...newer, head_repository: {full_name: 'other/repo'}}]
  assert.equal(lastDeployment(skipped, repo), undefined)
  assert.equal(lastDeployment([manual, ...skipped, push], repo), manual)
})

test('首次切换保留入口、分块、样式、许可证和两个版本化索引', () => {
  const assets = [script, script + '.LICENSE.txt', chunk, 'assets/js/runtime~main.8755c6ab.js',
    style, 'search-doc-1798441629047.json', 'lunr-index-1798441629047.json']
  const kept = carryOver(archive(assets.map(path => ['./' + path, path])), now)
  assert.deepEqual([...kept.keys()], assets)
  for (const [path, {since, data}] of kept) {
    assert.equal(since, now)
    assert.equal(Buffer.from(data).toString(), path)
  }
})

test('排除无版本文件、路径穿越和链接', () => {
  const files = ['index.html', 'docs/index.html', 'CNAME', 'search-doc.json', 'lunr-index.json',
    'docs-sync-check.txt', 'assets/js/main.js', '../' + chunk, 'assets/js/../main.be856853.js']
  const previous = archive([...files.map(name => [name, 'old']), [chunk, '', './index.html']])
  assert.equal(carryOver(previous, now).size, 0)
})

test('连续发布不延长旧资源的过期时间，刚替换的分块独立计时', () => {
  const previous = archive([[HISTORY, JSON.stringify({[script]: now})], [script, 'main'], [chunk, 'chunk']])
  const expiry = now + GRACE_SECONDS
  assert.equal(carryOver(previous, expiry - 1).get(script).since, now)
  const kept = carryOver(previous, expiry)
  assert.deepEqual([...kept.keys()], [chunk])
  assert.equal(kept.get(chunk).since, expiry)
})

test('新站优先，清单由主线重建，不能沿符号链接写入', t => {
  const site = mkdtempSync(join(tmpdir(), 'site-'))
  t.after(() => rmSync(site, {recursive: true, force: true}))
  prepare(site, undefined, now)
  writeFileSync(join(site, script), 'new')
  writeFileSync(join(site, HISTORY), 'invalid')
  const previous = archive([[script, 'old'], [chunk, 'chunk']])
  assert.deepEqual(prepare(site, previous, now), {[chunk]: now})
  assert.equal(readFileSync(join(site, script), 'utf8'), 'new')
  assert.equal(readFileSync(join(site, chunk), 'utf8'), 'chunk')
  assert.deepEqual(JSON.parse(readFileSync(join(site, HISTORY))), {[chunk]: now})
  rmSync(join(site, 'assets/css'), {recursive: true})
  symlinkSync(site, join(site, 'assets/css'), 'junction')
  assert.throws(() => prepare(site, previous, now), /普通目录/)
})
