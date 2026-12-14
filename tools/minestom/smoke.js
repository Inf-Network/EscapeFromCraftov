// Exercise the isolated Minestom host, never the Paper or public server.
const path = require('node:path')
const fs = require('node:fs')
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
    player.chat(cmd)
    await wait(() => player.currentWindow?.inventoryStart === 54, label)
    const title = JSON.stringify(player.currentWindow.title)
    assert(title.includes(label), title)
    player.closeWindow(player.currentWindow)
    await sleep(120)
  }
  await open(b, '商人')
  await open(b, '邮件')
  await c.ask(button(await home(c), '免费补给'), '战备值超过')
  await b.ask(button(await home(b), '排位战绩'), '账号 Lv.3')
  await b.ask(button(await home(b), '个人战报'), '暂无这场战报')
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
async function run () {
  // Both members need Lv.3. Seed only brand-new random accounts before their very first login.
  const data = path.resolve(process.env.SERVER_DIR || process.cwd(), 'minestom-data')
  assert(fs.existsSync(path.join(data, 'profiles.lock')), 'Set SERVER_DIR to this local Minestom working directory')
  for (const suffix of ['a', 'b']) {
    const name = root + suffix
    const uuid = nameToMcOfflineUUID(name)
    fs.writeFileSync(path.join(data, 'players', uuid + '.json'), JSON.stringify({ uuid, name, level: 3 }), { flag: 'wx' })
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
    await a.ask('/cv leave', '已放弃')
    for (const map of ['rustport NORMAL', 'chiyuan SECRET']) {
      if (map.startsWith('chiyuan')) await late.ask('/cv queue chiyuan NORMAL', '无效地图')
      await late.ask('/cv leave', '已放弃')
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
  for (const bot of [b, again, late]) await bot.ask('/cv leave', '已放弃')
  await sleep(1500)
  console.log('PASS vanilla fallback and lobby return')
}
run().catch(error => { console.error(error); process.exitCode = 1 }).finally(() => clients.forEach(bot => bot.quit()))
