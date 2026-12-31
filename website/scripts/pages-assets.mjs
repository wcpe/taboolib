// 补齐仍可能被缓存页面引用的版本化资源。发布时只执行主线上的脚本。
import {execFileSync} from 'node:child_process'
import {lstatSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync} from 'node:fs'
import {join} from 'node:path'
import {pathToFileURL} from 'node:url'
import {entriesSync} from 'tar'

// 线上 HTML 的 max-age 为 600 秒。连续发布或回滚都沿用首次替换时间。
export const GRACE_SECONDS = 30 * 60
export const HISTORY = 'assets/retired.json'
const VERSIONED = /^(?:assets\/js\/[\p{L}\p{N}_~-]+\.[0-9a-f]{8}\.js(?:\.LICENSE\.txt)?|assets\/css\/[\p{L}\p{N}_~-]+\.[0-9a-f]{8}\.css|(?:search-doc|lunr-index)-[0-9]{13}\.json)$/u

export function lastDeployment(runs, repository) {
  return runs.filter(run => ['push', 'workflow_dispatch'].includes(run.event) &&
    run.head_branch === 'main' && run.conclusion === 'success' &&
    run.head_repository?.full_name === repository)
    .sort((a, b) => b.updated_at.localeCompare(a.updated_at))[0]
}

function previousSite(repository) {
  const api = path => JSON.parse(execFileSync('gh', ['api', `repos/${repository}/actions/${path}`],
    {encoding: 'utf8', maxBuffer: 8 * 1024 * 1024}))
  const runs = api('workflows/docs-sync.yml/runs?branch=main&status=success&per_page=50')
  const previous = lastDeployment(runs.workflow_runs, repository)
  if (!previous) return

  const {artifacts} = api(`runs/${previous.id}/artifacts?name=github-pages`)
  if (!artifacts.some(item => item.name === 'github-pages' && !item.expired)) {
    console.warn(`::warning::上次发布 ${previous.id} 的 Pages 产物已过期或被删除，无法补齐旧资源`)
    return
  }

  console.log(`使用上次成功发布的站点，运行编号 ${previous.id}`)
  const dir = mkdtempSync(join(process.env.RUNNER_TEMP, 'pages-'))
  try {
    execFileSync('gh', ['run', 'download', String(previous.id), '--repo', repository,
      '--name', 'github-pages', '--dir', dir])
    return readFileSync(join(dir, 'artifact.tar'))
  } finally {
    rmSync(dir, {recursive: true, force: true})
  }
}

export function carryOver(archive, now) {
  // 只读取白名单内的普通文件。归档中的目录、链接和页面均不解包。
  const files = new Map()
  let retired = {}
  for (const entry of entriesSync(archive, {strict: true})) {
    if (entry.type !== 'File' && entry.type !== 'OldFile') continue
    const name = entry.path.replace(/^\.\//, '')
    if (name === HISTORY) retired = JSON.parse(entry.text())
    else if (VERSIONED.test(name)) files.set(name, entry.bytes())
  }
  const kept = new Map()
  for (const [name, data] of files) {
    const since = retired[name] ?? now
    if (Number.isSafeInteger(since) && since <= now && now - since < GRACE_SECONDS) {
      kept.set(name, {since, data})
    }
  }
  return kept
}

export function prepare(site, previous, now) {
  // 包括 PR 站点在内，禁止沿符号链接跳出站点目录。
  for (const dir of [site, join(site, 'assets'), join(site, 'assets/js'), join(site, 'assets/css')]) {
    const stat = lstatSync(dir, {throwIfNoEntry: false})
    if (!stat) mkdirSync(dir)
    else if (!stat.isDirectory()) throw new Error('站点资源路径必须是普通目录')
  }
  const history = {}
  if (previous) {
    for (const [name, {since, data}] of carryOver(previous, now)) {
      const target = join(site, name)
      if (lstatSync(target, {throwIfNoEntry: false})) continue
      writeFileSync(target, data, {flag: 'wx'})
      history[name] = since
    }
  }

  // 由主线重新生成清单，忽略新站点自带的时间记录。
  const manifest = join(site, HISTORY)
  rmSync(manifest, {force: true})
  writeFileSync(manifest, JSON.stringify(history, Object.keys(history).sort()), {flag: 'wx'})
  return history
}

if (import.meta.url === pathToFileURL(process.argv[1]).href) {
  const history = prepare(process.argv[2], previousSite(process.env.GITHUB_REPOSITORY), Math.floor(Date.now() / 1000))
  console.log(`为旧页面保留 ${Object.keys(history).length} 个资源`)
}
