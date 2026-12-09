'use strict'

const { runBot } = require('@wcpe/mc-testkit-bot')
const runTaboolibFull = require('./scenarios/taboolibFull')

runBot({
  scenarios: {
    'taboolib-full': runTaboolibFull,
    // 探针收集逻辑与 full 场景一致；key 必须与 mc-testkit 场景 id 对齐。
    'folia-thread-model': runTaboolibFull
  }
})
