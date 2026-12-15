// After :platform:minestom:installDist, use the worktree's own exported terrain and throwaway accounts.
const lootWindow = require('./loot-window')
const assert = require('node:assert/strict')
const { spawn, execFileSync } = require('node:child_process')
const { randomBytes } = require('node:crypto')
const fs = require('node:fs')
const { createRequire } = require('node:module')
const path = require('node:path')
const { setTimeout: sleep } = require('node:timers/promises')
const root = path.resolve(__dirname, '../..')
const lib = path.join(root, 'platform/minestom/build/install/craftov/lib')
const mineflayer = createRequire(path.join(root, 'tools/bot/package.json'))('mineflayer')
const progressive = process.argv.includes('--progressive')
const port = progressive ? 26300 : Number(process.env.PORT || 26213)
const modelPack = require('./model-pack')(port)
assert([26213, 26223, 26243, 26300].includes(port))
const tag = 'Luck' + randomBytes(4).toString('hex')
const online = new Set()
const opened = new WeakSet()
let cwd, run, interrupted

function fixtures () {
  assert(fs.statSync(path.join(root, '.git')).isFile(), 'Use a linked worktree')
  fs.accessSync(path.join(lib, 'minestom.jar'))
  cwd = fs.mkdtempSync(path.join(root, 'build/luck-'))
  // Use a normal and a test map with exactly the same geometry. Only the last test uses the
  // fast config. None of the original item definitions, weights or base rolls are changed.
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
base['spawns'] = [dict(group=i,x=106.5,y=65,z=13.5) for i in [1,2]]
base['containers'] = [dict(type='vault',x=104.5,y=65,z=13.5),dict(type='safe',x=108.5,y=65,z=13.5)]
for name in ('normal','sandbox'):
    base.update(id=name,test=name=='sandbox')
    (out/'maps'/(name+'.yml')).write_text(yaml.safe_dump(base,allow_unicode=True))
fast = Path('fast/content')
fast.mkdir(parents=True)
config = yaml.safe_load((root/'src/main/resources/config.yml').read_text())
luck=config['luck']
luck['qualify']={'min-seconds':0,'min-searches':1}
luck['quota'].update({'per-minute':0,'chance':1.0})
luck['compensation']['multiplier']={'RED':1000,'GOLD':1000}
if sys.argv[2] == 'progressive':
    # Four equal, timed finds make every removal and reveal observable without a lucky roll.
    loot = yaml.safe_load((root/'src/main/resources/loot.yml').read_text())
    loot['containers']['vault'].update(items=[4,4], categories={'COLLECTIBLE':1}, rarity={'PURPLE':1})
    loot['jackpots'] = {}
    (fast/'loot.yml').write_text(yaml.safe_dump(loot,allow_unicode=True))
    config['search']['seconds']['PURPLE'] = 1.5
(fast/'config.yml').write_text(yaml.safe_dump(config,allow_unicode=True))
`, root, progressive ? 'progressive' : 'normal'], { cwd })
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

async function start (fast = false) {
  assert(!run || run.closed)
  const cp = (fast ? path.join(cwd, 'fast') + path.delimiter : '') + path.join(lib, '*')
  const child = spawn('java', ['-Djava.awt.headless=true', '-cp', cp, 'net.infnetwork.snowball.craftov.minestom.Server'], {
    cwd, env: { PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, HOME: cwd, TMPDIR: cwd, LANG: 'en_US.UTF-8',
      ...modelPack.env,
      CRAFTOV_AUTH: 'local', CRAFTOV_PORT: String(port), CRAFTOV_MAX_SQUADS: '2', CRAFTOV_WAIT_SECONDS: '2',
      CRAFTOV_RECONNECT_SECONDS: '20' }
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
  const bot = mineflayer.createBot({ host: '127.0.0.1', port, username: tag + suffix, auth: 'offline',
    version: '1.21.11', viewDistance: 'tiny', logErrors: false })
  const modelsReady = modelPack.attach(bot)
  online.add(bot)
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
async function startSearch (bot) {
  const hit = await wait(() => Object.values(bot.entities).find(e => e.name === 'interaction' &&
    Math.hypot(e.position.x - 104.5, e.position.y - 65, e.position.z - 13.5) < 0.1), 'vault')
  await bot.activateEntityAt(hit, hit.position.offset(0, .25, 0))
}
async function search (bot) {
  const previous = bot.currentWindow
  await startSearch(bot)
  const page = await wait(() => bot.currentWindow !== previous && opened.has(bot.currentWindow) && lootWindow.revealed(bot.currentWindow), 'vault menu')
  return lootWindow.stacks(page).map(item => [item.componentMap.get('item_model').data, item.count])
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
async function extract (bot) {
  await closeMenu(bot)
  const { x, z } = bot.entity.position
  await bot.look(Math.atan2(x - 106.5, z - 8.5), 0, true)
  bot.setControlState('forward', true)
  try {
    await wait(() => Math.hypot(bot.entity.position.x - 106.5, bot.entity.position.z - 8.5) < 1.2, 'enter extract')
  } finally { bot.clearControlStates() }
  await message(bot, '撤离成功')
}

async function progressiveLoot () {
  fixtures()
  await start(true)
  const a = await connect('A')
  const b = await connect('B')
  const [first, second] = await Promise.all([deploy(a, 'sandbox'), deploy(b, 'sandbox')])
  assert.equal(first, second)
  const model = item => item?.componentMap.get('item_model')?.data
  const found = 'craftov:urine_purifier'
  const active = 'craftov:ui/search_active'
  const hidden = 'craftov:ui/search_hidden'
  const all = 'craftov:ui/info_take_all'
  const window = bot => opened.has(bot.currentWindow) && bot.currentWindow
  const cells = page => page.slots.slice(0, page.inventoryStart).map(model)
  const open = async bot => {
    await startSearch(bot)
    return wait(() => window(bot), 'search window')
  }
  const scanning = await open(a)
  assert.deepEqual(cells(scanning).slice(0, 4), [active, hidden, hidden, hidden])
  assert.equal(lootWindow.stacks(scanning).length, 0)
  await closeMenu(a)
  await sleep(1700)
  const initial = await open(a)
  assert.deepEqual(cells(initial).slice(0, 4), [active, hidden, hidden, hidden])
  await wait(() => window(a) === initial && cells(initial)[0] === found, 'first visible stack')
  assert.deepEqual(cells(initial).slice(0, 4), [found, active, hidden, hidden])
  assert.equal(cells(initial).filter(id => id === found).length, 1)
  await a.clickWindow(2, 0, 0)
  await sleep(200)
  assert(!a.lines.some(line => line.includes('已放入行动背包')))
  await closeMenu(a)
  await sleep(1700)
  const reopened = await open(a)
  assert.deepEqual(cells(reopened).slice(0, 4), [found, active, hidden, hidden])
  const other = await open(b)
  assert.deepEqual(cells(reopened), cells(other))
  console.log('PASS only the first item is visible, hidden clicks do nothing, search pauses and resumes')
  await a.clickWindow(0, 0, 0)
  await message(a, '已放入行动背包')
  await wait(() => window(b) && cells(window(b))[0] === active, 'shared search refreshed')
  assert.equal(lootWindow.stacks(window(b)).length, 0)
  assert.equal(lootWindow.stacks(window(a)).length, 0)
  await wait(() => window(b) && lootWindow.stacks(window(b)).length === 1, 'next reveal')
  const next = window(b)
  const button = cells(next).indexOf(all)
  assert(button > 0)
  await b.clickWindow(button, 0, 0)
  await message(b, '已放入行动背包')
  await wait(() => window(a) && cells(window(a))[0] === active, 'batch leaves the hidden items')
  assert.equal(lootWindow.stacks(window(a)).length, 0)
  console.log('PASS early single and batch pickup expose no hidden stacks to either player')
  const final = await wait(() => lootWindow.revealed(window(a)), 'finished roll')
  assert.deepEqual(lootWindow.stacks(final).map(model), [found, found])
  await a.clickWindow(cells(final).indexOf(all), 0, 0)
  await message(a, '箱子已空')
  await wait(() => !b.currentWindow, 'the other viewer closes when the crate is emptied')
  await message(b, '箱子已空')
  await Promise.all([extract(a), extract(b)])
  const count = bot => Object.values(profile(bot).loadout).filter(item => item.id === 'urine_purifier').length
  assert.equal(count(a), 3)
  assert.equal(count(b), 1)
  await stop()
  assert.equal(count(a) + count(b), 4)
  console.log('PASS two extractions carry exactly four original items after all reveals and shutdown')
}

async function exercise () {
  fixtures()
  await start()
  let [a, b, insured] = await Promise.all(['A', 'B', 'C'].map(connect))
  await stop()
  for (const bot of [a, b]) seed(bot, p => {
    p.tasks = ['SEARCH', 'PLAYER_KILL', 'AI_KILL'].map(kind => ({ kind, target: 8, progress: 0 }))
  })
  seed(a, p => {
    p.luck.jackpots.master_chip = 1000
    p.luck.future = { test: [null, 7] }
  })
  seed(b, p => { p.loadout[18] = { id: 'lion_statue', amount: 1, uid: 'brought-in' } })
  await start()
  ;[a, b] = await Promise.all(['A', 'B'].map(connect))
  const [raid, same] = await Promise.all([deploy(a), deploy(b)])
  assert(raid && raid === same)
  const first = await search(a)
  const ordinary = await search(b)
  assert.deepEqual(first.slice(0, -1), ordinary)
  assert.deepEqual(first.at(-1), ['craftov:master_chip', 1])
  await closeMenu(a)
  a.quit()
  await wait(() => !online.has(a), 'disconnect')
  await sleep(400)
  a = await connect('A')
  await message(a, '· normal · 小队')
  assert.equal(profile(a).activeRaid, raid)
  assert.deepEqual(await search(a), first)
  await a.clickWindow(first.length - 1, 0, 0)
  await message(a, '已放入行动背包')
  await sleep(200)
  await closeMenu(a)
  assert.deepEqual(await search(a), ordinary)
  await Promise.all([extract(a), leave(b)])
  const kept = profile(a), lost = profile(b)
  assert.equal(kept.tasks[0].progress, 1, 'one task credit across reopen, transfer and reconnect')
  assert.equal(lost.tasks[0].progress, 0, 'only the first searcher earns task credit')
  const award = Object.values(kept.loadout).filter(item => item.id === 'master_chip')
  assert.equal(award.length, 1)
  assert(award[0].uid)
  assert.equal(kept.stats.extracts, 1)
  assert.equal(kept.reports.length, 1)
  assert.equal(kept.reports[0].profit, 1800000)
  assert.equal(kept.reports[0].rankDelta, 0)
  assert.equal(kept.stats.extracted_value, kept.reports[0].profit)
  assert.equal(kept.luck.quota, 0)
  assert.equal(kept.luck.jackpots.master_chip, 0)
  assert.deepEqual(kept.luck.future, { test: [null, 7] })
  assert.equal(kept.luck.raids.length, 1)
  assert.equal(kept.luck.raids[0].net, 1800000)
  assert.equal(kept.luck.raids[0].red, true)
  assert.equal(lost.luck.boostRaids, 3)
  assert.equal(lost.luck.raids[0].compensated, true)
  console.log('PASS unchanged shared roll, private jackpot, reconnect, extraction and independent loss compensation')
  await stop()

  seed(a, p => { p.luck.jackpots.master_chip = 1000 })
  // Default insurance RNG, real rates. Credit exactly the accepted returns, never the old claim.
  const prices = { rig_1: 2000, armor_5: 130000, helmet_6: 220000 }
  const premium = 2000 * .08 + 130000 * .12 + 220000 * .16
  seed(insured, p => {
    p.level = 3
    p.xp = Math.round(800 * 3 ** 1.25) - 1
    p.loadout = { 37: { id: 'rig_1', amount: 1 }, 38: { id: 'armor_5', amount: 1 }, 39: { id: 'helmet_6', amount: 1 } }
    p.claims = [{ item: { id: 'armor_6', amount: 1 }, readyAt: Date.now() + 86400000 }]
  })
  await start()
  ;[a, insured] = await Promise.all(['A', 'C'].map(connect))
  insured.chat('/cv insurance on')
  await message(insured, '自动投保已开启')
  const [current, joined] = await Promise.all([deploy(a), deploy(insured, 'normal', true)])
  assert.equal(joined, current)
  assert.equal(profile(insured).deployment.premium, premium)
  await search(a)
  // Two commands can arrive before the first settlement reaches disk.
  insured.chat('/cv leave confirm')
  insured.chat('/cv leave confirm')
  await message(insured, '行动结算')
  const settled = profile(insured)
  assert.equal(settled.money, 150000 - premium + 20000)
  assert.equal(settled.reports.length, 1)
  assert.equal(settled.reports[0].levelReward, 20000)
  assert.equal(settled.reports[0].lostValue, 352000)
  assert.equal(settled.reports[0].rankDelta, -19)
  assert.equal(settled.rankPoints, 981)
  assert.equal(settled.level, 4)
  assert.equal(settled.seasonXp, 40)
  assert.equal(settled.xp, 39)
  assert.equal(settled.stats.deaths, 1)
  assert.equal(settled.stats.raids, 1)
  assert.equal(settled.claims[0].item.id, 'armor_6')
  const pending = settled.claims.slice(1)
  assert(pending.every(c => c.waitingFor === current && c.readyAt > Date.now() && prices[c.item.id]))
  assert.equal(new Set(pending.map(c => c.item.id)).size, pending.length)
  const returned = pending.reduce((sum, c) => sum + prices[c.item.id], 0)
  const net = -352000 - premium + returned
  assert.equal(settled.luck.raids.length, 1)
  assert.equal(settled.luck.raids[0].raid, current)
  assert.equal(settled.luck.raids[0].net, net)
  const earnedBoost = net <= -200000 ? 3 : 0
  assert.equal(settled.luck.boostRaids, pending.length ? 0 : earnedBoost)
  await leave(a)
  await wait(() => profile(insured).claims.every(c => !c.waitingFor), 'claim deadlines on raid close')
  // Closing retires the provisional insurance ledger. No loss or benefit should be applied twice.
  if (pending.length) {
    assert.deepEqual(settled.luck.raids[0].pending.returns, Object.fromEntries(pending.map(c => [c.item.uid, prices[c.item.id]])))
    assert(settled.luck.raids[0].open)
    delete settled.luck.raids[0].pending
    settled.luck.raids[0].open = false
    settled.luck.raids[0].compensated = earnedBoost > 0
    settled.luck.boostRaids = earnedBoost
  }
  assert.deepEqual(profile(insured).luck, settled.luck)
  assert.equal(insured.lines.filter(line => line.includes('行动结算')).length, 1)
  console.log('PASS duplicate ranked leave settles claims, personal luck, score, report and reward once', { premium, returned, net })
  assert.equal(profile(a).luck.quota, 900000)
  assert.equal(profile(a).luck.raids.length, 2)
  console.log('PASS unkept jackpot refunded exactly once')
  await stop()

  // Accelerate only the qualifying timer and the individual chance. Shared loot remains unchanged.
  await start(true)
  ;[a, b, insured] = await Promise.all(['A', 'B', 'C'].map(connect))
  for (const key of ['luck', 'reports', 'stats', 'rankPoints', 'level', 'money', 'xp', 'seasonXp']) {
    assert.deepEqual(profile(insured)[key], settled[key], `duplicate settlement on restart: ${key}`)
  }
  assert.equal(profile(insured).claims.length, settled.claims.length)
  // A fresh seat, guaranteed award and one-search qualification expose any premature ledger change.
  const cancelled = await connect('D')
  await stop()
  seed(cancelled, p => {
    p.tasks = ['SEARCH', 'PLAYER_KILL', 'AI_KILL'].map(kind => ({ kind, target: 8, progress: 0 }))
    p.luck.jackpots.master_chip = 1000
    p.luck.pity = { GOLD: 12, RED: 52 }
  })
  await start(true)
  const d = await connect('D')
  await deploy(d)
  let searching = false
  d._client.on('action_bar', packet => { if (JSON.stringify(packet.text).includes('搜索中')) searching = true })
  await startSearch(d)
  await wait(() => searching, 'visible search clock')
  let menu = false
  d._client.once('show_dialog', () => { menu = true })
  d.chat('/cv')
  await wait(() => menu, 'cancel via terminal', 3000)
  assert(!d.currentWindow)
  await leave(d)
  const interrupted = profile(d)
  assert.equal(interrupted.tasks[0].progress, 0)
  assert.deepEqual(interrupted.luck.pity, { GOLD: 12, RED: 52 })
  assert.equal(interrupted.luck.jackpots.master_chip, 1000)
  assert.equal(interrupted.luck.quota, 0)
  assert(!interrupted.luck.raids[0].qualified)
  assert(!run.log.includes('award='))
  console.log('PASS search cancelled after pre-roll, no pity, jackpot, quota, qualification or task credit')
  ;[a, b] = await Promise.all(['A', 'B'].map(connect))
  await Promise.all([deploy(a), deploy(b)])
  const paid = await search(a)
  const boost = await search(b)
  assert.deepEqual(paid.slice(0, -1), boost.slice(0, -1))
  const source = id => run.log.split('\n').find(line => line.includes('player=' + id) && line.includes('award='))
  await wait(() => source(profile(a).uuid) && source(profile(b).uuid), 'payout logs')
  assert.match(source(profile(a).uuid), /source=quota /)
  assert.match(source(profile(b).uuid), /source=boost-RED /)
  const price = Number(source(profile(a).uuid).match(/value=(\d+)/)[1])
  assert(price >= 100000 && price <= 900000)
  await closeMenu(a)
  assert.deepEqual(await search(a), paid)
  await Promise.all([extract(a), extract(b)])
  const result = profile(a).luck
  assert.equal(result.quota, 900000 - price + Math.round(price * .5) + 1380)
  assert(result.raids[0].qualified)
  assert.equal(profile(a).tasks[0].progress, 3)
  assert.equal(profile(b).tasks[0].progress, 0)
  assert.equal(profile(b).luck.quota, 1380)
  assert.equal(profile(b).luck.boostRaids, 2)
  console.log('PASS quota spend, missed reward credit, one salary per searched crate and one boost consumed')
  const untouched = profile(b).luck
  await deploy(b, 'sandbox')
  await search(b)
  await leave(b)
  assert.deepEqual(profile(b).luck, untouched)
  console.log('PASS test map leaves the personal ledger unchanged')
  await stop()

  seed(a, p => { p.luck.quota = 1200000 })
  for (const crash of [false, true]) {
    await start(true)
    a = await connect('A')
    const before = profile(a)
    await deploy(a)
    await search(a)
    await wait(() => run.log.includes('source=quota '), 'quota before interruption')
    await stop(crash)
    await start(true)
    a = await connect('A')
    const after = profile(a)
    for (const key of ['pity', 'jackpots', 'quota', 'raids', 'boostRaids', 'playedAt', 'future']) {
      assert.deepEqual(after.luck[key], before.luck[key], key)
    }
    assert(!after.luck.deployed && !after.activeRaid && !after.deployment)
    for (const key of ['reports', 'stats', 'rankPoints', 'level', 'money', 'xp', 'seasonXp']) {
      assert.deepEqual(after[key], before[key], `void raid changed ${key}`)
    }
    assert.equal(after.mail.length, before.mail.length + 1)
    await stop()
    console.log('PASS interrupted quota handout', crash ? 'SIGKILL' : 'stop')
  }
}

for (const sig of ['SIGINT', 'SIGTERM']) process.on(sig, () => { interrupted = Error(sig) })
;(progressive ? progressiveLoot() : exercise()).catch(error => {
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
