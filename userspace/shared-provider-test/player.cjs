const fs = require('node:fs')
const path = require('node:path')
const mineflayer = require(require.resolve('mineflayer', { paths: [path.join(__dirname, '../e2e-harness/e2e-bot')] }))
const [, , port, version, results, stage, live] = process.argv
const expected = stage === 'join' ? ['SharedAlpha', 'SharedBeta'] : ['SharedAlpha']
const bot = mineflayer.createBot({ host: '127.0.0.1', port: Number(port), username: 'SharedTester', auth: 'offline', version })
const observed = new Set()
const required = stage === 'join' ? ['title', 'actionbar', 'scoreboard', 'removed', 'team', 'particle', 'sign', 'menu'] : ['sign', 'menu']
bot.on('windowOpen', window => {
    // 开窗包可能先于菜单构建后的栏位同步包到达。
    observed.add('window')
    const until = Date.now() + 16000
    const ready = setInterval(async () => {
        if (bot.currentWindow !== window || Date.now() > until) {
            clearInterval(ready)
            return
        }
        if (window.slots[4]?.name !== 'emerald') return
        if (live === '1' && stage === 'join' && !fs.existsSync(path.join(results, 'SharedAlpha-peerDisabled.properties'))) return
        clearInterval(ready)
        observed.add('emerald')
        try {
            await bot.clickWindow(4, 0, 0)
            observed.add('menu')
        } catch (error) {
            console.error(error)
        } finally {
            setTimeout(() => {
                if (bot.currentWindow === window) bot.closeWindow(window)
            }, 300)
        }
    }, 100)
})
let scoreboard
bot._client.on('packet', (data, meta) => {
    if (meta.name === 'open_sign_entity') {
        observed.add('sign')
        setTimeout(() => {
            bot._client.write('update_sign', {
                location: data.location, isFrontText: data.isFrontText !== false,
                text1: 'E2E', text2: '', text3: '', text4: ''
            })
        }, 100)
    }
    if (meta.name === 'world_particles') observed.add('particle')
    if (meta.name === 'scoreboard_objective') {
        if (JSON.stringify(data).includes('UPDATED')) {
            scoreboard = data.name
            observed.add('scoreboard')
        }
        if (scoreboard && data.name === scoreboard && data.action === 1) observed.add('removed')
    }
    if (['teams', 'scoreboard_team'].includes(meta.name) && JSON.stringify(data).includes('E2E')) observed.add('team')
})
bot.on('title', text => {
    if (JSON.stringify(text).includes('E2E_TITLE')) observed.add('title')
})
bot.on('actionBar', text => {
    if (text.toString().includes('E2E_ACTION')) observed.add('actionbar')
})
let finished = false
const timeout = setTimeout(() => {
    console.error('等待测试插件的玩家回调超时')
    process.exit(1)
}, 150000)
bot.on('error', error => console.error(error))
bot.on('kicked', reason => console.error(reason))
bot.once('spawn', () => {
    let ready
    const check = setInterval(() => {
        if (!expected.every(name => fs.existsSync(path.join(results, name + '-' + stage + '.properties')))) return
        ready ??= Date.now()
        const missing = required.filter(name => !observed.has(name))
        if (missing.length && Date.now() - ready < 5000) return
        clearInterval(check)
        fs.writeFileSync(path.join(results, 'client-' + stage + '.json'), JSON.stringify({ observed: [...observed], missing }))
        finished = true
        bot.quit()
    }, 250)
})
bot.once('end', () => {
    clearTimeout(timeout)
    process.exit(finished ? 0 : 1)
})
