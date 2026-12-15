// After :platform:minestom:installDist, use the worktree's own exported terrain and throwaway accounts.
const lootWindow = require('./loot-window')
const assert = require('node:assert/strict')
const { spawn, spawnSync, execFileSync } = require('node:child_process')
const { randomBytes } = require('node:crypto')
const fs = require('node:fs')
const { createRequire } = require('node:module')
const path = require('node:path')
const { setTimeout: sleep } = require('node:timers/promises')
const root = path.resolve(__dirname, '../..')
const lib = path.join(root, 'platform/minestom/build/install/craftov/lib')
const mineflayer = createRequire(path.join(root, 'tools/bot/package.json'))('mineflayer')
const packTest = process.argv.includes('--packs')
const port = packTest ? 26548 : 26243
const modelPack = require('./model-pack')(port)
const tag = 'Lost' + randomBytes(4).toString('hex')
const online = new Set()
const opened = new WeakSet()
const squadTest = process.argv.includes('--squad')
const consumedTest = process.argv.includes('--consumed')
let cwd, run, interrupted

function fixtures () {
  assert(fs.statSync(path.join(root, '.git')).isFile(), 'Use a linked worktree')
  fs.accessSync(path.join(lib, 'minestom.jar'))
  cwd = fs.mkdtempSync(path.join(root, 'build/salvage-'))
  execFileSync('python3', ['-c', `
from pathlib import Path
import sys, yaml, shutil
root = Path(sys.argv[1])
src = root/'build/world-content'
out = Path('content')
(out/'maps').mkdir(parents=True)
for name in ('craftov_tpl_proving','craftov_lobby'):
    shutil.copytree(src/'templates'/name, out/'templates'/name)
base = yaml.safe_load((src/'maps/proving.yml').read_text())
base.update(ai=[],bosses=[],switches=[],extracts=[base['extracts'][0]])
base['extracts'][0]['seconds'] = 1
base['spawns'] = [dict(group=i,x=106.5,y=65,z=13.5) for i in [1,2,3]]
base.update(id='normal',test=False,containers=[])
(out/'maps/normal.yml').write_text(yaml.safe_dump(base,allow_unicode=True))
base.update(id='jackpot',containers=[dict(type='vault',x=104.5,y=65,z=13.5)])
(out/'maps/jackpot.yml').write_text(yaml.safe_dump(base,allow_unicode=True))
base.update(id='trials',containers=[dict(type='test_meds',x=104.5,y=65,z=13.5)])
(out/'maps/trials.yml').write_text(yaml.safe_dump(base,allow_unicode=True))
base.update(id='guardcheck',containers=[],ai=[dict(x=108.5,y=65,z=13.5,count=1,radius=3,kind='guard')])
(out/'maps/guardcheck.yml').write_text(yaml.safe_dump(base,allow_unicode=True))
fast = Path('fast/content')
fast.mkdir(parents=True)
config = yaml.safe_load((root/'src/main/resources/config.yml').read_text())
config['tiers']['NORMAL']['ai-count']=1
config['ai']['count-multiplier']=1
config['insurance'].update({'loss-chance':0, 'return-minutes':0})
if sys.argv[2] == 'squad':
    config['luck']['qualify']={'min-seconds':0,'min-searches':1}
    config['luck']['quota'].update({'per-minute':0,'per-search':1000})
    config['luck']['behaviour'].update({'profit-weight':0.4,'profit-base':50000,'profit-scale':2,
        'red-weight':0,'kd-weight':0,'coop-weight':0})
if sys.argv[2] in ('squad', 'consumed'):
    sample, category, rarity = ('painkiller','MEDICAL','BLUE') if sys.argv[2]=='consumed' else ('gold_bar','VALUABLE','GOLD')
    data=root/'src/main/resources'
    items=yaml.safe_load((data/'items.yml').read_text())
    for key,item in items['items'].items():
        if key!=sample and item.get('category','VALUABLE')==category and item.get('rarity')==rarity:
            item['lootable']=False
    (fast/'items.yml').write_text(yaml.safe_dump(items, allow_unicode=True))
    loot=yaml.safe_load((data/'loot.yml').read_text())
    loot['containers']['vault'].update(items=[1,1],categories={category:1},rarity={rarity:1})
    loot['jackpots']={}
    (fast/'loot.yml').write_text(yaml.safe_dump(loot, allow_unicode=True))
(fast/'config.yml').write_text(yaml.safe_dump(config,allow_unicode=True))
`, root, consumedTest ? 'consumed' : squadTest ? 'squad' : 'default'], { cwd })
}

async function wait (check, description, timeout = 18000) {
  const end = Date.now() + timeout
  while (true) {
    if (interrupted) throw interrupted
    if (run.error) throw run.error
    if (!run.stopping && run.closed) throw Error('Unexpected server exit')
    const result = check()
    if (result) return result
    if (Date.now() > end) throw Error('Timeout waiting for ' + description)
    await sleep(35)
  }
}

function listener () {
  const r = spawnSync('lsof', ['-nP', '-a', `-iTCP:${port}`, '-sTCP:LISTEN', '-Fpn'], { encoding: 'utf8' })
  if (r.error || r.stderr || ![0, 1].includes(r.status)) throw r.error || Error(r.stderr)
  return r.stdout.split('\n').filter(s => /^[pn]/.test(s))
}

async function start () {
  if (packTest) assert.deepEqual(listener(), [])
  assert(!run || run.closed)
  const cp = path.join(cwd, 'fast') + path.delimiter + path.join(lib, '*')
  const child = spawn('java', ['-Djava.awt.headless=true', '-cp', cp, 'net.infnetwork.snowball.craftov.minestom.Server'], {
    cwd, env: { PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, HOME: cwd, TMPDIR: cwd, LANG: 'en_US.UTF-8',
      ...modelPack.env,
      CRAFTOV_AUTH: 'local', CRAFTOV_PORT: String(port), CRAFTOV_MAX_SQUADS: '3', CRAFTOV_WAIT_SECONDS: '2',
      CRAFTOV_RECONNECT_SECONDS: '4' }
  })
  const current = { child, log: '', stdout: '' }
  run = current
  child.once('close', () => { current.closed = true })
  child.on('error', error => { current.error = error })
  child.stdin.on('error', error => { current.error = error })
  for (const stream of [child.stdout, child.stderr]) {
    stream.setEncoding('utf8').on('data', text => {
      current.log = (current.log + text).slice(-18000)
      if (stream === child.stdout) current.stdout += text
    })
  }
  await wait(() => current.stdout.split('\n').some(line => line.startsWith('Done (') && line.includes(`127.0.0.1:${port} maps=`)), 'own server', 45000)
}

async function stop (crash = false) {
  run.stopping = true
  if (crash) assert(run.child.kill('SIGKILL'))
  else run.child.stdin.write('stop\n')
  await wait(() => run.closed && !online.size, 'shutdown', 30000)
  if (crash) assert.equal(run.child.signalCode, 'SIGKILL')
  else assert.equal(run.child.exitCode, 0)
}

async function connect (suffix) {
  if (packTest) assert.deepEqual(listener(), [`p${run.child.pid}`, `n127.0.0.1:${port}`])
  const bot = mineflayer.createBot({ host: '127.0.0.1', port, username: tag + suffix, auth: 'offline',
    version: '1.21.11', viewDistance: 'tiny', logErrors: false })
  const modelsReady = modelPack.attach(bot)
  online.add(bot)
  if (packTest) {
    for (const event of ['window_items', 'set_slot']) bot._client.on(event, packet => {
      if (packet.windowId === 0) bot.revision = packet.stateId
      else if (bot.currentWindow?.id === packet.windowId) bot.currentWindow.revision = packet.stateId
    })
  }
  bot.lines = []
  bot.on('messagestr', (line, type) => { if (type !== 'game_info') bot.lines.push(line) })
  bot.on('windowOpen', page => opened.add(page))
  bot.on('error', error => { bot.failure = error })
  bot.on('kicked', reason => { bot.failure = Error(JSON.stringify(reason)) })
  bot.once('end', () => online.delete(bot))
  await message(bot, '独立测试档案')
  await wait(modelsReady, 'Craftov pack and inventory projection')
  assert.match(bot._client.uuid, /^[0-9a-f-]{36}$/i)
  bot.file = path.join(cwd, 'minestom-data/players', bot._client.uuid + '.json')
  return bot
}

function profile (bot) { return JSON.parse(fs.readFileSync(bot.file, 'utf8')) }
function seed (bot, modify) {
  assert(run.closed, 'only seed stopped fixtures')
  const p = profile(bot)
  assert(!p.deployment && !p.activeRaid)
  modify(p)
  fs.writeFileSync(bot.file, JSON.stringify(p))
}
function message (bot, text, from = 0) {
  return wait(() => {
    if (bot.failure) throw bot.failure
    if (!online.has(bot)) throw Error('Disconnected ' + bot.username)
    return bot.lines.slice(from).find(line => line.includes(text))
  }, bot.username + ' ' + text)
}
async function deploy (bot, map = 'normal', ranked = false) {
  bot.lines.length = 0
  bot.chat('/cv queue ' + map + (ranked ? ' NORMAL ranked' : ''))
  await message(bot, `· ${map} · 小队`)
  return profile(bot).activeRaid
}
async function closeMenu (bot) {
  if (bot.currentWindow) bot.closeWindow(bot.currentWindow)
  await sleep(150)
}
async function leave (bot) {
  await closeMenu(bot)
  bot.chat('/cv leave confirm')
  await message(bot, '已放弃本次行动')
}
async function walkToExit (bot) {
  await closeMenu(bot)
  const { x, z } = bot.entity.position
  await bot.look(Math.atan2(x - 106.5, z - 8.5), 0, true)
  bot.setControlState('forward', true)
  try {
    await wait(() => Math.hypot(bot.entity.position.x - 106.5, bot.entity.position.z - 8.5) < 1.2, 'enter extract')
  } finally { bot.clearControlStates() }
}
async function extract (bot) {
  await walkToExit(bot)
  await message(bot, '撤离成功')
}

function equipment (p) {
  return [...Object.values(p.loadout), ...p.stash, ...p.mailbox, ...p.secure, ...p.claims.map(c => c.item)]
}
function prepare (a, b) {
  seed(a, p => {
    p.autoInsure = true
    p.loadout = { 36: { id: 'pack_1', amount: 1, uid: 'insured-pack' } }
    p.secure = [{ id: 'pocket_watch', amount: 1 }]
    p.stash = []
    p.mailbox = []
    p.claims = []
    p.tasks = ['SEARCH', 'AI_KILL', 'PLAYER_KILL'].map(kind => ({ kind, target: 8, progress: 0 }))
  })
  seed(b, p => {
    p.loadout = {}
    p.secure = []
    p.stash = []
    p.mailbox = []
    p.tasks = ['SEARCH', 'AI_KILL', 'PLAYER_KILL'].map(kind => ({ kind, target: 8, progress: 0 }))
  })
}

async function openBody (bot, filter = () => true) {
  const hit = await wait(() => Object.values(bot.entities).find(e => e.name === 'interaction' && filter(e)), 'salvage marker')
  await bot.activateEntityAt(hit, hit.position.offset(0, 0.25, 0))
  const page = await wait(() => opened.has(bot.currentWindow) && lootWindow.revealed(bot.currentWindow), 'salvage window')
  return { hit, items: lootWindow.stacks(page) }
}

function botPack (bot) { return bot.inventory.slots[8]?.componentMap.get('item_model')?.data === 'craftov:pack_1' }

async function privateCollision (donor, rival) {
  prepare(donor, rival)
  const uid = 'private-child'
  seed(donor, p => {
    p.loadout[20] = { id: 'helmet_2', amount: 1, uid, dura: 11.5 }
    p.loadout[39] = { id: 'helmet_1', amount: 1, uid: 'kept' }
    p.secure = []
  })
  // Reproduce two legacy accounts reusing an identifier. A different id also fits a secure cell.
  seed(rival, p => {
    p.autoInsure = false
    p.loadout[4] = { id: 'pocket_watch', amount: 1, uid }
  })
  await start()
  const [a, b] = await Promise.all(['A', 'B'].map(connect))
  const [raid, other] = await Promise.all([deploy(a), deploy(b)])
  assert(raid && raid === other)
  a._client.write('window_click', { windowId: 0, stateId: a.revision, slot: 8, mouseButton: 0,
    mode: 4, changedSlots: [], cursorItem: null })
  await message(a, '仅本人可取回')
  await leave(b)
  const { hit } = await openBody(a)
  for (const [mode, mouseButton, reason] of [[0, 0, '物资仍在箱内'], [2, 4, '无法放入该快捷栏'], [1, 0, '无法存入安全箱']]) {
    const page = a.currentWindow
    const mark = a.lines.length
    assert(Number.isInteger(page.revision))
    a._client.write('window_click', { windowId: page.id, stateId: page.revision, slot: 0, mouseButton,
      mode, changedSlots: [], cursorItem: null })
    await message(a, reason, mark)
    await wait(() => a.currentWindow !== page && opened.has(a.currentWindow), 'unspent original offer')
    assert.equal(lootWindow.stacks(a.currentWindow)[0].componentMap.get('item_model').data, 'craftov:pocket_watch')
    assert(a.entities[hit.id])
  }
  await extract(a)
  await message(a, '找回 2 件，未找回 0 件')
  await wait(() => profile(a).mailbox.length === 2 && profile(a).insuranceResults[0].announced, 'settled ground claims')
  const verify = () => {
    const saved = profile(a)
    assert.equal(saved.insuranceResults[0].eligible, 2)
    assert.equal(saved.loadout[39].uid, 'kept')
    assert.deepEqual(saved.mailbox.map(i => i.uid).sort(), ['insured-pack', uid])
    assert.equal(saved.mailbox.find(i => i.uid === uid).dura, 11.5)
    assert.equal(saved.claims.length, 0)
    const all = [...equipment(saved), ...equipment(profile(b))]
    for (const key of [uid, 'insured-pack', 'kept']) assert.equal(all.filter(i => i.uid === key).length, 1, key)
    assert(!all.some(i => i.id === 'pocket_watch'))
  }
  verify()
  await stop()
  await start()
  await Promise.all(['A', 'B'].map(connect))
  verify()
  await stop()
  console.log('PASS duplicate UID refused via ordinary, hotbar and secure pickups, one retained and two returned items after restart')
}

async function combinedPackLoss (donor, rival) {
  prepare(donor, rival)
  seed(donor, p => {
    p.loadout[20] = { id: 'helmet_2', amount: 1, uid: 'ground-helmet', dura: 8.5 }
    p.loadout[39] = { id: 'helmet_1', amount: 1, uid: 'worn-helmet' }
  })
  await start()
  const [a, b] = await Promise.all(['A', 'B'].map(connect))
  const [raid, other] = await Promise.all([deploy(a), deploy(b)])
  assert(raid && raid === other)
  a._client.write('window_click', { windowId: 0, stateId: a.revision, slot: 8, mouseButton: 0,
    mode: 4, changedSlots: [], cursorItem: null })
  await message(a, '仅本人可取回')
  await leave(a)
  const receipt = () => profile(a).insuranceResults.find(r => r.raid === raid)
  assert.deepEqual(profile(a).claims.map(c => c.item.uid).sort(), ['ground-helmet', 'insured-pack', 'worn-helmet'])
  assert.equal(receipt().eligible, 3)
  assert.equal(receipt().rolled, 3)
  assert.equal(receipt().returned, -1)
  const { items } = await openBody(b)
  assert.equal(items.length, 1)
  assert.equal(items[0].componentMap.get('item_model').data, 'craftov:helmet_1')
  await b.clickWindow(0, 0, 0)
  await message(b, '已放入行动背包')
  await extract(b)
  await message(a, '找回 2 件，未找回 1 件（其中 1 件因被带出撤销理赔）')
  await wait(() => profile(a).mailbox.length === 2 && receipt().announced, 'combined insurance closure')
  assert.equal(receipt().returned, 2)
  assert.deepEqual(profile(a).mailbox.map(i => i.uid).sort(), ['ground-helmet', 'insured-pack'])
  assert.equal(profile(b).loadout[39].uid, 'worn-helmet')
  assert.equal(profile(a).claims.length, 0)
  await stop()
  console.log('PASS one receipt for carried and ground losses, only the carried UID revoked, two ground returns')
}

async function playerTest (crash) {
  await start()
  const [a, b] = await Promise.all(['A', 'B'].map(connect))
  const [first, second] = await Promise.all([deploy(a), deploy(b)])
  assert(first && first === second)
  await leave(a)
  const dead = profile(a)
  assert.equal(dead.claims[0].waitingFor, first)
  assert.equal(dead.secure[0].id, 'pocket_watch')
  const { hit, items } = await openBody(b)
  assert.equal(items.length, 1)
  assert.equal(items[0].componentMap.get('item_model').data, 'craftov:pack_1')
  await b.clickWindow(0, 0, 0)
  await message(b, '已放入行动背包')
  await wait(() => !b.entities[hit.id] && !b.currentWindow, 'empty bag removed')
  assert.equal(profile(a).claims.length, 1)
  if (packTest) {
    assert(botPack(b))
    const old = b.revision
    const drop = () => b._client.write('window_click', { windowId: 0, stateId: old, slot: 8, mouseButton: 0,
      mode: 4, changedSlots: [], cursorItem: null })
    drop()
    await message(b, '仅本人可取回')
    b.setControlState('sneak', true)
    await message(b, '已拾取并穿戴背包')
    b.clearControlStates()
    drop()
    await sleep(250)
    assert(botPack(b))
    assert.equal(b.lines.filter(s => s.includes('已卸下背包')).length, 1)
    assert.equal(profile(a).claims[0].item.uid, 'insured-pack')
    console.log('PASS foreign insured pack removed and retrieved, old throw rejected, original claim still pending')
  }
  if (!crash) {
    await extract(b)
    assert.equal(profile(a).claims.length, 0)
    assert.equal(profile(b).tasks[0].progress, 0)
    assert.deepEqual(profile(b).luck.pity, {})
    assert.equal(profile(b).loadout[36].uid, 'insured-pack')
    assert(!profile(b).loadout[36].insured)
  }
  await stop(crash)
  for (let i = 0; i < 2; i++) {
    await start()
    const [one, two] = await Promise.all(['A', 'B'].map(connect))
    await wait(() => !profile(one).claims.length && !profile(two).activeRaid, 'final recoveries')
    const count = bot => equipment(profile(bot)).filter(item => item.uid === 'insured-pack').length
    assert.equal(count(one), Number(crash))
    assert.equal(count(two), Number(!crash))
    if (packTest) {
      const receipt = profile(one).insuranceResults.find(entry => entry.raid === first)
      assert.equal(receipt.eligible, 1)
      assert.equal(receipt.rolled, 1)
      assert.equal(receipt.returned, Number(crash))
    }
    assert.equal(profile(one).secure[0].id, 'pocket_watch')
    if (crash) assert.equal(profile(two).mail.length, 1)
    await stop()
  }
  console.log('PASS secure protected, empty marker removed and two restarts after', crash ? 'carrier crash' : 'confirmed extraction')
}

async function guardTest () {
  await start()
  const bot = await connect('NPC')
  await deploy(bot, 'guardcheck')
  const npc = await wait(() => Object.values(bot.entities).find(e => e.name === 'husk'), 'guard')
  for (let i = 0; i < 12 && bot.entities[npc.id]; ++i) {
    await bot.lookAt(npc.position.offset(0, 1.3, 0), true)
    await sleep(120)
    bot.attack(npc)
    await sleep(480)
  }
  await message(bot, '已击败敌方守卫')
  const { items } = await openBody(bot)
  assert(items.length > 0)
  const signature = list => list.map(i => [i.componentMap.get('item_model').data, i.count])
  await closeMenu(bot)
  const second = await openBody(bot)
  assert.deepEqual(signature(second.items), signature(items))
  await bot.clickWindow(0, 0, 0)
  await message(bot, '已放入行动背包')
  await extract(bot)
  assert.equal(profile(bot).stats.ai_kills, 1)
  assert.deepEqual(profile(bot).luck.pity, {})
  assert.equal(bot.lines.filter(s => s.includes('已放入行动背包')).length, 1)
  console.log('PASS guard shared inventory, stable reopen and single pickup')
  await stop()
}

async function samplesAndDisconnect () {
  await start()
  const [a, b] = await Promise.all(['A', 'B'].map(connect))
  await Promise.all([deploy(a, 'trials'), deploy(b, 'trials')])
  const samples = e => Math.abs(e.position.x - 104.5) < 0.1
  await openBody(a, samples)
  await a.clickWindow(0, 0, 0)
  await message(a, '已放入行动背包')
  await closeMenu(a)
  a.quit()
  await wait(() => !online.has(a), 'logout')
  await sleep(500)
  assert(profile(a).activeRaid)
  assert(!Object.values(b.entities).some(e => e.name === 'interaction' && !samples(e)))
  const dropped = await openBody(b, e => !samples(e))
  assert(!profile(a).activeRaid)
  assert.equal(dropped.items.length, 1)
  assert.equal(dropped.items[0].componentMap.get('item_model').data, 'craftov:pack_1')
  assert.equal(profile(a).secure[0].id, 'pocket_watch')
  await b.clickWindow(0, 0, 0)
  await message(b, '已放入行动背包')
  await extract(b)
  assert.equal(profile(a).claims.length, 0)
  assert.equal(profile(b).loadout[36].uid, 'insured-pack')
  assert(!equipment(profile(b)).some(item => item.test))
  console.log('PASS reconnect grace, timeout, trial excluded and offline owner return cancelled')
  await stop()
}

async function simultaneous () {
  await start()
  const [a, b, c] = await Promise.all(['A', 'B', 'C'].map(connect))
  const raids = await Promise.all([a, b, c].map(bot => deploy(bot)))
  assert.equal(new Set(raids).size, 1)
  await leave(a)
  await Promise.all([openBody(b), openBody(c)])
  await Promise.all([b.clickWindow(0, 0, 0), c.clickWindow(0, 0, 0)])
  const took = bot => bot.lines.some(s => s.includes('已放入行动背包'))
  await wait(() => took(b) || took(c), 'one pickup')
  await sleep(250)
  assert.notEqual(took(b), took(c))
  await Promise.all([extract(b), extract(c)])
  assert.equal([a, b, c].flatMap(x => equipment(profile(x))).filter(i => i.uid === 'insured-pack').length, 1)
  assert.equal(profile(a).claims.length, 0)
  console.log('PASS simultaneous clicks on one slot, two extractions and exactly one owner')
  await stop()
}

async function failedRecovery () {
  await start()
  const [a, b] = await Promise.all(['A', 'B'].map(connect))
  await Promise.all([deploy(a), deploy(b)])
  await leave(a)
  await openBody(b)
  await b.clickWindow(0, 0, 0)
  await message(b, '已放入行动背包')
  const before = fs.readFileSync(b.file)
  const pending = a.file + '.unsaved'
  fs.writeFileSync(pending, 'private fixture only', { flag: 'wx' })
  await walkToExit(b)
  await wait(() => !online.has(b), 'failed recovery disconnect')
  assert.match(b.failure.message, /档案读写失败/)
  assert(!b.lines.some(line => line.includes('撤离成功')))
  assert.deepEqual(fs.readFileSync(b.file), before)
  assert.equal(profile(a).claims.length, 1)
  fs.unlinkSync(pending)
  await assert.rejects(connect('B'), /档案读写失败/)
  await stop()
  await start()
  const [original, returned] = await Promise.all(['A', 'B'].map(connect))
  await wait(() => !profile(original).claims.length && !profile(returned).activeRaid, 'rollback after restart')
  assert.equal(equipment(profile(original)).filter(i => i.uid === 'insured-pack').length, 1)
  assert(!equipment(profile(returned)).some(i => i.uid === 'insured-pack'))
  console.log('PASS unreadable owner blocks the whole extraction, reconnect denied, restart restores one owner')
  await stop()
}

async function takeSlot (bot, slot) {
  const start = bot.lines.length
  const page = bot.currentWindow
  await bot.clickWindow(slot, 0, 0)
  await message(bot, '已放入行动背包', start)
  await wait(() => !bot.currentWindow || (bot.currentWindow !== page && opened.has(bot.currentWindow)), 'redraw')
}

async function retainedPayout (donor, receiver, crash) {
  prepare(donor, receiver)
  seed(donor, p => {
    p.loadout = {}
    p.luck = { jackpots: { master_chip: 1000 } }
  })
  await start()
  const [a, b] = await Promise.all(['A', 'B'].map(connect))
  const [raid, other] = await Promise.all([deploy(a, 'jackpot'), deploy(b, 'jackpot')])
  assert.equal(raid, other)
  const vault = e => Math.abs(e.position.x - 104.5) < 0.1
  const page = await openBody(a, vault)
  assert.equal(page.items.at(-1).componentMap.get('item_model').data, 'craftov:master_chip')
  await takeSlot(a, page.items.length - 1)
  await leave(a)
  const origin = profile(a).luck
  assert.equal(origin.quota, 0)
  const [[uid, held]] = Object.entries(origin.raids[0].pending.refunds)
  assert.equal(held, 900000)
  await openBody(b, e => !vault(e))
  await takeSlot(b, 0)
  if (!crash) await extract(b)
  await stop(true)
  for (let i = 0; i < 2; i++) {
    await start()
    const [owner, carrier] = await Promise.all(['A', 'B'].map(connect))
    assert.equal(profile(owner).luck.quota, crash ? 900000 : 0)
    assert(!profile(owner).luck.raids[0].pending)
    assert.equal(equipment(profile(carrier)).filter(it => it.uid === uid).length, crash ? 0 : 1)
    await stop()
  }
  console.log('PASS payout UID after two restarts', crash ? 'void refunded 900000 once' : 'kept by B, A refunded 0')
}

async function foreignGear (donor, receiver) {
  prepare(donor, receiver)
  seed(donor, p => {
    p.money = 150000
    p.loadout = { 39: { id: 'helmet_6', amount: 1, dura: 60 }, 3: { id: 'gold_bar', amount: 1 } }
    p.luck = {}
  })
  seed(receiver, p => {
    p.level = 4
    p.rankPoints = 1000
    p.autoInsure = false
    p.loadout = { 3: { id: 'gold_bar', amount: 1 } }
    p.tasks[0] = { kind: 'EXTRACT_VALUE', target: 30000, progress: 0, reward: 9000, xp: 525 }
  })
  await start()
  const [a, b] = await Promise.all(['A', 'B'].map(connect))
  const [raid, other] = await Promise.all([deploy(a), deploy(b, 'normal', true)])
  assert.equal(raid, other)
  const before = profile(b)
  await leave(a)
  assert.equal(profile(a).luck.raids[0].net, -103200)
  assert.equal(profile(a).luck.boostRaids, 0)
  await openBody(b)
  await takeSlot(b, 0)
  await takeSlot(b, 0)
  await extract(b)
  const saved = profile(b)
  assert.equal(saved.loadout[3].amount, 2)
  assert.equal(saved.loadout[39].id, 'helmet_6')
  assert.equal(saved.reports[0].profit, 0)
  assert.equal(saved.reports[0].rankDelta, 0)
  assert.equal(saved.reports[0].xp, 150)
  assert.equal(saved.stats.extracted_value, before.stats.extracted_value ?? 0)
  assert.equal(saved.tasks[0].kind, 'EXTRACT_VALUE')
  assert(!saved.tasks[0].done)
  await stop(true)
  for (let i = 0; i < 2; i++) {
    await start()
    const owner = profile(await connect('A'))
    assert.equal(owner.claims.length, 0)
    assert.equal(owner.luck.raids[0].net, -323200)
    assert(owner.luck.raids[0].compensated)
    assert.equal(owner.luck.boostRaids, 3)
    await stop()
  }
  console.log('PASS recovered singles + merged stack: profit 0, ranked 0, base XP 150, task unchanged, A net -323200 and 3 boosts')
}

async function squadSettlement (donor, receiver, together) {
  prepare(donor, receiver)
  seed(donor, p => {
    p.money = 150000
    p.loadout = { 39: { id: 'helmet_6', amount: 1, uid: 'original', dura: 60 }, 3: { id: 'gold_bar', amount: 1 } }
    p.luck = {}
  })
  seed(receiver, p => { p.luck = {} })
  await start()
  const [a, b, c] = await Promise.all(['A', 'B', 'C'].map(connect))
  if (together) {
    a.chat('/party invite ' + b.username)
    await message(a, '已发出邀请')
    b.chat('/party accept')
    await message(b, '已加入小队')
    await Promise.all([deploy(a, 'jackpot'), message(b, '· jackpot · 小队'), deploy(c, 'jackpot')])
  } else {
    await Promise.all([a, b, c].map(bot => deploy(bot, 'jackpot')))
  }
  assert.equal(new Set([a, b, c].map(bot => profile(bot).activeRaid)).size, 1)
  const vault = e => Math.abs(e.position.x - 104.5) < 0.1
  const page = await openBody(a, vault)
  assert.equal(page.items[0].componentMap.get('item_model').data, 'craftov:gold_bar')
  const fresh = page.items[0].count
  await leave(a)
  const first = profile(a).luck
  assert.equal(first.raids[0].net, -103200)
  assert(first.raids[0].pending.wageDue)
  assert.equal(first.quota, 0)
  a.quit()
  await wait(() => !online.has(a), 'owner offline')
  await openBody(b, e => !vault(e))
  await takeSlot(b, 0)
  await takeSlot(b, 0)
  await extract(b)
  const net = together ? -35200 : -323200
  const owner = profile(a)
  assert.equal(owner.claims.length, 0)
  assert.equal(owner.luck.raids[0].net, net)
  assert.equal(owner.luck.quota, 0, 'the final raid member has not exited yet')
  assert.equal(profile(b).luck.raids[0].net, together ? 0 : 288000)
  assert.equal(profile(b).reports[0].profit, 0)
  assert.equal(profile(b).loadout[39].uid, 'original')
  await openBody(c, vault)
  await takeSlot(c, 0)
  await extract(c)
  assert.equal(profile(c).reports[0].profit, 68000 * fresh, 'second extraction must not reuse the spent unit')
  await wait(() => !profile(a).luck.raids[0].pending, 'final net and wages')
  const wage = Math.round(1000 * (1 + 0.4 * Math.min(1, Math.log2((50000 - net) / 50000) / 2)))
  assert.equal(profile(a).luck.quota, wage)
  assert.equal(profile(a).luck.boostRaids, together ? 0 : 3)
  await stop(true)
  for (let i = 0; i < 2; i++) {
    await start()
    const saved = profile(await connect('A'))
    assert.equal(saved.luck.quota, wage)
    assert.equal(saved.luck.raids[0].net, net)
    assert.equal(saved.luck.boostRaids, together ? 0 : 3)
    await stop()
  }
  console.log('PASS', together ? 'squad' : 'enemy', 'offline owner, second stack and two restarts', { net, wage, fresh })
}

async function consumedStack (donor, receiver, initial) {
  prepare(donor, receiver)
  seed(donor, p => {
    p.autoInsure = false
    p.loadout = { 3: { id: 'painkiller', amount: initial }, 4: { id: 'screws', amount: 1 } }
    p.luck = {}
  })
  seed(receiver, p => { p.luck = {} })
  await start()
  const [a, b] = await Promise.all(['A', 'B'].map(connect))
  a.chat('/party invite ' + b.username)
  await message(a, '已发出邀请')
  b.chat('/party accept')
  await message(b, '已加入小队')
  await Promise.all([deploy(a, 'jackpot'), message(b, '· jackpot · 小队')])
  assert.equal(profile(a).activeRaid, profile(b).activeRaid)
  a.setQuickBarSlot(3)
  await sleep(180)
  a.activateItem()
  await message(a, '已使用止痛药')
  a.deactivateItem()
  await leave(a)
  const vault = e => Math.abs(e.position.x - 104.5) < 0.1
  const model = i => i.componentMap.get('item_model').data
  const body = await openBody(b, e => !vault(e))
  assert.equal(body.items.filter(i => model(i) === 'craftov:painkiller').reduce((n, i) => n + i.count, 0), initial - 1)
  if (initial > 1) await takeSlot(b, body.items.findIndex(i => model(i) === 'craftov:painkiller'))
  await closeMenu(b)
  const found = await openBody(b, vault)
  assert.deepEqual(found.items.map(model), ['craftov:painkiller'])
  await takeSlot(b, 0)
  await extract(b)
  await wait(() => !profile(a).luck.raids[0].pending, 'owner net after close')
  const saved = profile(b)
  assert.equal(saved.reports[0].profit, 4500)
  assert.equal(saved.luck.raids[0].net, 4500)
  assert.equal(profile(a).luck.raids[0].net, -4800)
  assert.equal(Object.values(saved.loadout).filter(i => i.id === 'painkiller').reduce((n, i) => n + i.amount, 0), initial)
  console.log('PASS consumed stack, A net -4800, B independent find +4500', { initial, dropped: initial - 1 })
  await stop()
}

async function exercise () {
  fixtures()
  await start()
  const [a, b] = await Promise.all(['A', 'B'].map(connect))
  await stop()
  if (packTest) {
    await privateCollision(a, b)
    await combinedPackLoss(a, b)
    for (const crash of [false, true]) {
      prepare(a, b)
      seed(b, p => { p.mail = [] })
      await playerTest(crash)
    }
    assert.deepEqual(listener(), [])
    return
  }
  if (consumedTest) {
    await consumedStack(a, b, 1)
    await consumedStack(a, b, 2)
    return
  }
  if (squadTest) {
    await squadSettlement(a, b, true)
    await squadSettlement(a, b, false)
    return
  }
  await foreignGear(a, b)
  await retainedPayout(a, b, false)
  await retainedPayout(a, b, true)
  if (process.argv.includes('--ownership')) return
  await guardTest()
  prepare(a, b)
  await samplesAndDisconnect()
  prepare(a, b)
  await simultaneous()
  prepare(a, b)
  await playerTest(false)
  prepare(a, b)
  seed(b, p => { p.mail = [] })
  await playerTest(true)
  prepare(a, b)
  await failedRecovery()
}

for (const sig of ['SIGINT', 'SIGTERM']) process.on(sig, () => { interrupted = Error(sig) })
exercise().catch(error => {
  console.error(error, run?.log)
  for (const bot of online) console.error(bot.username, bot.entity?.position, bot.lines.slice(-5))
  process.exitCode = 1
}).finally(async () => {
  for (const bot of online) bot.quit()
  if (run && !run.closed && run.child.pid) {
    run.child.stdin.write('stop\n')
    for (let i = 0; i < 200 && !run.closed; i++) await sleep(100)
    if (!run.closed) run.child.kill('SIGKILL')
  }
  if (cwd && (!run || run.closed)) fs.rmSync(cwd, { recursive: true, force: true })
})
