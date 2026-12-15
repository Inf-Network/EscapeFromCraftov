// Opt-in hooks for run.js memory baseline|diagnostic. Never attach to a caller-supplied PID.
const assert = require('node:assert/strict')
const { execFileSync, execFile } = require('node:child_process')
const fs = require('node:fs')
const path = require('node:path')
const { promisify } = require('node:util')
const { setTimeout: sleep } = require('node:timers/promises')
const root = path.resolve(__dirname, '../../..')
const mib = n => +(n / 1048576).toFixed(3)
const quantile = (values, q) => values.toSorted((a, b) => a - b)[Math.ceil(q * values.length) - 1]
const read = (cmd, ...args) => execFileSync(cmd, args, { encoding: 'utf8', timeout: 5000 }).trim()

function verify (child, cwd, port) {
  assert(Number.isSafeInteger(child.pid) && child.pid > 1 && child.exitCode === null && !child.signalCode && !child.killed)
  const pid = String(child.pid)
  assert.equal(path.dirname(fs.realpathSync(cwd)), path.join(root, 'build'))
  assert.match(path.basename(cwd), /^raid-(baseline|diagnostic|rotation|before|after|soak)-[a-zA-Z0-9]+$/)
  assert.equal(read('ps', '-p', pid, '-o', 'ppid='), String(process.pid))
  assert.equal(read('lsof', '-nP', '-a', '-p', pid, '-d', 'cwd', '-Fpn').replace('\nfcwd', ''), `p${pid}\nn${cwd}`)
  const listener = read('lsof', '-nP', '-a', '-p', pid, `-iTCP:${port}`, '-sTCP:LISTEN', '-Fpn')
  assert.equal(listener.replace(/\nf\d+/g, ''), `p${pid}\nn127.0.0.1:${port}`)
  assert.equal(child.spawnargs.at(-1), 'RaidProbe')
}

function memoryMap (args) {
  const [mode] = args
  const guards = mode === 'baseline' && args.length === 2 && args[1] === '--guards'
  assert(guards || (args.length === 1 && ['baseline', 'diagnostic', 'rotation'].includes(mode)), 'run.js memory baseline [--guards]|diagnostic|rotation')
  for (const key of ['PROFILE', 'PACING', 'SCHEDULER_TRIAL', 'HEAP_TRIAL', 'CHECK_ADMISSION', 'JAVA_TOOL_OPTIONS', 'JDK_JAVA_OPTIONS', '_JAVA_OPTIONS']) {
    assert(!process.env[key], `Unset ${key} before measuring`)
  }
  const diagnostic = mode === 'diagnostic'
  const port = guards ? 26215 : diagnostic ? 27122 : 27121
  const flags = ['-Dcraftov.memoryMap=true']
  if (guards) flags.push('-Dcraftov.guardProbe=true')
  if (mode === 'rotation') flags.push('-Dcraftov.rotationProbe=true')
  if (process.env.ROTATION_JFR) {
    assert(mode === 'rotation' && process.env.ROTATION_JFR === '1')
    flags.push('-XX:StartFlightRecording=filename=rotation.jfr,settings=profile,dumponexit=true,jdk.ObjectAllocationSample#throttle=off')
  }
  if (diagnostic) flags.push('-XX:NativeMemoryTracking=summary')
  const captures = []
  return { mode, port, flags, guards,
    async capture ({ child, cwd, ticks, start, summary, sample }) {
      const window = ticks.slice(start)
      const last = window.at(-1)
      assert(last.length === 17 && last[12] > 0 && last[13] >= last[12] && last[15] >= 0)
      Object.assign(summary, { endUsedMiB: mib(last[12]), endCommittedMiB: mib(last[13]),
        peakUsedMiB: mib(Math.max(...window.map(t => t[12]))), peakCommittedMiB: mib(Math.max(...window.map(t => t[13]))),
        directMiB: mib(last[15]), directCount: last[16], bases: last[14] })
      if (!diagnostic) return
      const attach = async (...command) => {
        verify(child, cwd, port)
        const { stdout } = await promisify(execFile)('jcmd', [String(child.pid), ...command],
          { cwd, timeout: 15000, maxBuffer: 8 * 1024 * 1024, env: { PATH: process.env.PATH, LANG: 'en_US.UTF-8' } })
        assert(stdout.startsWith(child.pid + ':'))
        return stdout
      }
      const before = performance.now()
      const histogram = await attach('GC.class_histogram')
      const nmt = await attach('VM.native_memory', 'summary', 'scale=KB')
      await sleep(200)
      const after = ticks.at(-1)
      assert.equal(after[3], summary.raids)
      assert.equal(after[2], 8)
      const record = { name: summary.name, pauseWindowMs: Math.round(performance.now() - before),
        rssMiB: +sample().rss.toFixed(2), usedMiB: mib(after[12]), committedMiB: mib(after[13]),
        directMiB: mib(after[15]), directCount: after[16] }
      // Histograms contain class names and counts only. Keep the local text until aggregation.
      fs.writeFileSync(path.join(cwd, summary.name + '.histo'), histogram)
      fs.writeFileSync(path.join(cwd, summary.name + '.nmt'), nmt)
      captures.push(record)
    },
    finish (report, ticks, cwd) {
      const warm = report.phases[0]
      const restored = t => t[2] === 8 && !t[3] && !t[4] && !t[5] && t[6] === warm.chunks && !t[7] && t[14] === warm.bases
      assert(ticks.slice(-100).every(restored))
      const returned = ticks.findLastIndex(t => !restored(t)) + 1
      const closed = ticks.findLastIndex(t => t[3] !== 0) + 1
      assert(closed && returned >= closed)
      assert.deepEqual(report.settlements, [8, 8, 8])
      assert.equal(captures.length, diagnostic ? 5 : 0)
      assert.deepEqual(report.phases.map(p => p.raids), [0, 1, 4, 4, 0])
      Object.assign(report, { mode, captures, retainedWarmTicks: ticks.length - returned,
        recoveryMs: Math.round((ticks[returned][10] - ticks[closed][10]) / 1e6),
        peakCommittedMiB: mib(Math.max(...ticks.map(t => t[13]))), peakUsedMiB: mib(Math.max(...ticks.map(t => t[12]))),
        workP99ms: quantile(ticks.map(t => t[1]), .99), workMaxMs: Math.max(...ticks.map(t => t[1])) })
      fs.writeFileSync(path.join(cwd, 'report.json'), JSON.stringify(report, null, 2) + '\n')
    }
  }
}

module.exports = { memoryMap, verify }
