const fs = require('node:fs')
const path = require('node:path')

// Attempt every cleanup even if one service failed. A live database must keep its data directory.
async function cleanup ({ run, services, stop, pg, authPlay, listeners }) {
  const failed = []
  async function attempt (name, task) {
    try { await task() } catch { failed.push(name) }
  }
  const remove = name => attempt(name, () => fs.rmSync(path.join(run, name), { recursive: true, force: true }))
  for (const service of [...services].reverse()) await attempt(service.name + ' shutdown', () => stop(service))
  if (pg) await attempt('temporary PostgreSQL (check pg-data before removal)', () => pg.stop())
  for (const key of ['bridge-key', 'proxy/forwarding.secret', 'pg-password']) await remove(key)
  if (authPlay) {
    // Slash commands, pending SDL requests, synthetic player files and their backups are all temporary.
    for (const dir of ['glfw', 'local-java']) await remove(dir)
    await attempt('client directories', async () => {
      for (const dir of fs.readdirSync(run)) {
        if (/^(client|rejoin|guest)-[0-9.]+$/.test(dir)) await remove(dir)
      }
    })
    for (const dir of ['game', 'proxy']) {
      const child = services.find(s => s.name === dir)?.child
      if (child?.pid && child.exitCode === null && !child.signalCode) failed.push(`${dir} still running`)
      else await remove(dir)
    }
  } else {
    // Preserve diagnostic logs for the original non-account probes.
    await attempt('proxy JARs', async () => {
      const proxy = path.join(run, 'proxy')
      if (!fs.existsSync(proxy)) return
      for (const file of fs.readdirSync(proxy)) if (file.endsWith('.jar')) await remove('proxy/' + file)
    })
    for (const folder of ['libraries', 'cache', 'plugins']) await remove('proxy/' + folder)
  }
  await attempt('listener check', () => {
    if (listeners().length) throw Error('Listener left after shutdown')
  })
  if (failed.length) throw Error(`Incomplete cleanup in ${run}: ${failed.join(', ')}`)
}
module.exports = cleanup
