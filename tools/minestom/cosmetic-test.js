// node tools/minestom/cosmetic-test.js after installDist and export_maps.py. Only the spawned host is used.
const assert = require('node:assert/strict')
const { spawn, execFileSync } = require('node:child_process')
const { randomBytes } = require('node:crypto')
const fs = require('node:fs')
const { createRequire } = require('node:module')
const path = require('node:path')
const { setTimeout: sleep } = require('node:timers/promises')

const root = path.resolve(__dirname, '../..')
const fromBot = createRequire(path.join(root, 'tools/bot/package.json'))
const mineflayer = fromBot('mineflayer')
const { nameToMcOfflineUUID } = fromBot('minecraft-protocol/src/datatypes/uuid')
const lib = path.join(root, 'platform/minestom/build/install/craftov/lib/*')
const port = 26242
const prefix = 'look' + randomBytes(4).toString('hex')
const clients = new Set()
const nbt = fromBot('prismarine-nbt')
let cwd, server, interrupted

async function wait (check, what, timeout = 16000) {
  const until = Date.now() + timeout
  while (true) {
    if (interrupted) throw interrupted
    if (server.error) throw server.error
    if (!server.stopping && server.closed) throw Error('unexpected server exit')
    const value = check()
    if (value) return value
    if (Date.now() > until) throw Error(`timeout: ${what}`)
    await sleep(35)
  }
}

async function start (shop = false) {
  assert(!server || server.closed)
  const cp = shop ? path.join(cwd, 'shop') + path.delimiter + lib : lib
  const child = spawn('java', ['-Djava.awt.headless=true', '-cp', cp, 'net.infnetwork.snowball.craftov.minestom.Server'], { cwd, env: {
    PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME, LANG: 'en_US.UTF-8', HOME: cwd, TMPDIR: cwd,
    CRAFTOV_AUTH: 'local', CRAFTOV_PORT: String(port), CRAFTOV_WAIT_SECONDS: '2', CRAFTOV_RECONNECT_SECONDS: '5',
    TZ: 'UTC', JAVA_OPTS: '-Djava.awt.headless=true -Duser.timezone=UTC', CRAFTOV_CONTENT: path.join(root, 'build/world-content')
  } })
  const run = { child, log: '', stdout: '' }
  server = run
  child.once('close', () => { run.closed = true })
  child.on('error', error => { run.error = error })
  child.stdin.on('error', error => { run.error = error })
  for (const stream of [child.stdout, child.stderr]) {
    stream.setEncoding('utf8').on('data', data => {
      run.log = (run.log + data).slice(-5000)
      if (stream === child.stdout) run.stdout += data
    })
  }
  await wait(() => run.stdout.split('\n').some(line => line.startsWith('Done (') && line.includes(`127.0.0.1:${port} maps=`)), 'own server', 45000)
}

async function stop () {
  server.stopping = true
  const child = server.child
  child.stdin.write('stop\n')
  await wait(() => server.closed && !clients.size, 'shutdown', 30000)
  assert.equal(child.exitCode, 0)
}

function file (suffix) {
  return path.join(cwd, 'minestom-data/players', nameToMcOfflineUUID(prefix + suffix) + '.json')
}

async function login (suffix) {
  const username = prefix + suffix
  const bot = mineflayer.createBot({ username, host: '127.0.0.1', port, version: '1.21.11', auth: 'offline', viewDistance: 'tiny', logErrors: false })
  clients.add(bot)
  bot.lines = []
  bot.dialogs = []
  bot._client.on('show_dialog', packet => bot.dialogs.push(nbt.simplify(packet.dialog.data)))
  bot.on('messagestr', (line, type) => { if (type !== 'game_info') bot.lines.push(line) })
  bot.once('end', () => clients.delete(bot))
  bot.on('error', error => { bot.failure = error })
  bot.on('kicked', reason => { bot.failure = Error(JSON.stringify(reason)) })
  bot.expect = (text, from = 0) => wait(() => {
    if (bot.failure) throw bot.failure
    assert(clients.has(bot), `disconnected: ${username}`)
    return bot.lines.slice(from).find(line => line.includes(text))
  }, `${username} ${text}`)
  bot.ask = (cmd, text) => {
    const from = bot.lines.length
    bot.chat('/cv ' + cmd)
    return bot.expect(text, from)
  }
  bot.profile = () => JSON.parse(fs.readFileSync(file(suffix), 'utf8'))
  await bot.expect('独立测试档案')
  assert.equal(bot._client.uuid, nameToMcOfflineUUID(username))
  return bot
}

async function page (bot, command, title) {
  const index = bot.dialogs.length
  bot.chat(command)
  await wait(() => bot.dialogs.length > index && !bot.dialogs.at(-1).title.text.startsWith('新手指引'), `${command} opens ${title}`)
  const dialog = bot.dialogs.at(-1)
  assert(dialog.title.text.includes(title), JSON.stringify(dialog.title))
  return dialog
}

function button (dialog, label) {
  const click = dialog.actions?.find(a => a.label === label)?.action.command
  assert(click, `Missing ${label}: ${JSON.stringify(dialog.actions)}`)
  return click
}

async function twice (bot, token, reply) {
  const index = bot.lines.length
  bot.chat(token)
  bot.chat(token)
  await bot.expect(reply, index)
  bot.chat(token)
  await bot.ask('status', '大厅')
  assert.equal(bot.lines.slice(index).filter(line => line.includes(reply)).length, 1)
}

const fixed = bot => bot.inventory.slots[38]?.componentMap.get('item_model')?.data
const model = (bot, id) => wait(() => fixed(bot) === 'craftov:' + id, `fixed slot ${id}`)

function seed (suffix, fields) {
  fs.writeFileSync(file(suffix), JSON.stringify({ name: prefix + suffix, uuid: nameToMcOfflineUUID(prefix + suffix),
    receivedStarter: true, tutorialDone: true, briefed: true, level: 8, points: 1000, money: 31000000,
    futureData: { untouched: true }, ...fields }), { flag: 'wx' })
}

async function run () {
  assert(fs.statSync(path.join(root, '.git')).isFile())
  fs.accessSync(path.join(root, 'build/world-content/maps/proving.yml'))
  cwd = fs.mkdtempSync(path.join(root, 'build/cosmetic-'))
  fs.mkdirSync(path.join(cwd, 'minestom-data/players'), { recursive: true })
  seed('f', {})
  seed('a', { loadout: { 3: { id: 'bandage', amount: 2, future: 'kept' } },
    presets: [{ name: '旧档', slots: { 2: 'knife_machete', 4: 'bandage' }, amounts: { 2: 1, 4: 2 }, extension: 7 }] })
  seed('b', { loadout: { 2: { id: 'knife_tactical' } }, stash: [{ id: 'rig_1', contents: [{ id: 'knife_tactical' }] }] })
  await start()
  const a = await login('a')
  const b = await login('b')
  await model(b, 'knife_tactical')
  await wait(() => b.profile().mail?.some(m => m.money === 9900), 'one duplicate refund')
  assert(!b.profile().loadout['2'] && !b.profile().stash[0].contents)
  const home = await page(a, '/cv', '战术终端')
  const looks = await page(a, button(home, '外观'), '外观')
  assert(JSON.stringify(looks.body).includes('craftov:knife_skin/starter_rustport'))
  const expired = await page(a, button(looks, '锈港'), '购买')
  await sleep(5200)
  await twice(a, button(expired, '确认购买'), '确认已过期')
  assert.equal(a.profile().money, 31000000)
  const confirm = await page(a, button(await page(a, '/cv skins', '外观'), '锈港'), '购买')
  const pay = button(confirm, '确认购买')
  b.chat(pay)
  await b.ask('status', '大厅')
  assert.equal(b.profile().money, 31000000)
  await twice(a, pay, '已购买并装备')
  await model(a, 'knife_skin/starter_rustport')
  assert.equal(a.profile().money, 1000000)
  assert.equal(a.profile().points, 1000)
  const other = await page(a, '/cv skins', '外观')
  const locked = await page(a, button(other, '战术匕首'), '外观')
  const noPrice = await page(a, button(locked, '解锁外观'), '解锁')
  await twice(a, button(noPrice, '确认购买'), '暂未定价')
  assert(!a.profile().knives.includes('knife_tactical'))
  console.log('PASS original skin previews, foreign and repeated clicks, currency and legacy unlock boundaries')

  const plans = await page(a, button(await page(a, '/cv', '战术终端'), '配装方案'), '配装方案')
  await twice(a, button(plans, '空方案 2'), '已保存当前配装')
  assert.equal(a.profile().presets.length, 2)
  assert.deepEqual(a.profile().presets[0].slots, { 4: 'bandage' })
  const plan = await page(a, button(await page(a, '/cv presets', '配装方案'), '旧档'), '配装方案')
  await twice(a, button(plan, '一键配装'), '完成配装')
  assert.equal(a.profile().money, 1000000)
  assert.deepEqual(a.profile().loadout, { 4: { id: 'bandage', amount: 2, future: 'kept' } })
  assert.deepEqual(a.profile().stash, [])
  const details = await page(a, button(await page(a, '/cv preset', '配装方案'), '旧档'), '配装方案')
  await twice(a, button(details, '覆盖保存'), '已覆盖配装方案')
  assert.equal(a.profile().presets[0].extension, 7)
  const second = await page(a, button(await page(a, '/cv presets', '配装方案'), '方案 2'), '配装方案')
  await twice(a, button(second, '删除方案'), '已删除配装方案')
  assert.equal(a.profile().presets.length, 1)
  console.log('PASS preset capture, real inventory transfer, overwrite, deletion and opaque fields')
  const fault = await login('f')
  await twice(fault, button(await page(fault, '/cv presets', '配装方案'), '空方案 1'), '已保存当前配装')
  const payPage = await page(fault, button(await page(fault, '/cv skins', '外观'), '雪线'), '购买')
  const original = fs.readFileSync(file('f'))
  const journal = file('f') + '.unsaved'
  fs.writeFileSync(journal, 'test failure', { flag: 'wx' })
  fault.chat(button(payPage, '确认购买'))
  await wait(() => !clients.has(fault), 'failed purchase disconnected')
  assert.match(fault.failure?.message, /档案读写失败/)
  assert(!fault.lines.some(line => line.includes('已购买并装备')))
  assert.deepEqual(fs.readFileSync(file('f')), original)
  fs.unlinkSync(journal)
  console.log('PASS expired confirmation and interrupted purchase without debit or grant')
  await a.ask('range', '已进入个人靶场')
  await model(a, 'knife_skin/starter_rustport')
  await a.ask('skins', '练习期间不可用')
  await a.ask('leave', '原配装已恢复')
  await a.ask('queue proving', '已加入匹配')
  await a.ask('skins', '大厅未排队')
  await a.expect('行动 #')
  await a.ask('presets', '大厅未排队')
  await model(a, 'knife_skin/starter_rustport')
  await a.ask('leave', '已放弃本次行动')
  await model(a, 'knife_skin/starter_rustport')
  await stop()
  execFileSync('python3', ['-B', '-c', `
from pathlib import Path
import sys,yaml
out = Path('shop/content'); out.mkdir(parents=True)
config = yaml.safe_load((Path(sys.argv[1])/'src/main/resources/config.yml').read_text())
config['skins']['shop-open'] = True
config['skins']['prices'] = {'tactical_gobi': 600}
config['knives']['point-prices'] = {'knife_tactical': 300}
(out/'config.yml').write_text(yaml.safe_dump(config,allow_unicode=True))`, root], { cwd })
  await start(true)
  const x = await login('a')
  await model(x, 'knife_skin/starter_rustport')
  const form = await page(x, button(await page(x, '/cv skins', '外观'), '战术匕首'), '外观')
  const unlock = await page(x, button(form, '解锁外观'), '解锁')
  await twice(x, button(unlock, '确认购买'), '已解锁外观')
  const choose = await page(x, button(await page(x, '/cv skins', '外观'), '战术匕首'), '外观')
  await twice(x, button(choose, '使用此外观'), '已切换外观')
  await twice(x, button(await page(x, '/cv skins', '外观'), '戈壁'), '已购买并装备')
  await model(x, 'knife_skin/tactical_gobi')
  assert.equal(x.profile().points, 100)
  assert.equal(x.profile().money, 1000000)
  assert.equal(x.profile().knifeSkins.knife_starter, 'starter_rustport')
  assert.deepEqual(x.profile().futureData, { untouched: true })
  const y = await login('b')
  assert.equal(y.profile().mail.filter(m => m.money === 9900).length, 1)
  await stop()
  await start()
  const back = await login('a')
  await model(back, 'knife_skin/tactical_gobi')
  assert.equal(back.profile().points, 100)
  assert.equal(back.profile().presets.length, 1)
  await stop()
  console.log('PASS queue and raid lock, loss, restart, configured points shop, per-form looks and one refund')
}
for (const signal of ['SIGINT', 'SIGTERM']) process.on(signal, () => { interrupted = Error(signal) })
run().catch(error => {
  process.exitCode = 1
  console.error(error, [...clients].map(bot => bot.lines.slice(-7)), server?.log)
}).finally(async () => {
  for (const bot of clients) bot.quit()
  if (server && !server.closed) {
    const child = server.child
    if (child.pid && child.exitCode == null && child.signalCode == null) child.kill('SIGKILL')
    await new Promise(resolve => child.once('close', resolve))
  }
  if (cwd) fs.rmSync(cwd, { recursive: true, force: true })
})
