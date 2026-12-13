// Recompute the published rows without a running server or installed bot dependencies.
const assert = require('node:assert/strict')
const fs = require('node:fs')
const path = require('node:path')

const files = process.argv.slice(2)
if (!files.length) {
  for (const target of ['paper', 'minestom']) files.push(path.join(__dirname, '../../docs/benchmarks', target + '.json'))
}

function latency (logins, key) {
  const values = logins.map(entry => entry[key]).sort((a, b) => a - b)
  const median = (values[3] + values[4]) / 2
  return `${median.toFixed(1)} (${values[0].toFixed(1)}–${values[7].toFixed(1)})`
}

for (const file of files) {
  const data = JSON.parse(fs.readFileSync(file, 'utf8'))
  assert.equal(data.logins.length, 8)
  assert.equal(new Set([data.warmup, ...data.logins].map(entry => entry.username)).size, 9)
  for (const { loginMs, spawnMs } of data.logins) assert(loginMs > 0 && loginMs <= spawnMs && spawnMs < 20000)
  console.log(`${data.target} | login ms ${latency(data.logins, 'loginMs')} | spawn ms ${latency(data.logins, 'spawnMs')}`)
  for (const [phase, clients, seconds] of [[data.empty, 0, 15], [data.idle, 8, 30]]) {
    const { points } = phase
    assert.equal(phase.clients, clients)
    assert.equal(points.length, seconds + 1)
    points.forEach(([ms, rss, cpu], i) => {
      assert(Math.abs(ms - i * 1000) < 500 && rss > 0 && cpu >= 0)
      if (i) assert(cpu >= points[i - 1][2])
    })
    const rss = points.map(row => row[1] / 1024)
    const mean = rss.reduce((a, b) => a + b) / rss.length
    const duration = (points.at(-1)[0] - points[0][0]) / 1000
    const cpu = (points.at(-1)[2] - points[0][2]) / duration * 100
    assert(Math.abs(mean - phase.rssMeanMiB) <= 0.0051 && Math.abs(cpu - phase.cpuPct) <= 0.0051)
    console.log(`${clients} clients | RSS MiB ${mean.toFixed(2)} (${Math.min(...rss).toFixed(2)}–${Math.max(...rss).toFixed(2)}) | CPU ${cpu.toFixed(2)}%`)
  }
}
