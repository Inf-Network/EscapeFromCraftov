// Offline fixtures only. Exercise the real menu and command packets with no shared listener.
const assert = require('node:assert/strict')
const { spawn, spawnSync, execFileSync } = require('node:child_process')
const { randomBytes } = require('node:crypto')
const { createRequire } = require('node:module')
const fs = require('node:fs')
const path = require('node:path')
const { setTimeout: sleep } = require('node:timers/promises')
const root = path.resolve(__dirname, '../..')
const fromBot = createRequire(path.join(root, 'tools/bot/package.json'))
const mineflayer = fromBot('mineflayer')
const { simplify } = fromBot('prismarine-nbt')
const { nameToMcOfflineUUID } = fromBot('minecraft-protocol/src/datatypes/uuid')
const cards = process.argv[2] === '--queue-cards'
const header = process.argv[2] === '--queue-header'
assert(process.argv.length === (cards || header ? 3 : 2), 'Use map-access-test.js [--queue-cards|--queue-header]')
const host = '127.0.0.1', port = header ? 27663 : cards ? 26670 : 26974
const pack = require('./model-pack')(port)
const prefix = 'ma' + randomBytes(5).toString('hex')
const clients = new Set()
let child, closed, cwd, error, log, sequence = 0

function listener () {
  const r = spawnSync('lsof', ['-nP', '-a', `-iTCP:${port}`, '-sTCP:LISTEN', '-Fpn'], { encoding: 'utf8' })
  if (r.error || r.stderr || ![0, 1].includes(r.status)) throw r.error || Error(r.stderr)
  return r.stdout.split('\n').filter(s => /^[pn]/.test(s))
}

async function wait (test, label, timeout = 14000) {
  const end = Date.now() + timeout
  while (Date.now() < end) {
    if (error) throw error
    if (closed) throw Error('Unexpected exit')
    const value = test()
    if (value) return value
    await sleep(30)
  }
  throw Error(`Timeout: ${label}`)
}

async function start (flag, exported) {
  assert.deepEqual(listener(), [])
  log = ''
  closed = false
  const env = {
    PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, JAVA_OPTS: '-Djava.awt.headless=true',
    HOME: cwd, TMPDIR: cwd, LANG: 'en_US.UTF-8', CRAFTOV_PORT: String(port), CRAFTOV_AUTH: 'local',
    CRAFTOV_WAIT_SECONDS: cards || header ? '180' : '2', CRAFTOV_CONTENT: exported ? 'maps-copy' : 'empty',
    ...(cards ? { CRAFTOV_MAX_SQUADS: '5' } : {}),
    ...pack.env, CRAFTOV_PACK_COMPACT_V1_SHA1: pack.env.CRAFTOV_PACK_SHA1
  }
  if (flag !== undefined) env.CRAFTOV_TEST_MAPS = String(flag)
  child = spawn(path.join(root, 'platform/minestom/build/install/craftov/bin/craftov'), [], { cwd, env })
  child.once('close', () => { closed = true })
  child.on('error', e => { error = e })
  child.stdin.on('error', e => { error = e })
  for (const stream of [child.stdout, child.stderr]) stream.setEncoding('utf8').on('data', text => { log += text })
  await wait(() => log.split('\n').some(s => s.startsWith('Done (') && s.includes(`${host}:${port} maps=`)), 'own listener', 45000)
  assert.deepEqual(listener(), [`p${child.pid}`, `n${host}:${port}`])
  const directory = execFileSync('lsof', ['-a', '-p', String(child.pid), '-d', 'cwd', '-Fn'], { encoding: 'utf8' })
  assert(directory.split('\n').includes('n' + fs.realpathSync(cwd)), 'wrong test server directory')
}

async function stop () {
  for (const bot of clients) bot.quit()
  await wait(() => !clients.size, 'logout')
  child.stdin.write('stop\n')
  for (let i = 0; !closed && i < 600; i++) await sleep(50)
  assert(closed && child.exitCode === 0, log.slice(-2000))
  assert.deepEqual(listener(), [])
}

async function login (suffix, packed = false) {
  assert.deepEqual(listener(), [`p${child.pid}`, `n${host}:${port}`])
  const bot = mineflayer.createBot({ host, port, username: prefix + suffix, auth: 'offline', version: '1.21.11', viewDistance: 'tiny' })
  clients.add(bot)
  if (packed) pack.attach(bot)
  else bot._client.once('add_resource_pack', p => bot._client.write('resource_pack_receive', { uuid: p.uuid, result: 1 }))
  const lines = [], replies = new Map()
  bot.lines = lines
  bot.on('messagestr', (s, type) => { if (type !== 'game_info') lines.push(s) })
  bot.once('end', () => clients.delete(bot))
  bot.on('error', e => { error = e })
  bot.on('kicked', e => { error = Error(JSON.stringify(e)) })
  bot._client.on('show_dialog', p => { bot.page = simplify(p.dialog.data) })
  bot._client.on('window_items', packet => {
    const win = bot.currentWindow
    if (win && win.id === packet.windowId) win.revision = packet.stateId
  })
  bot._client.on('tab_complete', p => replies.set(p.transactionId, p.matches.map(m => m.match).sort()))
  bot.ask = (cmd, text) => {
    const from = lines.length
    bot.chat(cmd)
    return wait(() => lines.slice(from).find(s => s.includes(text)), cmd + ' → ' + text)
  }
  bot.complete = text => {
    const transactionId = ++sequence
    bot._client.write('tab_complete', { transactionId, text })
    return wait(() => replies.get(transactionId), text)
  }
  bot.dialog = async (command = '/cv deploy dialog') => {
    const old = bot.page
    bot.chat(command)
    return wait(() => bot.page && bot.page !== old && bot.page, 'deployment dialog')
  }
  bot.profile = () => JSON.parse(fs.readFileSync(path.join(cwd, 'minestom-data/players', bot._client.uuid + '.json')))
  await wait(() => lines.some(s => s.includes('独立测试档案')) && log.includes(`player=${bot.username} status=`), 'login')
  if (packed) await wait(() => log.includes(`player=${bot.username} status=SUCCESSFULLY_LOADED`), 'compact panel')
  return bot
}

function seedPlayers (names) {
  const players = path.join(cwd, 'minestom-data/players')
  fs.mkdirSync(players, { recursive: true })
  for (const suffix of names) {
    const name = prefix + suffix, uuid = nameToMcOfflineUUID(name)
    fs.writeFileSync(path.join(players, uuid + '.json'), JSON.stringify({
      name, uuid, receivedStarter: true, briefed: true, tutorialDone: true, money: 500000, level: 9,
      loadout: { 3: { id: 'quantum_cpu', amount: 1 } }
    }), { flag: 'wx' })
  }
}

async function queueCards () {
  // A malformed extra map must not prevent other cards from rendering.
  const maps = path.join(cwd, 'maps-copy/maps')
  const invalid = fs.readFileSync(path.join(maps, 'route.yml'), 'utf8')
    .replace('id: route', 'id: unknown').replace('name: 普通路线', 'name: 无有效难度')
  fs.writeFileSync(path.join(maps, 'unknown.yml'), invalid + '\ntiers: [UNKNOWN]\n', { flag: 'wx' })
  const names = ['a', 'b', 'c', 'd', 'e', 'f', 'g']
  seedPlayers(names)
  await start(false, true)
  const [a, b, c, d, e, viewer, painted] = await Promise.all(names.map(s => login(s, s === 'g')))
  await a.ask('/party invite ' + b.username, '已发出邀请')
  await b.ask('/party accept', '已加入小队')
  await a.ask('/cv queue rustport NORMAL trio ranked fill', '排位')
  await c.ask('/cv queue rustport NORMAL trio casual fill', '普通')
  await d.ask('/cv queue rustport SECRET', '已加入匹配')
  await e.ask('/cv queue chiyuan CONFIDENTIAL', '已加入匹配')
  const initial = await viewer.dialog()
  const art = await painted.dialog()
  const rust = '锈港 · 25 分钟\n每局最多 5 队\n▶ 常规 · 等待 3 人\n机密 · 等待 0 人\n绝密 · 等待 1 人'
  const hot = '赤渊地热站 · 25 分钟\n每局最多 5 队\n▶ 机密 · 等待 1 人\n绝密 · 等待 0 人'
  const button = (page, label) => page.actions.find(b => b.label === label)
  const glyphs = require('../../src/main/resources/ui/compact_deploy.json').tiles
  function tile (page, id, variant) {
    const part = page.body.contents.extra.find(p => p.text === glyphs[id][variant])
    assert(part, `missing ${id} ${variant}`)
    return part
  }
  function privatePage (page) {
    const wire = JSON.stringify(page)
    assert.doesNotMatch(wire, /试验场|内部地图|未发布|无有效难度|proving|draft/)
    for (const char of Object.values(glyphs.proving)) assert(!wire.includes(char))
    for (const player of [a, b, c, d, e]) assert(!wire.includes(player.username))
  }
  for (const page of [initial, art]) {
    privatePage(page)
    assert.equal(page.title.text, '部署行动 · 锈港 · 常规 · 等待 3 人 · 每局最多 5 队')
    assert.match(button(page, '普通路线').tooltip, /每局最多 4 队\n▶ 常规 · 等待 0 人/)
  }
  assert.equal(button(initial, '✔ 锈港').tooltip, rust)
  assert.equal(button(initial, '赤渊地热站').tooltip, hot)
  assert.equal(tile(art, 'rustport', 'next').hover_event.value, rust)
  assert.equal(tile(art, 'chiyuan', 'normal').hover_event.value, hot)
  const route = await viewer.dialog(button(initial, '普通路线').action.command)
  assert.equal(route.title.text, '部署行动 · 普通路线 · 常规 · 等待 0 人 · 每局最多 4 队')
  const ranked = await viewer.dialog(button(route, '排位赛').action.command)
  const again = await viewer.dialog(button(ranked, '锈港').action.command)
  assert.equal(again.title.text, '部署行动 · 锈港 · 常规 · 排位 · 等待 3 人 · 每局最多 5 队')
  console.log('PASS mixed ranked duo and casual solo, independent map and tier pools, spawn group cap and visibility')

  const command = tile(art, 'chiyuan', 'normal').click_event.command
  const active = await painted.dialog(command)
  privatePage(active)
  assert.equal(active.title.text, '部署行动 · 赤渊地热站 · 机密 · 等待 1 人 · 每局最多 5 队')
  const closed = tile(active, 'NORMAL', 'dim')
  assert(!closed.click_event)
  assert.equal(closed.hover_event.value, '这张地图不开放该难度')
  assert.equal(tile(active, 'CONFIDENTIAL', 'next').hover_event.value, '机密 · 等待 1 人\n每局最多 5 队')
  painted.chat(command)
  await painted.complete('/cv queue ')
  assert.equal(painted.page, active, 'consumed map token reopened the page')
  const secret = await painted.dialog(tile(active, 'SECRET', 'normal').click_event.command)
  assert.match(secret.title.text, /赤渊地热站 · 绝密 · 等待 0 人/)
  const retained = await painted.dialog(tile(secret, 'rustport', 'normal').click_event.command)
  assert.match(retained.title.text, /锈港 · 绝密 · 等待 1 人/)
  console.log('PASS packed map and tier clicks, disabled normal tier, stale token and supported tier retained')

  async function chest (bot, slot) {
    const previous = bot.currentWindow
    if (slot === undefined) bot.chat('/cv deploy chest')
    else bot._client.write('window_click', { windowId: previous.id, stateId: previous.revision, slot,
      mouseButton: 0, mode: 0, changedSlots: [], cursorItem: null })
    const window = await wait(() => bot.currentWindow !== previous && Number.isInteger(bot.currentWindow?.revision) && bot.currentWindow, 'new chest')
    privatePage(window.slots.slice(0, window.inventoryStart).map(item => item?.components))
    return window
  }
  const lore = (win, slot) => win.slots[slot].componentMap.get('lore').data.map(pack.text).join('\n')
  for (const bot of [viewer, painted]) {
    const first = await chest(bot)
    assert.match(lore(first, 11), /每局最多 4 队/)
    const chosen = await chest(bot, 10)
    assert.equal(lore(chosen, 10), bot === viewer ? hot
      : '赤渊地热站 · 25 分钟\n每局最多 5 队\n机密 · 等待 1 人\n▶ 绝密 · 等待 0 人')
    assert.equal(lore(chosen, 20), '这张地图不开放该难度')
    assert.equal(lore(chosen, 22), '机密 · 等待 1 人\n每局最多 5 队')
    await chest(bot, 12)
    const regular = await chest(bot, 20)
    assert.equal(lore(regular, 12), rust)
    const compact = await chest(bot, 26)
    assert.equal(compact.inventoryStart, 27)
    assert.equal(lore(compact, 3), rust)
    assert.equal(lore(compact, 1), hot)
    const selected = await chest(bot, 1)
    assert.equal(lore(selected, 9), '这张地图不开放该难度')
    assert.equal(lore(selected, 10), '机密 · 等待 1 人\n每局最多 5 队')
    await chest(bot, 3)
    const restored = await chest(bot, 9)
    assert.equal(lore(restored, 3), rust)
    bot.closeWindow(restored)
    assert.equal(bot.profile().money, 500000)
    assert(!bot.profile().activeRaid)
  }
  await b.ask('/cv cancel', '已取消匹配')
  const remaining = await viewer.dialog()
  assert.match(remaining.title.text, /常规 · 排位 · 等待 1 人/)
  await c.ask('/cv cancel', '已取消匹配')
  const empty = await painted.dialog()
  assert.match(empty.title.text, /常规 · 等待 0 人/)
  assert.match(tile(empty, 'rustport', 'next').hover_event.value, /绝密 · 等待 1 人/)
  await d.ask('/cv cancel', '已取消匹配')
  await e.ask('/cv cancel', '已取消匹配')
  console.log('PASS packed and plain regular and compact chest lore and tier clicks, whole-party cancellation, refresh and no charge')
  await stop()
}

// Read the first rendered line, not a label repeated in a tooltip, tile or lower button.
function deploymentLinks (page, packed, { queued = false, changed = false } = {}) {
  const body = (Array.isArray(page.body) ? page.body[0] : page.body).contents
  const parts = []
  function visit (part, command) {
    if (Array.isArray(part)) return part.forEach(child => visit(child, command))
    if (typeof part === 'string') parts.push({ text: part, command })
    else if (part) {
      const click = part.click_event?.command || command
      visit(part.text ?? part[''], click)
      visit(part.extra, click)
    }
  }
  visit(body)
  const line = parts.map(part => part.text).join('').split('\n')[0]
  const labels = queued ? ['取消匹配'] : ['查看报价', '开始匹配']
  if (queued) assert.equal(line, '【取消匹配】')
  else assert.match(line, changed ? /^小队已变化，请确认 +【查看报价】 {3,4}【开始匹配】$/ : /^【查看报价】 {3,4}【开始匹配】$/)
  const end = parts.findIndex(part => part.text.includes('\n'))
  const first = end < 0 ? parts : parts.slice(0, end)
  const links = first.filter(part => part.command)
  assert.deepEqual(links.map(part => part.text), labels.map(label => `【${label}】`))
  const glyphs = require('../../src/main/resources/ui/compact_deploy.json').tiles
  function action (label, glyph) {
    const matches = packed ? parts.filter(part => part.text === glyph) : page.actions.filter(b => b.label === label)
    assert.equal(matches.length, 1, `missing or duplicate ${label}`)
    return packed ? matches[0].command : matches[0].action.command
  }
  for (const [i, label] of labels.entries()) {
    const glyph = i === 0 && !queued ? glyphs.info.normal : glyphs.start[queued ? 'cancel' : 'normal']
    assert.match(links[i].command, /^\/cv ui [\da-f-]{36}$/)
    assert.equal(links[i].command, action(label, glyph), `header and ${label} must share a token`)
  }
  if (queued) {
    if (packed) assert.equal(action('查看报价', glyphs.info.normal), undefined)
    else assert(!page.actions.some(b => b.label === '查看报价' || b.label === '开始匹配'))
    return { cancel: links[0].command }
  }
  assert.notEqual(links[0].command, links[1].command)
  return { quote: links[0].command, start: links[1].command,
    switchMap: page.title.text.includes('锈港') ? action('赤渊地热站', glyphs.chiyuan.normal) : undefined }
}

async function queueHeaders () {
  seedPlayers('hijk')
  await start(false, true)
  for (const [suffix, partner, packed] of [['h', 'i', false], ['j', 'k', true]]) {
    const leader = await login(suffix, packed), mate = await login(partner, !packed)
    const count = (bot, text) => bot.lines.filter(line => line.includes(text)).length
    const initial = await leader.dialog()
    assert.match(initial.title.text, /^部署行动 · 锈港 · 常规/)
    const old = deploymentLinks(initial, packed)
    mate.chat(old.quote)
    mate.chat(old.start)
    await mate.ask('/cv status', '大厅')
    assert.equal(count(mate, '战备值 ◈'), 0)
    const map = await leader.dialog(old.switchMap)
    assert.match(map.title.text, /^部署行动 · 赤渊地热站 · 机密/)
    const selected = deploymentLinks(map, packed)
    assert.notEqual(old.start, selected.start)
    assert.notEqual(old.quote, selected.quote)
    leader.chat(old.quote)
    leader.chat(old.start)
    await leader.complete('/cv queue ')
    assert.equal(leader.page, map)
    assert.equal(count(leader, '战备值 ◈'), 0)
    const quote = leader.ask(selected.quote, '入场费 ◈32000')
    leader.chat(selected.quote)
    leader.chat(selected.start)
    await quote
    await leader.ask('/cv status', '大厅')
    assert.equal(count(leader, '战备值 ◈'), 1)
    assert.equal(count(leader, '已加入匹配'), 0)

    const solo = deploymentLinks(await leader.dialog(), packed)
    await leader.ask('/party invite ' + mate.username, '已发出邀请')
    await mate.ask('/party accept', '已加入小队')
    const pending = leader.dialog(solo.start)
    leader.chat(solo.start)
    const confirmation = await pending
    const confirmed = deploymentLinks(confirmation, packed, { changed: true })
    assert.match(JSON.stringify(confirmation.body), /小队已变化，请队长重新确认/)
    assert(JSON.stringify(confirmation.body).includes(mate.username))
    assert.notEqual(confirmed.start, solo.start)
    await leader.complete('/cv queue ')
    assert.equal(leader.page, confirmation)
    assert.equal(count(leader, '已加入匹配'), 0)
    const joined = leader.ask(confirmed.start, '已加入匹配 chiyuan · CONFIDENTIAL')
    leader.chat(confirmed.start)
    await joined
    await mate.ask('/cv status', '匹配中')
    const stale = deploymentLinks(await leader.dialog(), packed, { queued: true })
    const queued = await leader.dialog()
    assert.match(queued.title.text, /^匹配中 · 赤渊地热站 · 机密/)
    const current = deploymentLinks(queued, packed, { queued: true })
    assert.notEqual(current.cancel, stale.cancel)
    leader.chat(stale.cancel)
    await leader.complete('/cv queue ')
    assert.equal(count(leader, '已取消匹配'), 0)
    const cancelled = leader.ask(current.cancel, '已取消匹配')
    leader.chat(current.cancel)
    await cancelled
    for (const bot of [leader, mate]) {
      await bot.ask('/cv status', '大厅')
      assert.equal(count(bot, '已加入匹配'), 1)
      assert.equal(count(bot, '已取消匹配'), 1)
      assert.equal(count(bot, '你没有在排队'), 0)
      assert.equal(bot.profile().money, 500000)
      assert(!bot.profile().activeRaid)
    }
    console.log('PASS', packed ? 'packed' : 'plain', 'deployment header tokens, quote, map switch, roster reconfirmation, single signup and cancellation')
  }
  await stop()
}

async function run () {
  assert(fs.statSync(path.join(root, '.git')).isFile())
  cwd = fs.mkdtempSync(path.join(root, 'build/map-access-'))
  execFileSync('python3', ['-B', '-c', `
from pathlib import Path
import shutil, sys, yaml
src = Path(sys.argv[1]); dst = Path('maps-copy')
shutil.copytree(src / 'maps', dst / 'maps')
shutil.copytree(src / 'templates', dst / 'templates')
base = yaml.safe_load((dst / 'maps/proving.yml').read_text())
for key, label, test, enabled in [('lab','内部地图',True,True), ('draft','未发布',False,False), ('route','普通路线',False,True)]:
    data = dict(base, id=key, name=label, test=test, enabled=enabled)
    (dst/'maps'/(key+'.yml')).write_text(yaml.safe_dump(data, allow_unicode=True))
`, path.join(root, 'build/world-content')], { cwd })
  if (cards) return queueCards()
  if (header) return queueHeaders()
  await start(false, true)
  const a = await login('a'), b = await login('b', true)
  const publicMaps = ['chiyuan', 'route', 'rustport']
  const help = await a.ask('/cv help', '地图 ')
  assert.deepEqual(help.split('\n')[0].replace(/^地图 /, '').split('、').sort(), publicMaps)
  assert.match(help, /\/cv training/)
  assert.deepEqual(await a.complete('/cv queue '), publicMaps)
  assert.deepEqual(await a.complete('/cv deploy '), ['auto', 'chest', 'compact', 'dialog', ...publicMaps].sort())
  for (const map of ['proving', 'lab', 'training', 'draft']) {
    assert.deepEqual(await a.complete(`/cv queue ${map} `), [])
    assert.deepEqual(await a.complete(`/cv deploy ${map} NORMAL `), [])
  }
  assert.deepEqual(await a.complete('/cv queue chiyuan '), ['CONFIDENTIAL', 'SECRET'])
  const page = JSON.stringify(await a.dialog())
  assert.match(page, /锈港/)
  assert.match(page, /普通路线/)
  assert.doesNotMatch(page, /试验场|内部地图|未发布/)
  const painted = JSON.stringify(await b.dialog())
  const tiles = require('../../src/main/resources/ui/compact_deploy.json').tiles
  assert(painted.includes(tiles.rustport.next))
  for (const glyph of Object.values(tiles.proving)) assert(!painted.includes(glyph))
  a.chat('/cv deploy chest')
  const chest = await wait(() => a.currentWindow && a.currentWindow.slots[10] && a.currentWindow, 'deploy chest')
  const names = JSON.stringify(chest.slots.slice(9, 18).map(i => i?.components))
  assert.match(names, /普通路线/)
  assert.doesNotMatch(names, /试验场|内部地图|未发布/)
  a.closeWindow(chest)
  const before = a.profile()
  for (const cmd of ['queue', 'queue PROVING NORMAL', 'deploy lab NORMAL', 'queue draft', 'queue training', 'queue chiyuan NORMAL']) {
    await a.ask('/cv ' + cmd, '无效地图')
  }
  await a.ask('/cv status', '大厅')
  assert.deepEqual(a.profile(), before)
  console.log('PASS hidden cards, help, both completion levels, direct commands and no charge')
  await a.ask('/party invite ' + b.username, '已发出邀请')
  await b.ask('/party accept', '已加入小队')
  await a.ask('/cv queue lab NORMAL', '无效地图')
  await b.ask('/cv status', '大厅')
  await a.ask('/cv queue route NORMAL', '已加入匹配')
  await wait(() => a.profile().activeRaid && a.profile().activeRaid === b.profile().activeRaid, 'same public raid')
  for (const bot of [a, b]) assert.equal(bot.profile().deployment.map, 'route')
  console.log('PASS test flag follows map metadata and a normal party deploys')
  await stop()
  await start(false, false)
  const noMaps = await login('c')
  assert.deepEqual(await noMaps.complete('/cv queue '), [])
  await noMaps.ask('/cv deploy', '暂无可报名的地图')
  await noMaps.ask('/cv queue', '无效地图')
  await stop()
  await start(undefined, false)
  const local = await login('d')
  assert.deepEqual(await local.complete('/cv queue '), ['proving'])
  await local.ask('/cv queue', '已加入匹配')
  await local.ask('/cv cancel', '已取消匹配')
  await stop()
  await start(true, true)
  const trial = await login('e')
  assert.deepEqual(await trial.complete('/cv queue '), [...publicMaps, 'lab', 'proving'].sort())
  await trial.ask('/cv deploy lab NORMAL', '已加入匹配')
  await trial.ask('/cv cancel', '已取消匹配')
  await trial.ask('/cv queue proving NORMAL', '· proving · 小队')
  await stop()
  console.log('PASS empty catalog, local default and explicit test host with published test maps')
}

run().catch(e => { process.exitCode = 1; console.error(e, log?.slice(-1600)) }).finally(async () => {
  for (const bot of clients) bot.quit()
  if (child && !closed && child.pid && child.exitCode === null && !child.signalCode) {
    child.kill('SIGKILL')
    await new Promise(resolve => child.once('close', resolve))
  }
  if (cwd) fs.rmSync(cwd, { recursive: true, force: true })
})
