// 只从本仓库主线 Docs Sync 的成功部署中恢复历史推荐，不下载或运行 PR 站点内容。
import {execFileSync} from 'node:child_process'
import {existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync} from 'node:fs'
import {join} from 'node:path'

const repository = 'wcpe/taboolib'
const gh = args => execFileSync('gh', args, {encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'], timeout: 60000})
const api = path => JSON.parse(gh(['api', 'repos/' + repository + '/actions/' + path]))

export function publishedRun(run) {
  return run.head_repository?.full_name === repository && run.head_branch === 'main' &&
    run.path === '.github/workflows/docs-sync.yml' && run.conclusion === 'success' &&
    ['push', 'schedule', 'workflow_dispatch', 'workflow_run'].includes(run.event)
}

export async function lastPublished(dir) {
  const {artifacts} = api('artifacts?name=starter-main&per_page=100')
  for (const item of artifacts.sort((a, b) => b.id - a.id)) {
    if (item.workflow_run?.head_branch !== 'main') continue
    const run = api('runs/' + item.workflow_run.id)
    if (!publishedRun(run)) continue
    if (item.expired) break
    mkdirSync(dir, {recursive: true})
    const work = mkdtempSync(join(dir, 'previous-'))
    try {
      gh(['run', 'download', String(run.id), '--repo', repository, '--name', 'starter-main', '--dir', work])
      const previous = JSON.parse(readFileSync(join(work, 'starter-versions.json'), 'utf8'))
      if (previous.status !== 'verified') throw new Error()
      const archive = join(work, 'starter-promoted.json')
      // 早期工作流只保存当次推荐。公开页面的回退数据不参与归档。
      return {...previous, promoted: existsSync(archive) ? JSON.parse(readFileSync(archive)) : []}
    } finally {
      rmSync(work, {recursive: true, force: true})
    }
  }
  // 首次迁移或 Actions 产物过期时，线上版本只能阻止回退，不能指定候选或代替验收。
  const data = JSON.parse(execFileSync('curl', [
    '-q', '--fail', '--silent', '--max-time', '15', '--retry', '2',
    'https://taboolib.wcpe.top/starter-versions.json',
  ], {encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe']}))
  return {components: data.components ?? data}
}
