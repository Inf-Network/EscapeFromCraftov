const { spawn } = require('node:child_process')
const { setTimeout: sleep } = require('node:timers/promises')

// detached creates a fresh session on macOS. mixed.py keeps both JVMs in that group.
// Even if the parent exits early, its clients cannot outlive this bounded cleanup.
async function mixedProcess (python, args, options, wait, { timeout = 300000, grace = 15000, reap = 3000 } = {}) {
  const child = spawn(python, args, { ...options, detached: true })
  let failure, closed = false
  child.once('error', error => { failure = error })
  child.once('close', () => { closed = true })
  const group = signal => {
    if (!child.pid) return false
    try { return process.kill(-child.pid, signal) } catch (error) {
      if (error.code !== 'ESRCH') throw error
      return false
    }
  }
  const drained = async ms => {
    const deadline = Date.now() + ms
    while (Date.now() < deadline && (!closed || group(0))) await sleep(50)
    return closed && !group(0)
  }
  try {
    await wait(() => {
      if (failure) throw failure
      return closed
    }, 'mixed vanilla clients', timeout)
    if (failure) throw failure
    if (child.exitCode !== 0) throw Error(`Mixed client exited ${child.signalCode || child.exitCode}`)
    if (group(0)) throw Error('Mixed client exited before its workers')
  } finally {
    if (!closed || group(0)) {
      group('SIGTERM')
      if (!await drained(grace)) {
        group('SIGKILL')
        if (!await drained(reap)) {
          child.unref()
          throw Error(`Mixed process group ${child.pid} failed to exit after SIGKILL`)
        }
      }
    }
  }
}
module.exports = mixedProcess
