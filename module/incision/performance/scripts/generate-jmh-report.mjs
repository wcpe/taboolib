// 从 JMH 原始结果复算六个节点和两种后端的指标，输出可重现的表格与图表。
import {mkdirSync, readdirSync, readFileSync, writeFileSync} from 'node:fs'
import {join} from 'node:path'
import {parseArgs} from 'node:util'
import {createCanvas} from '@napi-rs/canvas'

const nodes = ['1.12.2-paper', '1.16.5-paper', '1.20.6-paper', '1.21.11-paper', '26.1.2-spigot', '26.2-paper']
const backends = ['jvmti', 'instrumentation']
const benchmarks = ['baseline', 'lead', 'leadTrail', 'predicateTrue', 'spliceProceed', 'siteInvoke']
const advice = benchmarks.slice(1)
const colors = ['#2464bd', '#bc460d', '#16866b', '#8e41ad', '#99641c']
const {values} = parseArgs({options: {'result-root': {type: 'string'}}})
const root = values['result-root']
if (!root) throw new Error('请通过 --result-root 指定包含 raw/ 目录的结果根目录')

const rows = []
const lookup = new Map()
const get = (node, backend, benchmark) => lookup.get([node, backend, benchmark].join('/'))
for (const file of readdirSync(join(root, 'raw')).filter(file => file.endsWith('.json')).sort()) {
  const match = /^(.+)-java(\d+)-(jvmti|instrumentation)\.json$/.exec(file)
  if (!match || !nodes.includes(match[1])) throw new Error(`未知的 JMH 文件名 ${file}`)
  const [, node, java, backend] = match
  const entries = JSON.parse(readFileSync(join(root, 'raw', file), 'utf8'))
  if (entries.length !== benchmarks.length) throw new Error(`${file} 的基准数量不正确`)
  for (const entry of entries) {
    const metric = entry.primaryMetric
    const benchmark = entry.benchmark.split('.').at(-1)
    if (!benchmarks.includes(benchmark) || get(node, backend, benchmark)) {
      throw new Error(`${file} 中存在未知或重复的基准 ${benchmark}`)
    }
    if (metric.scoreUnit !== 'ns/op' || ![metric.score, metric.scoreError, ...metric.scoreConfidence].every(Number.isFinite)) {
      throw new Error(`${file} 的单位或测量值无效`)
    }
    const row = {
      node, java: Number(java), backend, benchmark,
      score_ns_op: metric.score, score_error_ns_op: metric.scoreError,
      confidence_low_ns_op: metric.scoreConfidence[0], confidence_high_ns_op: metric.scoreConfidence[1],
      jdk_version: entry.jdkVersion, vm_name: entry.vmName, vm_version: entry.vmVersion,
      warmup_iterations: entry.warmupIterations, measurement_iterations: entry.measurementIterations,
      measurement_time: entry.measurementTime, threads: entry.threads, forks: entry.forks,
      raw_samples: JSON.stringify(metric.rawData),
    }
    rows.push(row)
    lookup.set([node, backend, benchmark].join('/'), row)
  }
}
if (rows.length !== nodes.length * backends.length * benchmarks.length) throw new Error('JMH 结果矩阵不完整')
for (const row of rows) {
  const baseline = get(row.node, row.backend, 'baseline')
  row.overhead_ns_op = row.score_ns_op - baseline.score_ns_op
  // 假定两次测量相互独立，误差传播只用于图中的误差棒。原始置信区间保留在 CSV 中。
  row.overhead_error_ns_op = Math.hypot(row.score_error_ns_op, baseline.score_error_ns_op)
  row.score_multiplier = row.score_ns_op / baseline.score_ns_op
  row.overhead_multiplier = row.overhead_ns_op / baseline.score_ns_op
}

function csv(name, records) {
  const fields = Object.keys(records[0])
  function cell(value, field) {
    const text = typeof value === 'number' && Number.isInteger(value) && /_(ns_op|multiplier)$/.test(field)
      ? value.toFixed(1) : String(value)
    return /[,"\r\n]/.test(text) ? '"' + text.replaceAll('"', '""') + '"' : text
  }
  const lines = [fields.join(','), ...records.map(record => fields.map(key => cell(record[key], key)).join(','))]
  writeFileSync(join(root, 'data', name + '.csv'), '\uFEFF' + lines.join('\r\n') + '\r\n')
}

const mean = values => values.reduce((sum, value) => sum + value, 0) / values.length
const aggregate = backends.flatMap(backend => advice.map(benchmark => {
  const group = nodes.map(node => get(node, backend, benchmark))
  const costs = group.map(row => row.overhead_ns_op).sort((a, b) => a - b)
  const mid = costs.length / 2
  return {
    backend, benchmark,
    mean_overhead_ns_op: mean(costs).toFixed(6),
    median_overhead_ns_op: mean(costs.slice(mid - 1, mid + 1)).toFixed(6),
    geomean_overhead_multiplier: Math.exp(mean(group.map(row => Math.log(row.overhead_multiplier)))).toFixed(6),
  }
}))

mkdirSync(join(root, 'data'), {recursive: true})
mkdirSync(join(root, 'charts'), {recursive: true})
csv('jmh-summary', rows)
csv('jmh-aggregate', aggregate)

function chart(name, width, height, title, draw) {
  const canvas = createCanvas(width * 2, height * 2)
  const ctx = canvas.getContext('2d')
  ctx.scale(2, 2)
  ctx.fillStyle = 'white'
  ctx.fillRect(0, 0, width, height)
  function text(label, x, y, size = 12, align = 'center', color = '#21304a') {
    ctx.font = `${size}px "Noto Sans CJK SC", "Microsoft YaHei", sans-serif`
    ctx.fillStyle = color
    ctx.textAlign = align
    ctx.fillText(String(label), x, y)
  }
  function line(x1, y1, x2, y2, color = '#d7dee6', weight = 1) {
    ctx.beginPath()
    ctx.moveTo(x1, y1)
    ctx.lineTo(x2, y2)
    ctx.strokeStyle = color
    ctx.lineWidth = weight
    ctx.stroke()
  }
  function point(x, y, index) {
    ctx.fillStyle = colors[index]
    ctx.beginPath()
    if (index === 0) ctx.arc(x, y, 4, 0, 2 * Math.PI)
    else if (index === 1) ctx.rect(x - 4, y - 4, 8, 8)
    else if (index === 4) {
      ctx.rect(x - 5, y - 1.5, 10, 3)
      ctx.rect(x - 1.5, y - 5, 3, 10)
    } else {
      for (let i = 0; i < index + 1; i++) {
        const a = 2 * Math.PI * i / (index + 1)
        ctx.lineTo(x + 6 * Math.sin(a), y - 6 * Math.cos(a))
      }
    }
    ctx.fill()
  }
  function legend(names) {
    const step = 134
    names.forEach((value, i) => {
      const x = (width - step * names.length) / 2 + step * i + 14
      point(x, 64, i)
      text(value, x + 10, 68, 13, 'left')
    })
  }
  text(title, width / 2, 34, 20)
  draw({ctx, text, line, point, legend})
  writeFileSync(join(root, 'charts', name + '.png'), canvas.toBuffer('image/png'))
}

chart('overhead-by-version', 1300, 900, 'Incision 各服务端与 JVM 版本的稳态额外耗时（ns/op）',
  ({text, line, point, legend}) => {
    legend(backends)
    advice.forEach((name, i) => {
      const left = (i % 2) * 640 + 70
      const top = Math.floor(i / 2) * 270 + 120
      const points = backends.map(backend => nodes.map(node => get(node, backend, name)))
      const low = Math.min(...points.flat().map(row => row.overhead_ns_op - row.overhead_error_ns_op))
      const high = Math.max(...points.flat().map(row => row.overhead_ns_op + row.overhead_error_ns_op))
      const x = j => left + 104 * j
      const y = v => top + 192 - 184 * (v - low) / (high - low || 1)
      text(name, left + 260, top - 12, 15)
      for (let k = 0; k <= 4; k++) {
        const v = low + k * (high - low) / 4
        line(left, y(v), x(5), y(v))
        text(v.toFixed(1), left - 9, y(v) + 4, 11, 'right')
      }
      nodes.forEach((node, j) => text(node, x(j), top + 216, 11))
      points.forEach((series, index) => series.forEach((row, j) => {
        const cost = row.overhead_ns_op
        const px = x(j)
        const color = colors[index]
        if (j) line(x(j - 1), y(series[j - 1].overhead_ns_op), px, y(cost), color, 1.5)
        const y1 = y(cost - row.overhead_error_ns_op)
        const y2 = y(cost + row.overhead_error_ns_op)
        line(px, y1, px, y2, color)
        for (const py of [y1, y2]) line(px - 4, py, px + 4, py, color)
        point(px, y(cost), index)
      }))
    })
  })

chart('backend-comparison', 820, 810, '两种后端的额外耗时对比（每个点对应一个服务端节点）',
  ({ctx, text, line, point, legend}) => {
    legend(advice)
    const costs = rows.filter(row => row.benchmark !== 'baseline').map(row => row.overhead_ns_op)
    const low = Math.floor(Math.min(...costs) / 10) * 10 - 5
    const high = Math.ceil(Math.max(...costs) / 10) * 10 + 5
    const pos = v => (v - low) * 620 / (high - low)
    text('Instrumentation（ns/op）', 98, 105, 12, 'left')
    text('JVMTI（ns/op）', 410, 796, 13)
    for (let i = 0; i <= 8; i++) {
      const v = low + i * (high - low) / 8
      const offset = pos(v)
      line(100, 740 - offset, 720, 740 - offset)
      line(100 + offset, 740, 100 + offset, 120)
      text(v.toFixed(1), 90, 744 - offset, 11, 'right')
      text(v.toFixed(1), 100 + offset, 760, 11)
    }
    ctx.setLineDash([5, 5])
    line(100, 740, 720, 120, '#555')
    text('虚线表示耗时相等', 710, 724, 12, 'right')
    ctx.globalAlpha = 0.82
    advice.forEach((name, i) => {
      for (const node of nodes) {
        const x = get(node, 'jvmti', name).overhead_ns_op
        const y = get(node, 'instrumentation', name).overhead_ns_op
        point(100 + pos(x), 740 - pos(y), i)
      }
    })
  })

chart('normalized-overhead', 1380, 530, '相对于基准方法的额外耗时倍数（对数坐标）',
  ({ctx, text, line, legend}) => {
    legend(advice)
    const logs = rows.filter(row => row.benchmark !== 'baseline').map(row => Math.log10(row.overhead_multiplier))
    const min = Math.floor(Math.min(...logs))
    const max = Math.ceil(Math.max(...logs))
    if (!Number.isFinite(min) || !Number.isFinite(max)) throw new Error('对数坐标要求额外耗时为正数')
    const y = v => 472 - (v - min) * 345 / (max - min || 1)
    backends.forEach((backend, i) => {
      const left = 85 + 675 * i
      text(backend, left + 287, 106, 16)
      for (let k = min; k <= max; k += 0.25) {
        line(left, y(k), left + 576, y(k))
        text((10 ** k).toFixed(1), left - 8, y(k) + 4, 11, 'right')
      }
      nodes.forEach((node, j) => {
        const x = left + j * 96 + 48
        text(node, x, 494, 11)
        advice.forEach((name, k) => {
          const top = y(Math.log10(get(node, backend, name).overhead_multiplier))
          ctx.fillStyle = colors[k]
          ctx.fillRect(x - 35 + k * 14, top, 13, 472 - top)
        })
      })
    })
  })

chart('score-heatmap', 1450, 510, '完整 JMH 测量矩阵（ns/op）', ({ctx, text}) => {
  const high = Math.max(...rows.map(row => row.score_ns_op))
  const columns = nodes.flatMap(node => backends.map(backend => [node, backend]))
  columns.forEach(([node, backend], i) => {
    const x = 135 + i * 106
    text(node, x + 53, 73, 12)
    text(backend, x + 53, 91, 11)
    benchmarks.forEach((name, j) => {
      const y = 110 + j * 55
      const value = get(node, backend, name).score_ns_op
      const t = value / high
      ctx.fillStyle = `hsl(${220 - 170 * t}, 72%, ${22 + t * 46}%)`
      ctx.fillRect(x, y, 105, 54)
      text(value.toFixed(1), x + 52, y + 32, 13, 'center', t < 0.42 ? 'white' : '#111827')
      if (!i) text(name, x - 12, y + 32, 13, 'right')
    })
  })
  for (let k = 0; k <= 300; k++) {
    const t = k / 300
    ctx.fillStyle = `hsl(${220 - 170 * t}, 72%, ${22 + t * 46}%)`
    ctx.fillRect(585 + k, 465, 1, 12)
  }
  text('0', 572, 475, 12, 'right')
  text(high.toFixed(1), 898, 475, 12, 'left')
})
console.log(`已生成 ${rows.length} 条明细、${aggregate.length} 条汇总及 4 张图表`)
