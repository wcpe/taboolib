// 启动一次性 Paper 实例，仅复制外部运行依赖和许可文件，不复用插件、世界或用户配置。
import {spawn, spawnSync} from 'node:child_process'
import {createHash} from 'node:crypto'
import {createServer} from 'node:net'
import {setTimeout as delay} from 'node:timers/promises'
import {cpSync, copyFileSync, existsSync, mkdirSync, mkdtempSync, readFileSync, readdirSync, writeFileSync} from 'node:fs'
import {delimiter, join} from 'node:path'
import {fileURLToPath} from 'node:url'

const here = fileURLToPath(new URL('.', import.meta.url))
export const PAPER = '1.20.1-196'
const paperHash = '234a9b32098100c6fc116664d64e36ccdb58b5b649af0f80bcccb08b0255eaea'
export const sha = bytes => createHash('sha256').update(bytes).digest('hex')

export function run(cmd, args, cwd, env, timeout = 900_000) {
  const result = spawnSync(cmd, args, {cwd, env, timeout, stdio: 'ignore'})
  if (result.status !== 0) throw new Error('验收进程未成功退出')
}

function obtain(file, source, url, expected, env) {
  if (source) copyFileSync(source, file)
  else run('curl', ['-q', '--fail', '--silent', '--location', '--proto', '=https', '--proto-redir', '=https',
    '--max-time', '180', '--retry', '2', '-A', 'TabooLib-Starter/1.0 (https://github.com/wcpe/taboolib)',
    '--output', file, url], here, env)
  if (sha(readFileSync(file)) !== expected) throw new Error('下载构件摘要不一致')
}

async function freePort() {
  const server = createServer()
  await new Promise((resolve, reject) => server.once('error', reject).listen(0, '127.0.0.1', resolve))
  const port = server.address().port
  await new Promise(resolve => server.close(resolve))
  return port
}

export class PresetFailure extends Error {
  constructor(receipt) {
    super('预设未通过')
    this.id = new Map([
      ['GreetingEmbedded', 'embedded'], ['GreetingShared', 'shared'],
      ['GreetingEmbeddedIoc', 'embedded-ioc'], ['GreetingSharedIoc', 'shared-ioc'],
    ]).get(receipt)
  }
}

async function launch(root, env, version, shared) {
  const port = await freePort()
  writeFileSync(join(root, 'server.properties'), [
    'server-ip=127.0.0.1', 'server-port=' + port, 'online-mode=false', 'enforce-secure-profile=false',
    'enable-rcon=false', 'enable-query=false', 'allow-nether=false', 'level-type=minecraft:flat',
    'generator-settings={"biome":"minecraft:plains","layers":[{"block":"minecraft:bedrock","height":1}]}',
    'generate-structures=false', 'view-distance=3', 'simulation-distance=3', 'max-players=1',
  ].join('\n'))
  writeFileSync(join(root, 'bukkit.yml'), 'settings:\n  allow-end: false\n')
  mkdirSync(join(root, 'plugins/bStats'))
  writeFileSync(join(root, 'plugins/bStats/config.yml'), 'enabled: false\n')
  const child = spawn('java', ['-Xms256m', '-Xmx1536m', '-XX:ActiveProcessorCount=3', '-Dfile.encoding=UTF-8',
    '-Duser.home=' + root, '-Djava.io.tmpdir=' + root, '-Dtaboolib.cache.mode=instance', '-Dstarter.port=' + port,
    '-Dstarter.shared=' + shared, '-Dstarter.version=' + version, '-jar', 'paper.jar', '--nogui'],
  {cwd: root, env: {...env, HOME: root}, stdio: ['pipe', 'ignore', 'ignore']})
  const done = new Promise(resolve => {
    child.once('error', () => resolve(-1))
    child.once('exit', code => resolve(code ?? -1))
  })
  child.stdin.on('error', () => {})
  const interrupt = () => child.kill('SIGTERM')
  process.once('SIGINT', interrupt)
  process.once('SIGTERM', interrupt)
  const result = join(root, 'verified')
  try {
    const limit = Date.now() + 300_000
    while (!existsSync(result) && Date.now() < limit) {
      if (await Promise.race([done, delay(400, null)]) !== null) break
    }
    child.stdin.end('stop\n')
    const exit = await Promise.race([done, delay(45_000, -1, {ref: false})])
    const receipt = readFileSync(result, 'utf8')
    if (receipt !== 'PASS') throw new PresetFailure(receipt)
    if (exit !== 0 || readFileSync(join(root, 'stopped'), 'utf8') !== 'PASS') {
      throw new Error('实服验收失败')
    }
  } finally {
    process.off('SIGINT', interrupt)
    process.off('SIGTERM', interrupt)
    if (child.exitCode === null) child.kill('SIGKILL')
    await done
  }
}

export function prepare(work, candidate, seed, env) {
  const paper = join(work, 'paper.jar')
  const provider = join(work, 'provider.jar')
  const v = candidate.components.taboolib
  obtain(paper, process.env.STARTER_PAPER_JAR,
    'https://fill-data.papermc.io/v1/objects/' + paperHash + '/paper-' + PAPER + '.jar', paperHash, env)
  const local = process.env.STARTER_PROVIDER_DIR
    ? join(process.env.STARTER_PROVIDER_DIR, 'TabooLibProvider-' + v + '.jar')
    : process.env.STARTER_PROVIDER_JAR
  obtain(provider, local,
    'https://github.com/wcpe/taboolib/releases/download/v' + v + '/TabooLibProvider-' + v + '.jar', candidate.providerSha256, env)
  copyFileSync(join(seed, 'eula.txt'), join(work, 'eula.txt'))
  for (const dir of ['cache', 'libraries', 'assets']) {
    const source = join(seed, dir)
    if (existsSync(source)) cpSync(source, join(work, dir), {recursive: true, filter: path =>
      !path.endsWith('/top') && (dir !== 'cache' || path === source || path.endsWith('/mojang_1.20.1.jar'))})
  }
  run('java', ['-Dpaperclip.patchonly=true', '-jar', 'paper.jar'], work, env)
  const libs = join(work, 'libraries')
  const cp = readdirSync(libs, {recursive: true}).filter(p => p.endsWith('.jar')).map(p => join(libs, p)).join(delimiter)
  mkdirSync(join(work, 'probe'))
  run('javac', ['-proc:none', '--release', '17', '-encoding', 'UTF-8', '-cp', cp, '-d', 'probe',
    join(here, 'src/main/java/taboolib/starterprobe/GreetingProbe.java')], work, env)
  run('jar', ['cf', 'probe.jar', '-C', 'probe', '.', '-C', here, 'plugin.yml'], work, env)
  return async (mode, jars) => {
    const root = mkdtempSync(join(work, 'paper-' + mode + '-'))
    mkdirSync(join(root, 'plugins'), {recursive: true})
    for (const file of ['eula.txt', 'paper.jar', 'cache', 'versions', 'libraries', 'assets']) {
      if (existsSync(join(work, file))) cpSync(join(work, file), join(root, file), {recursive: true})
    }
    copyFileSync(join(work, 'probe.jar'), join(root, 'plugins/probe.jar'))
    if (mode === 'shared') copyFileSync(provider, join(root, 'plugins/TabooLibProvider.jar'))
    for (const file of jars) copyFileSync(file, join(root, 'plugins', file.split('/').pop()))
    await launch(root, env, v, mode === 'shared')
  }
}
