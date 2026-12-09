'use strict'

/**
 * TabooLib full 场景：入服后监听服务端探针包，收到 E2E_PROBE_COLLECT 时经聊天回报。
 *
 * 探针名与历史 scripts/e2e/bot 对齐；判定真源仍在 harness（合并探针后写 RESULT_FILE）。
 */
module.exports = async function runTaboolibFull (context) {
  const { bot, config, log } = context
  const probes = new Set()
  const username = config.username || bot.username
  let e2eScoreboardName = null
  const legacyTeams = new Map()

  function emitProbe (name) {
    if (!probes.has(name)) {
      probes.add(name)
      log(`probe ${name}`)
      console.log(`[E2E-PROBE] ${name}`)
    }
  }

  function inspectScoreboard (scoreboard) {
    const title =
      scoreboard && scoreboard.title && scoreboard.title.toString
        ? scoreboard.title.toString()
        : String(scoreboard ? scoreboard.title : '')
    if (title.includes('UPDATED')) {
      e2eScoreboardName = scoreboard.name
      emitProbe('SCOREBOARD_TITLE')
    }
  }

  function inspectTeam (team) {
    if (!team) return
    const members = Array.isArray(team.members) ? team.members : Object.keys(team.membersMap || {})
    if (!members.includes(username)) return
    const prefix = team.prefix ? team.prefix.toString() : ''
    const suffix = team.suffix ? team.suffix.toString() : ''
    const color = team.color ?? team.formatting
    const hasRedColor = color === 'red' || color === 12
    if (prefix.includes('[E2E]') && suffix.includes('!') && hasRedColor) emitProbe('TEAM')
  }

  function inspectTeamPacket (packet) {
    const teamName = packet.team || packet.name
    if (packet.mode === 1) {
      legacyTeams.delete(teamName)
      return
    }
    if (packet.mode === 0) {
      legacyTeams.set(teamName, packet)
    }
    if (packet.players && packet.players.includes(username)) {
      const prefix = packet.prefix ? String(packet.prefix) : ''
      const suffix = packet.suffix ? String(packet.suffix) : ''
      if (prefix.includes('[E2E]') && suffix.includes('!')) emitProbe('TEAM')
    }
  }

  function collectText (value) {
    if (value === null || value === undefined) return ''
    if (typeof value === 'string') return value
    if (Array.isArray(value)) return value.map(collectText).join('')
    if (typeof value === 'object') return Object.values(value).map(collectText).join('')
    return ''
  }

  function inspectScoreboardPacket (packet) {
    if ((packet.action === 0 || packet.action === 2) && collectText(packet.displayText).includes('UPDATED')) {
      e2eScoreboardName = packet.name
      emitProbe('SCOREBOARD_TITLE')
    }
    if (packet.action === 1 && packet.name === e2eScoreboardName) emitProbe('SCOREBOARD_REMOVED')
  }

  let signReplyTimer = null
  function replySignEditor (packet) {
    if (signReplyTimer !== null) clearTimeout(signReplyTimer)
    signReplyTimer = setTimeout(() => {
      signReplyTimer = null
      try {
        bot._client.write('update_sign', {
          location: packet.location,
          isFrontText: packet.isFrontText !== false,
          text1: 'E2E',
          text2: '',
          text3: '',
          text4: ''
        })
      } catch (error) {
        log(`sign reply failed: ${error.message}`)
      }
    }, 100)
  }
  bot.once('end', () => {
    if (signReplyTimer !== null) clearTimeout(signReplyTimer)
  })

  bot.on('spawn', () => {
    log(`spawn as ${username}, action=${config.action}`)
  })

  bot.on('title', (text, type) => {
    const value = typeof text === 'string' ? text : JSON.stringify(text)
    if (type === 'title' && value.includes('E2E_TITLE')) emitProbe('TITLE')
  })

  bot.on('actionBar', (message) => {
    if (message.toString().includes('E2E_ACTION')) emitProbe('ACTION_BAR')
  })

  bot.on('scoreboardCreated', inspectScoreboard)
  bot.on('scoreboardTitleChanged', inspectScoreboard)
  bot.on('scoreboardDeleted', (scoreboard) => {
    if (scoreboard && scoreboard.name === e2eScoreboardName) emitProbe('SCOREBOARD_REMOVED')
  })

  bot.on('teamCreated', inspectTeam)
  bot.on('teamUpdated', inspectTeam)

  function reportProbes () {
    return `E2E_PROBES:${Array.from(probes).join(',')}`
  }

  // Folia 1.20.4 的系统广播未必会触发 mineflayer 的 message 事件；
  // 探针集合变化时主动回报，服务端监听器会在任意时刻合并，不依赖收集广播。
  let lastReportedProbes = ''
  const probeReportTimer = setInterval(() => {
    const payload = reportProbes()
    if (probes.size > 0 && payload !== lastReportedProbes) {
      lastReportedProbes = payload
      bot.chat(payload)
    }
  }, 500)
  bot.once('end', () => clearInterval(probeReportTimer))

  bot.on('message', (message) => {
    const text = message.toString()
    if (text.includes('E2E_PROBE_COLLECT')) {
      const payload = Array.from(probes).join(',')
      log(`collect probes -> ${payload || '(empty)'}`)
      bot.chat(`E2E_PROBES:${payload}`)
      return
    }
    if (text.includes('E2E_SIGN')) emitProbe('SIGN_CALLBACK')
    if (text.includes('E2E_AI_LIFECYCLE')) emitProbe('AI_LIFECYCLE')
    if (text.includes('E2E_AI_NAVIGATION_ENTITY')) emitProbe('AI_NAVIGATION_ENTITY')
    if (text.includes('E2E_AI_NAVIGATION_LOCATION')) emitProbe('AI_NAVIGATION_LOCATION')
  })

  bot._client.on('packet', (data, packetMeta) => {
    if (packetMeta.name === 'scoreboard_team' || packetMeta.name === 'teams') {
      inspectTeamPacket(data)
    }
    if (packetMeta.name === 'scoreboard_objective') {
      inspectScoreboardPacket(data)
    }
    if (packetMeta.name === 'open_sign_entity') {
      replySignEditor(data)
    }
  })

  // 保持在线直到 harness 关服；探针由 E2E_PROBE_COLLECT 触发回报
  await new Promise((resolve) => {
    bot.once('end', resolve)
  })
  log(`bot ended, probes=${Array.from(probes).join(',')}`)
}
