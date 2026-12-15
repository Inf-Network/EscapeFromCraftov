// Exercise the isolated Minestom host, never the Paper or public server.
const path = require('node:path')
const fs = require('node:fs')
const { execFileSync } = require('node:child_process')
const { createRequire } = require('node:module')
const { randomBytes } = require('node:crypto')
const { setTimeout: sleep } = require('node:timers/promises')
const assert = require('node:assert/strict')
const fromBot = createRequire(path.resolve(__dirname, '../bot/package.json'))
const mineflayer = fromBot('mineflayer')
const port = Number(process.env.PORT || 26144)
assert([26144, 26142, 26211, 26214, 26223, 26224].includes(port))
const practice = port === 26144 || ([26214, 26223, 26224].includes(port) && !process.argv.includes('--exported')) ||
  (port === 26211 && process.argv.includes('--practice'))
const { nameToMcOfflineUUID } = fromBot('minecraft-protocol/src/datatypes/uuid')
const root = 'cv' + randomBytes(4).toString('hex')
const clients = []
async function wait (check, what, timeout = 12000) {
  const until = Date.now() + timeout
  while (!check()) {
    if (Date.now() > until) throw Error(`timeout: ${what}`)
    await sleep(50)
  }
}
async function login (suffix, enhanced) {
  const username = root + suffix
  const bot = mineflayer.createBot({ host: '127.0.0.1', port, username, auth: 'offline', version: '1.21.11', viewDistance: 'tiny' })
  clients.push(bot)
  // Wait for the contents of each fresh window and use its real revision for row changes.
  bot._client.on('window_items', packet => {
    const window = bot.currentWindow
    if (window && window.id === packet.windowId) window.revision = packet.stateId
  })
  bot.dialogs = []
  bot._client.on('show_dialog', packet => bot.dialogs.push(fromBot('prismarine-nbt').simplify(packet.dialog.data)))
  bot.states = []
  bot.lines = []
  bot.on('kicked', (reason) => console.log('kicked', username, reason))
  bot.on('messagestr', (s, type) => {
    if (type === 'game_info') return
    bot.lines.push(s)
    console.log(username, s)
  })
  bot._client.on('custom_payload', p => {
    if (enhanced && p.channel === 'craftov:hello') {
      assert.deepEqual([...p.data], [1])
      bot._client.write('custom_payload', { channel: p.channel, data: Buffer.from([1]) })
    }
    if (p.channel === 'craftov:state') bot.states.push(p.data[0])
  })
  bot.expect = async (part, start = 0) => {
    const find = () => bot.lines.slice(start).find(s => s.includes(part))
    await wait(find, username + ' ' + part)
    return find()
  }
  bot.ask = (cmd, part) => {
    const index = bot.lines.length
    bot.chat(cmd)
    return bot.expect(part, index)
  }
  await bot.expect('独立测试档案')
  return bot
}
// Mineflayer has no renderer. Exercise the vanilla fallback by using the actual actions sent on the wire.
async function checkTerminal (a, b, c) {
  async function page (player, command, title) {
    const before = player.dialogs.length
    player.chat(command)
    await wait(() => player.dialogs.length > before && !player.dialogs.at(-1).title.text.startsWith('新手指引'), command)
    const dialog = player.dialogs.at(-1)
    assert(dialog.title.text.includes(title), JSON.stringify(dialog.title))
    return dialog
  }
  const button = (dialog, label) => dialog.actions.find(x => x.label === label)?.action.command
  const body = dialog => JSON.stringify(dialog.body)
  const submit = dialog => button(dialog, '开始匹配')
  const select = async (player, dialog, label, title = '部署行动') => {
    const cmd = button(dialog, label)
    assert(cmd, `missing button ${label}`)
    return page(player, cmd, title)
  }
  const home = player => page(player, '/cv', '战术终端')
  const open = async (player, label) => {
    const cmd = button(await home(player), label)
    assert(cmd, label)
    let previous = player.currentWindow
    player.chat(cmd)
    // No height hint was sent. The safe default is three rows, including after a round trip.
    for (const [cells, slot, rows, switchRows] of [[27, 8, 6, true], [54, 26, 3, true], [27, 8, 6, false]]) {
      await wait(() => player.currentWindow !== previous && Number.isInteger(player.currentWindow?.revision),
        `${label} fresh ${cells}-slot window`)
      const window = player.currentWindow
      const title = JSON.stringify(window.title)
      assert(title.includes(label), title)
      assert.equal(window.inventoryStart, cells, label)
      assert(window.revision > 0, `${label} must use a positive window revision`)
      const toggle = window.slots[slot]
      assert.equal(toggle?.count, rows, `${label} row switch at slot ${slot}`)
      assert(JSON.stringify(toggle.customName).includes(rows === 6 ? '切换为六行' : '切换为三行'), label)
      if (!switchRows) break
      previous = window
      player._client.write('window_click', { windowId: window.id, stateId: window.revision, slot,
        mouseButton: 0, mode: 0, changedSlots: [], cursorItem: null })
    }
    player.closeWindow(player.currentWindow)
    await sleep(120)
  }
  // Each menu must start compact without inheriting a previous row toggle.
  await open(b, '商人')
  await open(c, '邮件')
  await c.ask(button(await home(c), '免费补给'), '战备值超过')
  const standings = await select(b, await home(b), '排位战绩', '排位战绩')
  assert(body(standings).includes('账号 Lv.3'), body(standings))
  const records = await select(b, await home(b), '个人战报', '个人战报')
  assert(body(records).includes('还没有行动记录'), body(records))
  // The chat commands still support players who do not open the terminal.
  await b.ask('/cv rank', '账号 Lv.3')
  await b.ask('/cv report', '暂无这场战报')
  console.log('PASS terminal shop, system mail, starter kit eligibility, rank and report')
  const main = await page(a, '/cv', '战术终端')
  const first = await page(a, button(main, '开始行动'), '部署行动')
  const old = button(first, '开始匹配')
  assert(button(first, '✔ 三人小队') && button(first, '✔ 自动补位'))
  let modes = await select(a, first, '✔ 自动补位')
  assert(button(modes, '自动补位'))
  modes = await select(a, modes, '单人行动')
  assert(button(modes, '✔ 单人行动') && !button(modes, '自动补位'))
  modes = await select(a, modes, '三人小队')
  assert(button(modes, '✔ 自动补位'))
  assert(old)
  if (!practice) {
    const hot = await page(a, button(modes, '赤渊地热站'), '机密')
    assert.equal(button(hot, '常规'), undefined)
    await page(a, button(hot, '绝密'), '绝密')
  }
  const current = await page(a, '/cv deploy', '部署行动')
  b.chat(button(current, '开始匹配'))
  a.chat(old)
  await a.ask('/cv status', '大厅')
  await b.ask('/cv status', '大厅')
  await b.ask('/cv deploy proving NORMAL ranked', '已加入匹配 proving · NORMAL')
  const queued = await page(b, '/cv deploy', '匹配中')
  await b.ask(button(queued, '取消匹配'), '已取消匹配')
  await b.ask('/cv queue', '已加入匹配 proving · NORMAL')
  await b.ask('/cv cancel', '已取消匹配')
  console.log('PASS terminal, deployment selection, stale and foreign dialog clicks')

  // B leads the party preview. A will join one signup and cancel it before the actual match.
  let preview = await page(b, '/cv deploy', '试验场')
  preview = await select(b, preview, '开启自动投保')
  assert(body(preview).includes('自动投保'))
  await b.ask(button(preview, '查看报价'), '自动投保已开启')
  preview = await page(b, '/cv deploy', '试验场')
  preview = await select(b, preview, '✔ 关闭自动投保')
  assert(body(preview).includes('未投保'))
  preview = await select(b, preview, '排位赛', '排位')
  preview = await select(b, preview, '✔ 取消排位')
  assert(!preview.title.text.includes('排位'))
  preview = await select(b, preview, '排位赛', '排位')
  const invite = async member => {
    await b.ask(`/party invite ${member.username}`, '已发出邀请')
    await member.ask('/party accept', '已加入小队')
  }
  const changed = async previous => {
    const next = await page(b, submit(previous), '排位')
    assert(body(next).includes('小队已变化'), body(next))
    assert.notEqual(submit(next), submit(previous))
    return next
  }
  await invite(c)
  preview = await changed(preview)
  assert(body(preview).includes(c.username))
  await b.ask(submit(preview), '排位赛需要账号等级 3')
  await c.ask('/cv status', '大厅')
  preview = await page(b, '/cv deploy', '排位')
  await c.ask('/party leave', '已离开小队')
  await select(a, await page(a, '/cv deploy', '部署行动'), '单人行动')
  await invite(a)
  // The party forces a trio preview, but insurance must not change A's own solo choice.
  const forced = await page(a, '/cv deploy', '部署行动')
  assert(button(forced, '✔ 三人小队') && !button(forced, '单人行动'))
  const insured = await select(a, forced, '开启自动投保')
  assert(button(insured, '✔ 三人小队') && button(insured, '✔ 关闭自动投保'))
  preview = await changed(preview)
  assert(body(preview).includes(a.username) && !body(preview).includes(c.username))
  await b.ask('/cv queue proving NORMAL trio ranked fill', '自动补位')
  const joined = await page(a, '/cv deploy', '自动补位')
  assert(joined.title.text.includes('排位'))
  await a.ask(button(joined, '取消匹配'), '已取消匹配')
  preview = await page(b, '/cv deploy', '排位')
  await a.ask('/party leave', '已离开小队')
  const personal = await page(a, '/cv deploy', '部署行动')
  assert(button(personal, '✔ 单人行动') && button(personal, '排位赛'), 'party insurance overwrote solo preference')
  const reset = await select(a, personal, '✔ 关闭自动投保')
  assert(button(reset, '✔ 单人行动') && button(reset, '开启自动投保'))
  console.log('PASS party insurance redraw preserves solo preference after leaving')
  preview = await changed(preview)
  assert(!body(preview).includes(a.username))
  for (let attempt = 0; attempt < 2; attempt++) {
    await b.ask(submit(preview), '已加入匹配 proving · NORMAL · 排位')
    const matching = await page(b, '/cv deploy', '匹配中')
    assert.equal(button(matching, '开启自动投保'), undefined)
    await b.ask(button(matching, '取消匹配'), '已取消匹配')
    b.chat(submit(preview))
    await b.ask('/cv status', '大厅')
    if (!attempt) preview = await page(b, '/cv deploy', '排位')
  }
  console.log('PASS insurance and rank toggles, join, equal-size replacement, departure, low-level block and requeue')

  // Repeat from the leader's side. Only the effective signup may inherit the forced trio.
  const ranked = await page(b, '/cv deploy', '排位')
  const casual = await select(b, ranked, '✔ 取消排位')
  const solo = button(casual, '✔ 单人行动') ? casual : await select(b, casual, '单人行动')
  assert(button(solo, '✔ 单人行动'))
  await invite(c)
  const party = await select(b, await page(b, '/cv deploy', '试验场'), '开启自动投保')
  assert(button(party, '✔ 三人小队') && button(party, '✔ 关闭自动投保'))
  await b.ask(submit(party), '已加入匹配 proving · NORMAL · 普通')
  const actual = await page(b, '/cv deploy', '三人 · 不补位')
  await b.ask(button(actual, '取消匹配'), '已取消匹配')
  await b.ask('/party leave', '已离开小队')
  const restored = await page(b, '/cv deploy', '试验场')
  assert(button(restored, '✔ 单人行动'), 'leader signup overwrote solo preference')
  const uninsured = await select(b, restored, '✔ 关闭自动投保')
  if (!practice) {
    await select(b, uninsured, '锈港', '锈港')
    await invite(c)
    await b.ask('/cv queue proving NORMAL', '已加入匹配 proving · NORMAL')
    await b.ask('/cv cancel', '已取消匹配')
    await b.ask('/party leave', '已离开小队')
    const compact = await page(b, '/cv deploy', '试验场')
    assert(button(compact, '✔ 单人行动'), 'compact command lost the personal mode')
  }
  console.log('PASS leader solo preference after insurance, signup, cancellation and party dissolution')
}
// Keep this check in smoke.js so unpacked runs need no checkout or helper scripts.
function macOwner (port, cwd, lock) {
  const lsof = (...args) => execFileSync('/usr/sbin/lsof', ['-nP', '-a', '-Fpn', ...args], {
    encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe']
  }).split('\n')
  const rows = lsof(`-iTCP:${port}`, '-sTCP:LISTEN')
  const owners = rows.filter(line => /^p\d+$/.test(line))
  assert.equal(owners.length, 1, 'Expected one listener PID')
  assert.deepEqual(rows.filter(line => line.startsWith('n')), [`n127.0.0.1:${port}`], 'Expected one loopback listener')
  const pid = owners[0].slice(1)
  const dirs = lsof('-p', pid, '-d', 'cwd').filter(line => line.startsWith('n'))
  assert.equal(dirs.length, 1, 'Cannot resolve listener cwd')
  assert.equal(fs.realpathSync(dirs[0].slice(1)), cwd, 'Listener cwd differs from SERVER_DIR')
  assert(lsof('-p', pid, lock).includes(`p${pid}`), 'Listener does not hold the profile file')
  return pid
}

// Linux hosts do not necessarily have lsof. Match the listening socket's inode, including
// Java's IPv4-mapped IPv6 sockets, to an open descriptor of a process in the server directory.
function linuxOwner (port, cwd, lock, proc = '/proc') {
  const sockets = []
  for (const table of ['tcp', 'tcp6']) {
    const file = path.join(proc, 'net', table)
    if (table === 'tcp6' && !fs.existsSync(file)) continue
    for (const row of fs.readFileSync(file, 'utf8').split('\n').slice(1)) {
      const fields = row.trim().split(/\s+/)
      if (fields[3] !== '0A') continue
      const [address, number] = fields[1].split(':')
      if (parseInt(number, 16) !== port) continue
      assert(['0100007F', '0000000000000000FFFF00000100007F'].includes(address), 'Expected loopback listener')
      assert(/^[1-9]\d*$/.test(fields[9]), 'Missing listener inode')
      sockets.push(`socket:[${fields[9]}]`)
    }
  }
  assert.equal(sockets.length, 1, 'Expected one listening socket')
  const owners = []
  for (const pid of fs.readdirSync(proc).filter(name => /^\d+$/.test(name))) {
    const dir = path.join(proc, pid)
    const descriptors = path.join(dir, 'fd')
    let fds
    try {
      if (fs.readlinkSync(path.join(dir, 'cwd')) !== cwd) continue
      fds = fs.readdirSync(descriptors)
    } catch { continue } // A process may have exited or be owned by another user.
    const targets = new Set()
    for (const fd of fds) {
      try { targets.add(fs.readlinkSync(path.join(descriptors, fd))) } catch { /* closed concurrently */ }
    }
    if (targets.has(sockets[0]) && targets.has(lock)) owners.push(pid)
  }
  assert.equal(owners.length, 1, 'Cannot match listener PID, cwd and profiles.lock to SERVER_DIR')
  return owners[0]
}

function verifiedPlayers (serverDir, port) {
  const cwd = fs.realpathSync(serverDir)
  const data = path.join(cwd, 'minestom-data')
  const lock = path.join(data, 'profiles.lock')
  const players = path.join(data, 'players')
  assert.equal(fs.realpathSync(players), players, 'Refusing linked profile directory')
  assert(fs.lstatSync(lock).isFile(), 'Missing local profiles.lock')
  try {
    const pid = process.platform === 'darwin' ? macOwner(port, cwd, lock) : linuxOwner(port, cwd, lock)
    console.log(`Verified Minestom PID ${pid} at 127.0.0.1:${port} in ${cwd}`)
  } catch (error) {
    throw new Error(`Refusing to seed profiles: cannot verify 127.0.0.1:${port} in SERVER_DIR ${cwd}`, { cause: error })
  }
  return players
}

async function run () {
  // Both members need Lv.3. Seed only brand-new random accounts before their very first login.
  const players = verifiedPlayers(process.env.SERVER_DIR || process.cwd(), port)
  for (const suffix of ['a', 'b']) {
    const name = root + suffix
    const uuid = nameToMcOfflineUUID(name)
    fs.writeFileSync(path.join(players, uuid + '.json'), JSON.stringify({ uuid, name, level: 3 }), { flag: 'wx' })
  }
  const a = await login('a', true)
  const b = await login('b', false)
  const c = await login('c', false)
  await wait(() => a.states[0] === 0, 'INF handshake')
  await checkTerminal(a, b, c)
  assert.deepEqual(a.states, [0, 1, 0], 'terminal signup and cancellation')
  await a.ask('/cv competition', '比赛尚未开放')
  await a.ask('/cv queue proving unknown', '无效地图')
  await a.ask(`/party invite ${b.username}`, '已发出邀请')
  await b.ask('/party accept', '已加入小队')
  await b.ask('/cv queue proving', '只有队长')
  await a.ask('/cv queue proving', '已加入匹配')
  await b.ask('/cv cancel', '已取消匹配')
  await a.ask('/cv queue proving NORMAL ranked', '已加入匹配')
  await c.ask('/cv queue proving NORMAL', '已加入匹配')
  const roster = await Promise.all([a, b, c].map(bot => bot.expect('行动 #')))
  const raid = line => line.match(/行动 #\d+/)[0]
  const group = line => line.match(/小队 \d+/)[0]
  assert.equal(raid(roster[0]), raid(roster[2]))
  assert.equal(group(roster[0]), group(roster[1]))
  assert.notEqual(group(roster[0]), group(roster[2]))
  const marker = 'team' + root
  a.chat(marker)
  await b.expect(marker)
  await sleep(400)
  assert(!c.lines.some(s => s.includes(marker)))
  await c.ask('/cv queue proving', '正在匹配或还未回到大厅')
  c.quit()
  await sleep(500)
  const again = await login('c', false)
  assert.equal(raid(await again.expect('行动 #')), raid(roster[0]))
  const late = await login('d', false)
  await late.ask('/cv queue proving', '已加入匹配')
  assert.notEqual(raid(await late.expect('行动 #')), raid(roster[0]))
  console.log('PASS fixed roster, party chat, mixed ranking, reconnect, separate late match')
  if (practice) {
    const { x, z } = a.entity.position
    await a.look(Math.atan2(x - 8.5, z - 8.5), 0, true)
    a.setControlState('forward', true)
    await wait(() => Math.hypot(a.entity.position.x - 8.5, a.entity.position.z - 8.5) < 1.2, 'walk into extraction')
    a.clearControlStates()
    await a.expect('撤离成功')
    await wait(() => a.states.at(-1) === 0, 'lobby after extraction')
    assert.deepEqual(a.states, [0, 1, 0, 1, 0, 1, 2, 3, 0])
    console.log('PASS timed extraction and INF state sequence', a.states)
  } else {
    await a.ask('/cv leave confirm', '已放弃')
    for (const map of ['rustport NORMAL', 'chiyuan SECRET']) {
      if (map.startsWith('chiyuan')) await late.ask('/cv queue chiyuan NORMAL', '无效地图')
      await late.ask('/cv leave confirm', '已放弃')
      await sleep(500)
      if (map.startsWith('chiyuan')) {
        await late.ask('/cv queue ' + map, '战备值')
        await late.ask('/cv status', '大厅')
        // After the rejection, enter a real raid for the final leave and settlement checks.
        await late.ask('/cv deploy proving NORMAL', '行动 #')
        await sleep(500)
        continue // The dedicated fee suite enters Chiyuan with an eligible account.
      }
      await late.ask('/cv queue ' + map, '已加入匹配')
      await late.expect('· ' + map.split(' ')[0] + ' · 小队')
      await sleep(500)
      const below = late.blockAt(late.entity.position.offset(0, -1, 0))
      assert(below && below.boundingBox === 'block', 'solid ground on ' + map)
    }
    console.log('PASS exported map spawns and tier restrictions')
  }
  assert.deepEqual(b.states, [])
  for (const bot of [b, again, late]) await bot.ask('/cv leave confirm', '已放弃')
  await sleep(1500)
  console.log('PASS vanilla fallback and lobby return')
}
if (require.main === module) {
  run().catch(error => { console.error(error); process.exitCode = 1 }).finally(() => clients.forEach(bot => bot.quit()))
} else module.exports = { verifiedPlayers, linuxOwner }
