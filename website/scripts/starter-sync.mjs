// 从 Starter 最新正式版生成文档站依赖更新草稿。
import {execFileSync} from 'node:child_process'
import {createHash} from 'node:crypto'
import {appendFileSync, readFileSync, unlinkSync, writeFileSync} from 'node:fs'
import {pathToFileURL} from 'node:url'
import {entriesSync} from 'tar'

const SOURCE = 'wcpe/taboolib-starter'
const TARGET = 'wcpe/taboolib'
export const PACKAGE = '@wcpe/taboolib-starter'
const VERSION = /^(?:0|[1-9][0-9]*)(?:\.(?:0|[1-9][0-9]*)){2}$/
const MANIFEST = 'website/package.json'
const LOCK = 'website/pnpm-lock.yaml'
const WORKSPACE = 'website/pnpm-workspace.yaml'
const PATCH = 'website/patches/@wcpe+taboolib-starter@0.1.0.patch'

function run(command, ...args) {
  return execFileSync(command, args, {encoding: 'utf8'}).trim()
}

function filename(version) {
  if (!VERSION.test(version)) throw new Error('只接受完整正式版本号')
  return `wcpe-taboolib-starter-${version}.tgz`
}

const archive = version => `website/vendor/${filename(version)}`
const branch = version => `chore/starter-v${version}`

export function currentVersion(manifest = JSON.parse(readFileSync(MANIFEST, 'utf8'))) {
  const spec = manifest.dependencies[PACKAGE]
  const version = /^file:vendor\/wcpe-taboolib-starter-(.+)\.tgz$/.exec(spec)?.[1]
  if (!VERSION.test(version)) throw new Error('请先核对文档站的 Starter 依赖格式')
  return version
}

function isNewer(version, current) {
  const parts = current.split('.').map(BigInt)
  for (const [i, part] of version.split('.').map(BigInt).entries()) {
    if (part !== parts[i]) return part > parts[i]
  }
  return false
}

export function upgrade(release, current) {
  const tag = release.tag_name
  if (release.draft || release.prerelease || !tag.startsWith('v')) return
  const version = tag.slice(1)
  if (!VERSION.test(version) || !isNewer(version, current)) return
  const assets = release.assets.filter(asset => asset.name === filename(version))
  if (assets.length !== 1 || assets[0].state !== 'uploaded') throw new Error('缺少唯一且上传完成的 Starter 压缩包')
  const {digest} = assets[0]
  if (!/^sha256:[0-9a-f]{64}$/.test(digest)) throw new Error('发布附件缺少 SHA-256 摘要')
  return {version, digest}
}

export function alreadyProposed(version, execute = run) {
  // 已关闭但未合并的 PR 视作维护者拒绝本版本，不能反复创建。
  const query = `repos/${TARGET}/pulls?state=all&base=main&head=wcpe:${branch(version)}`
  return JSON.parse(execute('gh', 'api', query)).length > 0
}

function check() {
  const latest = JSON.parse(run('gh', 'api', `repos/${SOURCE}/releases/latest`))
  const candidate = upgrade(latest, currentVersion())
  if (!candidate || alreadyProposed(candidate.version)) {
    console.log('无待提交的 Starter 正式版')
    return
  }
  appendFileSync(process.env.GITHUB_OUTPUT, `version=${candidate.version}\ndigest=${candidate.digest}\n`)
}

export function verifyPackage(data, version, digest) {
  if ('sha256:' + createHash('sha256').update(data).digest('hex') !== digest) {
    throw new Error('Starter 附件摘要不匹配')
  }

  // 只在内存中检查包内元数据和入口，不解包、不执行依赖中的脚本。
  const files = new Set()
  let manifest
  for (const entry of entriesSync(data, {strict: true})) {
    const name = entry.path
    if (!['File', 'OldFile'].includes(entry.type) || !name.startsWith('package/') ||
        name.includes('\\') || name.split('/').some(part => ['', '.', '..'].includes(part))) {
      throw new Error('Starter 压缩包中存在异常条目')
    }
    if (files.has(name)) throw new Error('Starter 压缩包存在重复文件')
    files.add(name)
    if (name === 'package/package.json') manifest = JSON.parse(entry.text())
  }
  if (!manifest || !files.has('package/dist/index.js') || !files.has('package/dist/index.d.ts')) {
    throw new Error('Starter 压缩包入口缺失')
  }
  if (manifest.name !== PACKAGE || manifest.version !== version) throw new Error('Starter 包名或版本与发布记录不符')
}

async function update(version, digest) {
  const path = archive(version)
  const manifest = JSON.parse(readFileSync(MANIFEST, 'utf8'))
  const current = currentVersion(manifest)
  if (!isNewer(version, current)) throw new Error('目标版本必须高于文档站当前版本')
  const url = `https://github.com/${SOURCE}/releases/download/v${version}/${filename(version)}`
  const response = await fetch(url, {signal: AbortSignal.timeout(60000)})
  if (!response.ok) throw new Error(`下载 Starter 正式版失败，状态码 ${response.status}`)
  const data = Buffer.from(await response.arrayBuffer())
  verifyPackage(data, version, digest)
  manifest.dependencies[PACKAGE] = 'file:vendor/' + filename(version)
  writeFileSync(path, data)
  writeFileSync(MANIFEST, JSON.stringify(manifest, null, 2) + '\n')
  if (current === '0.1.0') {
    // 只在升级草稿中撤去旧补丁，原生覆盖能力由独立的只读 PR 工作流验收。
    const workspace = readFileSync(WORKSPACE, 'utf8')
    const entry = "  '@wcpe/taboolib-starter@0.1.0': " + PATCH.slice('website/'.length) + '\n'
    if (!workspace.includes(entry)) throw new Error('请核对旧版 Starter 补丁配置')
    writeFileSync(WORKSPACE, workspace.replace(entry, ''))
    unlinkSync(PATCH)
  }
  execFileSync('pnpm', ['install', '--lockfile-only', '--no-frozen-lockfile', '--ignore-scripts'],
    {cwd: 'website', stdio: 'inherit'})
  unlinkSync(archive(current))
}

export function propose(version, digest, execute = run, read = readFileSync) {
  const path = archive(version)
  if (currentVersion(JSON.parse(read(MANIFEST, 'utf8'))) !== version) throw new Error('待提交的 Starter 版本不符')
  if (alreadyProposed(version, execute)) return
  verifyPackage(read(path), version, digest)
  const ref = 'refs/heads/' + branch(version)
  const old = JSON.parse(execute('git', 'show', 'HEAD:' + MANIFEST))
  const paths = [archive(currentVersion(old)), path, MANIFEST, LOCK]
  if (currentVersion(old) === '0.1.0') paths.push(WORKSPACE, PATCH)
  execute('git', 'add', '--', ...paths)
  const staged = execute('git', 'diff', '--cached', '--no-renames', '--name-only').split('\n')
  if (staged.length !== paths.length || !paths.every(file => staged.includes(file))) throw new Error('暂存区与预期的依赖文件不符')
  const title = `chore(docs): 更新 TabooLib Starter 至 ${version}`
  const link = `https://github.com/${SOURCE}/releases/tag/v${version}`
  const git = (...args) => execute('git', '-c', 'credential.helper=!gh auth git-credential', ...args)

  // 只有分支内容完全相同才允许接续上次未完成的草稿。
  if (git('ls-remote', '--heads', 'origin', ref)) {
    git('fetch', '--no-tags', 'origin', ref)
    if (git('rev-parse', 'FETCH_HEAD^{tree}') !== git('write-tree')) throw new Error('同名分支已有其他改动，请人工核对')
  } else {
    git('-c', 'user.name=github-actions[bot]', '-c', 'user.email=41898282+github-actions[bot]@users.noreply.github.com',
      'commit', '-m', title, '-m', `同步 Starter 正式版 v${version} 的生成器包和文档站依赖锁文件。`)
    git('push', 'origin', `HEAD:${ref}`)
  }
  const body = `同步 [Starter v${version}](${link}) 的正式附件和 pnpm 锁文件。\n\n` +
    `附件摘要为 \`${digest}\`。请先在隔离环境完成四种工程验收并将更新后的推荐清单提交到此草稿。确认原生版本覆盖和 Docs Sync 通过后再手动合并。`
  return execute('gh', 'pr', 'create', '--repo', TARGET, '--draft', '--base', 'main',
    '--head', branch(version), '--title', title, '--body', body)
}

if (import.meta.url === pathToFileURL(process.argv[1]).href) {
  const {VERSION, DIGEST} = process.env
  switch (process.argv[2]) {
    case 'check': check(); break
    case 'update': await update(VERSION, DIGEST); break
    case 'propose': console.log(propose(VERSION, DIGEST) ?? '该版本已有 PR'); break
    default: throw new Error('请选择 check、update 或 propose')
  }
}
