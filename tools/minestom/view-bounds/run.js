// Real loopback server and one protocol client, with a fresh lobby per scenario.
const assert = require('node:assert/strict')
const { spawn, spawnSync, execFileSync } = require('node:child_process')
const { createHash, randomBytes, generateKeyPairSync, sign } = require('node:crypto')
const fs = require('node:fs')
const { createRequire } = require('node:module')
const path = require('node:path')
const { setTimeout: sleep } = require('node:timers/promises')

const root = path.resolve(__dirname, '../../..')
const load = createRequire(path.join(root, 'tools/bot/package.json'))
const mc = load('minecraft-protocol')
const { nameToMcOfflineUUID } = load('minecraft-protocol/src/datatypes/uuid')
const port = 27201
const channel = 'viewtest:snapshot'
const host = '127.0.0.1'
const libs = {
  control: 'build/control-lib',
  candidate: 'platform/minestom/build/install/craftov/lib'
}
const headless = '-Djava.awt.headless=true'
let interrupted
for (const signal of ['SIGINT', 'SIGTERM']) process.on(signal, () => { interrupted = Error(signal) })

function listener () {
  const r = spawnSync('lsof', ['-nP', '-a', `-iTCP:${port}`, '-sTCP:LISTEN', '-Fpn'], { encoding: 'utf8' })
  if (r.error || r.stderr || ![0, 1].includes(r.status)) throw r.error || Error(r.stderr)
  return r.stdout.split('\n').filter(s => /^[pn]/.test(s))
}

function square (radius, z0 = 1) {
  // The exported lobby's home is (0.5,65,18.5), in chunk (0,1).
  const points = new Set()
  for (let x = -radius; x <= radius; x++) {
    for (let z = z0 - radius; z <= z0 + radius; z++) points.add(`${x},${z}`)
  }
  return points
}

function outside (points, bounds) { return new Set([...points].filter(key => !bounds.has(key))) }

// Hold the protocol's configuration acknowledgement until the initial client settings have
// really been applied. The tested changes then occur in PLAY, independent of login timing.
class Client extends mc.Client {
  emit (event, ...args) {
    if (event !== 'finish_configuration') return super.emit(event, ...args)
    this.finish = () => super.emit(event, ...args)
    return true
  }
}

function settings (viewDistance) {
  return { locale: 'en_us', viewDistance, chatFlags: 0, chatColors: true, skinParts: 127, mainHand: 1,
    enableTextFiltering: false, enableServerListing: true, particleStatus: 'all' }
}

async function scenario (arm, cp, work, name, spec) {
  const { sequence, rapid } = spec
  const transfer = name === 'holding'
  const turnback = name === 'turnback'
  const cwd = fs.mkdtempSync(path.join(work, 'server-'))
  const username = 'View' + randomBytes(5).toString('hex')
  const keys = transfer && generateKeyPairSync('ed25519')
  const roster = path.join(cwd, 'roster')
  if (transfer) {
    const key = keys.publicKey.export({ type: 'spki', format: 'der' }).toString('base64')
    fs.writeFileSync(roster, `${nameToMcOfflineUUID(username)} ${key}\n`, { flag: 'wx' })
  }
  assert.deepEqual(listener(), [], '27201 is busy')
  const child = spawn('java', [headless, '-Dminestom.chunk-view-distance=6', `-javaagent:${work}/observer.jar`,
    '-cp', cp, 'ViewProbe'], {
    cwd,
    env: { PATH: process.env.PATH, HOME: cwd, TMPDIR: cwd, LANG: 'en_US.UTF-8', CRAFTOV_AUTH: 'local',
      ...(transfer ? { CRAFTOV_TOURNAMENT_ROSTER: roster } : {}),
      CRAFTOV_PORT: String(port), CRAFTOV_CONTENT: path.join(root, 'build/world-content') }
  })
  let client, closed, failure, log = '', reply
  const fail = err => { failure ??= err }
  child.on('error', fail)
  child.stdin.on('error', fail)
  child.once('close', () => { closed = true })
  for (const stream of [child.stdout, child.stderr]) {
    stream.setEncoding('utf8').on('data', part => { log += part })
  }
  async function wait (predicate, what, timeout = 12000) {
    const end = Date.now() + timeout
    for (;;) {
      if (interrupted || failure) throw interrupted || failure
      if (closed || child.exitCode != null || child.signalCode != null) throw Error('Server exited')
      if (predicate()) return
      if (Date.now() >= end) throw Error('Timeout waiting for ' + what)
      await sleep(25)
    }
  }
  const visible = new Set(), received = [], unloaded = []
  let position, center, loggedIn, challenge, hello, batch = false, respawns = 0
  let burst
  const centers = [], repeats = []
  function step (i) {
    client.write('position', { x: 0.5, y: 65, z: 18.5 - i * 0.2, flags: { onGround: true, hasHorizontalCollision: false } })
  }
  async function snapshot () {
    reply = null
    client.write('custom_payload', { channel, data: Buffer.alloc(0) })
    await wait(() => reply, 'PLAY snapshot')
    return reply
  }
  async function settle (requested, world = 'lobby', z = 1) {
    const limit = world === 'lobby' ? 6 : 2
    const requests = [], loads = []
    let unchanged = 0, last = -1
    const deadline = Date.now() + 20000
    while (Date.now() < deadline) {
      const sample = await snapshot()
      requests.push(...sample.requests)
      loads.push(...sample.loads)
      const activity = received.length + unloaded.length + requests.length + loads.length + centers.length
      if (activity !== last || batch || sample.player.queued !== 0 || !visible.size) unchanged = 0
      else unchanged++
      last = activity
      if (unchanged >= 5) {
        const info = sample.player
        const radius = Math.min(requested, limit) + 1
        // ChunkUpdateLimitChecker can retain the previous wire center on a quick reversal.
        // Still check the physical position independently, including the exact return to home.
        const viewZ = center[1]
        const bounds = square(radius, viewZ)
        const missing = outside(bounds, visible)
        const extra = outside(visible, bounds)
        const excess = outside(requests, bounds)
        const inner = square(radius - 1, viewZ)
        const missingInner = outside(inner, visible)
        const summary = { arm, requested, ...info, center, lookups: requests.length, distinct: new Set(requests).size,
          excess: excess.size, loads: loads.length, lobby: sample.chunks.length, total: sample.total,
          sent: received.length, sentDistinct: new Set(received).size, unloaded: unloaded.length, visible: visible.size,
          extra: extra.size, missing: missing.size, missingInner: missingInner.size }
        console.log(JSON.stringify(summary))
        assert.equal(info.phase, 'PLAY')
        assert.equal(info.world, world)
        assert.equal(info.limit, limit)
        assert.deepEqual([info.x, info.z], [0, z])
        if (turnback && requested === 6) {
          assert.equal(info.blockZ, 18.5)
          assert.equal(center[0], 0)
          assert([0, 1].includes(viewZ))
        } else assert.deepEqual(center, [0, z])
        assert.equal(info.radius, radius)
        assert.equal(info.settings, arm === 'control' ? requested : Math.min(requested, limit))
        const result = { summary, requests: new Set(requests), loads: new Set(loads), chunks: new Set(sample.chunks),
          received: new Set(received), unloaded: new Set(unloaded), visible: new Set(visible), bounds, excess, missingInner }
        received.length = unloaded.length = 0
        return result
      }
      await sleep(100)
    }
    throw Error('Chunks did not settle')
  }
  try {
    await wait(() => log.includes(`127.0.0.1:${port} maps=`) && log.includes('VIEW ready 225'), 'owned server', 45000)
    assert.deepEqual(listener(), [`p${child.pid}`, `n${host}:${port}`])
    const initial = sequence[0]
    client = mc.createClient({ host, port, username, auth: 'offline',
      version: '1.21.11', Client, clientSettings: { viewDistance: initial }, hideErrors: true })
    client.on('error', fail)
    client.on('end', () => fail(Error('Unexpected client disconnect')))
    client.on('login', () => { loggedIn = true })
    client.on('position', p => {
      position = p
      client.write('teleport_confirm', { teleportId: p.teleportId })
      client.write('player_loaded', {})
    })
    client.on('custom_payload', p => {
      if (p.channel === channel) reply = JSON.parse(p.data.toString())
      if (p.channel === 'craftov:challenge') challenge = p.data
      if (p.channel === 'craftov:hello') hello = true
    })
    client.on('respawn', () => {
      visible.clear()
      center = null
      respawns++
    })
    client.on('update_view_position', p => {
      center = [p.chunkX, p.chunkZ]
      centers.push(center)
    })
    client.on('map_chunk', p => {
      const key = `${p.x},${p.z}`
      if (burst) {
        if (visible.has(key)) burst.duplicates.push(key)
        if (burst.dropped.has(key)) burst.afterUnload.push(key)
        else burst.beforeUnload.push(key)
      }
      if (turnback && visible.has(key)) repeats.push(key)
      visible.add(key)
      received.push(key)
    })
    client.on('unload_chunk', p => {
      const key = `${p.chunkX},${p.chunkZ}`
      if (burst) burst.dropped.add(key)
      visible.delete(key)
      unloaded.push(key)
    })
    client.on('chunk_batch_start', () => { batch = true })
    client.on('chunk_batch_finished', () => {
      batch = false
      client.write('chunk_batch_received', { chunksPerTick: 12 })
    })
    await wait(() => client.finish && log.includes('VIEW settings '), 'configuration settings')
    const config = JSON.parse(log.match(/^VIEW settings (.+)$/m)[1])
    console.log('CONFIG', JSON.stringify(config))
    assert.equal(config.settings, initial)
    assert.equal(config.world, 'unbound')
    assert.equal(config.phase, 'CONFIGURATION')
    client.finish()
    await wait(() => loggedIn && position && center && log.includes('VIEW spawn '), 'initial spawn')
    const startWorld = transfer ? 'holding' : 'lobby'
    const results = [await settle(initial, startWorld)]
    if (turnback) {
      const first = centers.length
      for (let i = 1; i <= 14; i++) {
        step(i)
        await sleep(55)
      }
      await wait(() => centers.length > first && center[1] === 0, 'outbound view center at z=0')
      // Immediately reverse. Neither wait for a second center nor let the queue drain at home.
      for (let i = 13; i > 0; i--) {
        step(i)
        await sleep(55)
      }
      const mark = log.length
      client.socket.cork()
      try {
        step(0)
        client.write('settings', settings(6))
      } finally { client.socket.uncork() }
      await wait(() => log.slice(mark).includes('VIEW input 6 ') && log.slice(mark).includes('VIEW settings '), 'turnback increase')
      const input = JSON.parse(log.slice(mark).match(/^VIEW input 6 (.+)$/m)[1])
      assert.equal(input.settings, 2)
      assert.equal(input.world, 'lobby')
      assert.deepEqual([input.x, input.z, input.blockZ], [0, 1, 18.5])
      const end = await settle(6)
      end.repeats = repeats
      results.push(end)
      console.log('TURNBACK', JSON.stringify({ centers, playerChunk: [input.x, input.z], wireCenter: center,
        missing: end.summary.missing, missingInner: end.summary.missingInner, extra: end.summary.extra,
        duplicates: repeats.length, missingSample: [...outside(end.bounds, end.visible)].slice(0, 6),
        extraSample: [...outside(end.visible, end.bounds)].slice(0, 6) }))
    } else if (rapid) {
      // The starting 2 is settled. All subsequent settings share a single socket flush;
      // require one player tick on the receiver as well, not just adjacent JS calls.
      const mark = log.length
      const updates = sequence.slice(1)
      burst = { dropped: new Set(), beforeUnload: [], afterUnload: [], duplicates: [] }
      client.socket.cork()
      try {
        for (const requested of updates) client.write('settings', settings(requested))
      } finally { client.socket.uncork() }
      const states = () => [...log.slice(mark).matchAll(/^VIEW settings (\{.+\})$/gm)].map(m => JSON.parse(m[1]))
      await wait(() => states().length >= updates.length, 'rapid settings')
      const applied = states()
      const inputs = [...log.slice(mark).matchAll(/^VIEW input (\d+) (\{.+\})$/gm)]
      assert.deepEqual(inputs.map(m => Number(m[1])), updates)
      assert.deepEqual(applied.map(s => s.settings), updates)
      const before = inputs.map(m => JSON.parse(m[2]))
      assert.deepEqual(before.map(s => s.settings), sequence.slice(0, -1))
      for (const s of [...before, ...applied]) {
        assert.equal(s.phase, 'PLAY')
        assert.equal(s.world, 'lobby')
        assert.equal(s.playerTick, applied[0].playerTick, 'settings straddled different player ticks')
        assert.equal(s.limit, 6)
        assert.equal(s.radius, s.settings + 1)
        assert.deepEqual([s.x, s.z], [0, 1])
      }
      const final = await settle(sequence.at(-1))
      burst.queued = applied.map(s => s.queued)
      final.burst = burst
      results.push(final)
      console.log('BURST', JSON.stringify({ sequence, playerTick: applied[0].playerTick,
        queueBefore: before.map(s => s.queued), queueAfter: burst.queued,
        beforeUnload: burst.beforeUnload.length, afterUnload: burst.afterUnload.length,
        afterUnloadDistinct: new Set(burst.afterUnload).size,
        afterUnloadOutsideFinal: outside(burst.afterUnload, final.bounds).size,
        duplicates: burst.duplicates.length, duplicateCells: new Set(burst.duplicates).size,
        finalExtra: final.summary.extra, finalMissing: final.summary.missing }))
    } else {
      for (const requested of sequence.slice(1)) {
        const mark = log.length
        client.write('settings', settings(requested))
        await wait(() => log.slice(mark).includes(`VIEW input ${requested} `) && log.slice(mark).includes('VIEW settings '), 'settings change')
        const input = JSON.parse(log.slice(mark).match(/^VIEW input \d+ (.+)$/m)[1])
        assert.equal(input.world, startWorld)
        assert.equal(input.settings, results.at(-1).summary.settings)
        results.push(await settle(requested, startWorld))
      }
    }
    if (transfer) {
      // Exercise the normal admission transfer without sending a second settings packet after it.
      await wait(() => challenge, 'temporary device challenge')
      assert.equal(challenge.length, 49)
      assert.equal(challenge[0], 1)
      assert.equal(challenge.subarray(1, 17).toString('hex'), nameToMcOfflineUUID(username).replaceAll('-', ''))
      const bytes = Buffer.concat([Buffer.from('craftov/competition/v1\0', 'ascii'), challenge])
      client.write('custom_payload', { channel: 'craftov:proof', data: sign(null, bytes, keys.privateKey) })
      await wait(() => respawns && center && hello, 'lobby after holding room')
      results.push(await settle(sequence.at(-1)))
    }
    if (!turnback && !rapid && (initial === 2 || transfer)) {
      // Cross z=16 one step per tick. A missing border becomes visible after moving one chunk.
      for (let i = 1; i <= 16; i++) {
        step(i)
        await sleep(55)
      }
      await wait(() => center && center[1] === 0, 'center after crossing the chunk boundary')
      const moved = await settle(sequence.at(-1), 'lobby', 0)
      results.push(moved)
      if (moved.missingInner.size) console.log('Missing after moving', [...moved.missingInner].join(' '))
    }
    assert.equal((log.match(/^VIEW input /gm) || []).length, sequence.length - 1)
    assert.equal(respawns, transfer ? 1 : 0, 'unexpected world reset')
    if (failure) throw failure
    return results
  } catch (error) {
    console.error(log.slice(-2600))
    throw error
  } finally {
    if (client && !client.ended) client.end()
    if (!closed) child.stdin.end('stop\n')
    for (let i = 0; !closed && i < 300; i++) await sleep(50)
    if (!closed) {
      child.kill('SIGKILL')
      await new Promise(resolve => child.once('close', resolve))
    }
    assert.equal(child.exitCode, 0, 'Unclean server shutdown')
    assert.deepEqual(listener(), [])
  }
}

function equalCells (actual, expected, label) {
  const missing = [...outside(expected, actual)]
  const extra = [...outside(actual, expected)]
  assert(!missing.length && !extra.length,
    `${label} missing=${missing.length} ${missing.slice(0, 4)} extra=${extra.length} ${extra.slice(0, 4)}`)
}

function bounded (step) {
  const label = `${step.summary.world} view=${step.summary.requested} z=${step.summary.z}`
  for (const source of ['requests', 'loads', 'received', 'visible']) {
    equalCells(outside(step[source], step.bounds), new Set(), `${label} ${source} outside effective radius`)
  }
  assert.equal(step.missingInner.size, 0, `${label} missing ${step.missingInner.size} player-visible chunks: ${[...step.missingInner].join(' ')}`)
}

function verifyCap (arm, [start, increased, reduced]) {
  const warm = square(7)
  equalCells(start.requests, warm, 'initial lookups')
  equalCells(start.visible, warm, 'initial delivery')
  equalCells(start.chunks, warm, 'initial lobby cache')
  assert.equal(start.summary.total, 371)
  if (arm === 'control') {
    // Require the complete regression signature. A failed login or empty capture cannot pass.
    const excess = outside(square(10), warm)
    equalCells(increased.requests, outside(square(10), square(6)), 'raw 6 to 10 lookup ring')
    equalCells(increased.excess, excess, 'unexpected requests')
    equalCells(increased.loads, excess, 'new lobby chunks')
    equalCells(increased.visible, square(10), 'uncapped delivery')
    equalCells(reduced.unloaded, outside(square(10), square(8)), 'client unload ring')
    equalCells(reduced.visible, square(8), 'delivery after reduction')
    for (const step of [increased, reduced]) {
      equalCells(step.chunks, square(10), 'retained lobby cache')
      assert.equal(step.summary.total, 587)
    }
  } else {
    for (const step of [start, increased, reduced]) {
      bounded(step)
      equalCells(step.chunks, warm, 'bounded lobby cache')
      equalCells(step.visible, warm, 'preserved lobby delivery')
      assert.equal(step.summary.total, 371)
      assert.equal(step.summary.loads, 0)
    }
  }
}

function verifyLow (arm, steps) {
  const [start, grown, moved] = steps
  equalCells(start.requests, square(3), 'low view lookups')
  equalCells(start.visible, square(3), 'low view login')
  for (const step of [start, grown]) {
    bounded(step)
    equalCells(step.chunks, square(7), 'warm lobby after view change')
  }
  const added = outside(square(6), start.visible)
  assert.equal(outside(added, grown.received).size, 0, 'newly visible coordinates must be delivered')
  if (arm === 'control') {
    equalCells(grown.requests, outside(square(6), square(2)), 'raw 2 to 6 lookup ring')
    equalCells(grown.visible, square(6), 'raw 2 to 6 delivery')
    equalCells(moved.missingInner, outside(square(6, 0), square(6)), 'missing leading edge after crossing')
  } else {
    bounded(moved)
    const ring = outside(square(7), square(3))
    equalCells(grown.requests, ring, '2 to 6 lookup delta including the prefetch ring')
    equalCells(grown.received, ring, '2 to 6 delivery delta including the prefetch ring')
    assert.equal(grown.summary.sent, 176, '2 to 6 must send every new chunk once')
    equalCells(grown.visible, square(7), '2 to 6 full client coverage')
    equalCells(moved.visible, square(7, 0), 'full client coverage after crossing')
    equalCells(moved.received, outside(moved.bounds, grown.bounds), 'new leading edge')
    equalCells(moved.unloaded, outside(grown.bounds, moved.bounds), 'old trailing edge')
    assert.equal(moved.summary.sent, 15)
    assert.equal(moved.summary.unloaded, 15)
  }
}

function verifyHolding (arm, [start, changed, restored, moved]) {
  const expected = square(arm === 'control' ? 7 : 3)
  equalCells(start.requests, expected, 'waiting room lookup area')
  equalCells(start.loads, expected, 'waiting room cold loads')
  for (const step of [start, changed]) {
    if (arm === 'candidate') bounded(step)
    equalCells(step.chunks, square(7), 'lobby cache before transfer')
    equalCells(step.visible, square(3), 'waiting room delivery')
    assert.equal(step.summary.total, 371 + expected.size)
  }
  equalCells(restored.received, square(6), 'unique lobby packets after transfer')
  assert.equal(restored.summary.sent, 169, 'expected exactly 169 map_chunk packets including duplicates')
  assert.equal(restored.summary.sentDistinct, 169)
  equalCells(moved.received, outside(moved.bounds, restored.bounds), 'restored leading edge')
  equalCells(moved.unloaded, outside(restored.bounds, moved.bounds), 'restored trailing edge')
  assert.equal(moved.summary.sent, 13)
  assert.equal(moved.summary.unloaded, 13)
  for (const step of [restored, moved]) {
    bounded(step)
    equalCells(step.visible, step.bounds, 'restored view of 5 plus prefetch')
    equalCells(step.chunks, square(7), 'lobby cache across transfer')
  }
}

function verifyBurst (arm, [start, final]) {
  const { summary, burst } = final
  const small = square(3), large = square(7)
  const expanded = summary.requested === 6
  equalCells(start.visible, small, 'settled initial area')
  equalCells(start.requests, small, 'initial lookups')
  assert.equal(start.summary.sent, small.size)
  equalCells(final.chunks, large, 'warm cache after burst')
  assert.equal(summary.total, 371)
  assert.equal(summary.loads, 0)
  // Legitimate lookups during the intermediate expansion may exceed the final small view.
  equalCells(outside(final.requests, large), new Set(), 'lookups outside largest requested area')
  const ring = arm === 'control' ? outside(square(6), square(2)) : outside(large, small)
  if (arm === 'control') {
    // A successful reproduction needs the old queue to survive the shrink and the same
    // coordinates to arrive on the wire afterwards. Counts alone cannot establish order.
    const n = ring.size
    assert.deepEqual(burst.queued, expanded ? [n, n, n * 2] : [n, n])
    equalCells(final.requests, ring, 'requested delta')
    equalCells(final.unloaded, ring, 'unloaded delta')
    assert.equal(summary.unloaded, n)
    assert.equal(burst.beforeUnload.length, 0)
    equalCells(new Set(burst.afterUnload), ring, 'queued resends')
    assert.equal(burst.afterUnload.length, expanded ? n * 2 : n)
    equalCells(final.visible, square(6), 'stale delivery')
    assert.equal(burst.duplicates.length, expanded ? n : 0)
    if (expanded) equalCells(new Set(burst.duplicates), ring, 'duplicate ring')
    return
  }
  assert.equal(burst.queued[1], 0, 'shrink must remove pending outer chunks before the next expansion')
  equalCells(final.visible, final.bounds, 'final coverage after burst')
  equalCells(outside(final.unloaded, ring), new Set(), 'unexpected unload of inner area')
  assert.equal(summary.unloaded, final.unloaded.size, 'duplicate unload packets')
  equalCells(final.received, expanded ? ring : new Set(), 'unexpected delivery after burst')
  assert.equal(summary.sent, expanded ? ring.size : 0, 'raw map_chunk count after burst')
  assert.equal(burst.duplicates.length, 0, 'duplicate delivery without an intervening unload')
  equalCells(outside(burst.afterUnload, final.bounds), new Set(), 'late deliveries outside final view')
}

function verifyTurnback (arm, [start, final]) {
  equalCells(start.visible, square(3), 'initial view before turnback')
  equalCells(start.requests, square(3), 'initial low lookups before turnback')
  if (arm === 'control') {
    // The original settings listener expands around the player with raw radii, ignoring the last center packet.
    equalCells(final.visible, square(6, final.summary.z), 'control raw expansion at physical position')
    assert(final.summary.missing > 0, 'control unexpectedly covered the full wire view')
    return
  }
  bounded(final)
  equalCells(final.visible, final.bounds, 'full 15x15 around the last update_view_position')
  assert.equal(final.repeats.length, 0, 'duplicate delivery without unload during turnback')
}

const cases = {
  turnback: { sequence: [2, 6], verify: verifyTurnback },
  shrink: { sequence: [2, 6, 2], verify: verifyBurst, rapid: true },
  bounce: { sequence: [2, 6, 2, 6], verify: verifyBurst, rapid: true },
  cap: { sequence: [6, 10, 8], verify: verifyCap },
  low: { sequence: [2, 6], verify: verifyLow },
  holding: { sequence: [6, 5], verify: verifyHolding }
}

async function main () {
  const [arm, which = 'all'] = process.argv.slice(2)
  assert(Object.hasOwn(libs, arm) && process.argv.length <= 4 && (['all', 'rapid'].includes(which) || Object.hasOwn(cases, which)),
    'Usage: node tools/minestom/view-bounds/run.js control|candidate [all|cap|low|holding|rapid|shrink|bounce|turnback]')
  assert(fs.statSync(path.join(root, '.git')).isFile(), 'Use an independent worktree')
  const lib = path.join(root, libs[arm])
  const digest = () => createHash('sha256').update(fs.readFileSync(path.join(lib, 'minestom.jar'))).digest('hex')
  const build = digest()
  console.log(arm, 'minestom.jar', build)
  const work = fs.mkdtempSync(path.join(__dirname, '.run-'))
  try {
    const cp = work + path.delimiter + lib + '/*'
    execFileSync('javac', ['-J' + headless, '-proc:none', '-cp', cp, '-d', work, 'Requests.java', 'ViewProbe.java'], { cwd: __dirname })
    fs.writeFileSync(path.join(work, 'manifest'), 'Premain-Class: Requests\n')
    execFileSync('jar', ['-J' + headless, 'cfm', 'observer.jar', 'manifest', 'Requests.class', 'Requests$1.class'], { cwd: work })
    const errors = []
    for (const [name, spec] of Object.entries(cases)) {
      if (which !== 'all' && which !== name && !(which === 'rapid' && spec.rapid)) continue
      assert.equal(digest(), build, 'server build changed during test')
      const results = await scenario(arm, cp, work, name, spec)
      assert.equal(digest(), build, 'server build changed during test')
      try {
        spec.verify(arm, results)
        console.log(`PASS ${arm} ${name}` + (spec.rapid && arm !== 'candidate' ? ' (old behavior reproduced)' : ''))
      } catch (e) {
        errors.push(`${name} ${e.message}`)
      }
    }
    if (errors.length) throw Error(errors.join('\n'))
  } finally {
    fs.rmSync(work, { recursive: true, force: true })
  }
}

main().catch(error => { console.error(error); process.exitCode = 1 })
