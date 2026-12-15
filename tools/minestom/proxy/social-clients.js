const assert = require('node:assert/strict')
const { randomBytes, randomUUID } = require('node:crypto')
const { setTimeout: sleep } = require('node:timers/promises')
const fromBot = require('node:module').createRequire(require('node:path').resolve(__dirname, '../../bot/package.json'))
const mineflayer = fromBot('mineflayer')
const { nameToMcOfflineUUID } = fromBot('minecraft-protocol/src/datatypes/uuid')
const channels = [['ac', 'admin'], ['sc', 'staff'], ['bc', 'build']]
const token = () => 'msg' + randomBytes(5).toString('hex')

// Independently implement the small, single-frame messages used by the other backend.
function broadcasts (peer) {
  const frames = peer.read().split('\n').filter(s => s.startsWith('FRAME '))
  return frames.map(s => {
    const frame = JSON.parse(Buffer.from(s.slice(6), 'base64').toString())
    if (frame.total !== 1) return []
    const parts = JSON.parse(Buffer.from(frame.data, 'base64').toString())
    return parts[0] === 'ForwardMessage' ? parts.slice(1) : parts
  }).filter(parts => parts[0] === 'BroadcastRaw')
}
function publish (peer, who, permission, text) {
  const fields = ['BroadcastRaw', who._client.uuid, JSON.stringify({ text }), permission, 'true', '', text]
  const data = Buffer.from(JSON.stringify(fields)).toString('base64')
  const frame = JSON.stringify({ uid: randomUUID(), index: 1, total: 1, data })
  peer.child.stdin.write(Buffer.from(frame).toString('base64') + '\n')
}

module.exports = async ({ gateway, game, peer, withMeta, host, port, wait, tabProfile, sidebar, roles, gameLabels }) => {
  const prefix = 'so' + randomBytes(3).toString('hex')
  const clients = new Set()
  let failure
  const check = (fn, what, timeout) => wait(() => {
    if (failure) throw failure
    return fn()
  }, what, timeout)
  const lp = command => gateway.child.stdin.write(`lpv ${command}\n`)
  async function login (suffix) {
    const username = prefix + suffix
    const remote = suffix === 'P'
    const bot = mineflayer.createBot({ host, port: port.proxy, ...(remote ? { fakeHost: 'peer.test' } : {}),
      username, auth: 'offline', version: '1.21.11', viewDistance: 'tiny', logErrors: false })
    if (sidebar) bot.panel = require('./tab-sidebar').observe(bot)
    clients.add(bot)
    bot.lines = []
    bot.label = (withMeta && !remote ? 'Nick' : '') + username
    bot.on('messagestr', (text, type) => { if (type !== 'game_info') bot.lines.push(text) })
    bot.on('error', error => { if (!bot.closing) failure ??= error })
    bot.on('kicked', reason => { if (!bot.closing) failure ??= Error(`${username} kicked ${JSON.stringify(reason)}`) })
    bot.once('end', () => {
      if (!bot.closing) failure ??= Error(`${username} disconnected`)
      clients.delete(bot)
    })
    bot.ask = (cmd, part) => {
      const from = bot.lines.length
      bot.chat(cmd)
      return check(() => bot.lines.slice(from).find(s => s.includes(part)), `${username} ${cmd} -> ${part}`)
    }
    await check(() => bot.lines.some(s => s.includes(remote ? 'SOCIAL-PEER' : '独立测试档案')), 'login ' + username)
    const expectedHeader = tabProfile && !remote ? 'SOCIAL-TAB Craftov' : 'SOCIAL-TAB'
    await check(() => bot.tablist.header?.toString().trim() === expectedHeader, `real TAB header for ${username}`)
    if (sidebar) await panel(bot, remote)
    assert.equal(bot._client.uuid, nameToMcOfflineUUID(username))
    return bot
  }
  async function panel (bot, remote) {
    try { await check(() => !bot.panel(remote), 'TAB sidebar', 4500) } catch (error) {
      throw Error(`${error.message} ${bot.panel(remote)}`)
    }
  }
  async function logout (bot) {
    bot.closing = true
    bot.quit()
    await check(() => !clients.has(bot), `logout ${bot.username}`)
  }
  async function tabs (groups, lobby) {
    const roster = [...groups.flat(), ...lobby]
    function mismatch () {
      for (const viewer of roster) {
        const allowed = groups.find(team => team.includes(viewer)) || roster
        if (sidebar || roles) {
          const mismatch = require('./tab-sidebar').unexpected(viewer, allowed) || (roles && require('./tab-roles').mismatch(viewer, allowed, gameLabels))
          if (mismatch) return mismatch
        }
        for (const subject of roster) {
          const value = viewer.players[subject.username]?.listed
          if (value == null || !!value !== allowed.includes(subject)) {
            return `${viewer.username} sees ${subject.username} listed=${value}, expected ${allowed.includes(subject)}`
          }
        }
      }
    }
    try { await check(() => !mismatch(), 'TAB list', 4500) } catch (e) { throw Error(mismatch() || e.message) }
    await sleep(1200)
    assert.equal(mismatch(), undefined, 'TAB overwrote squad visibility')
    if (sidebar) for (const viewer of roster) assert.equal(viewer.panel(), undefined, 'TAB sidebar changed')
    for (const viewer of roster) assert(viewer.tablist.header.toString().includes('SOCIAL-TAB'))
  }
  async function recipients (text, expected, channel) {
    const count = bot => bot.lines.filter(line => line.includes(text))
    await check(() => expected.every(bot => count(bot).length > 0), `delivery ${text} to ${expected.map(b => b.username)}`, 5000)
    await sleep(350)
    for (const bot of clients) {
      const hits = count(bot)
      assert.equal(hits.length, +expected.includes(bot), `unexpected delivery count ${bot.username} ${text}: ${JSON.stringify(hits)}`)
      if (channel && hits.length) assert(hits[0].includes(channel), hits[0])
    }
  }
  async function local (sender, expected, channel) {
    const text = token()
    sender.chat(text)
    await recipients(text, expected, channel)
    assert(!broadcasts(peer).some(fields => fields.join(' ').includes(text)), 'local message went to peer')
  }
  async function cross (sender, cmd, permission, expected) {
    const text = token()
    sender.chat(cmd ? `/${cmd} ${text}` : text)
    await recipients(text, expected)
    const sent = broadcasts(peer).filter(fields => fields.join(' ').includes(text))
    assert.equal(sent.length, 1, 'expected exactly one remote broadcast')
    assert.equal(sent[0][1], sender._client.uuid)
    assert.equal(sent[0][3], 'trchat.' + permission)
    assert(sent[0][2].includes(sender.label))
  }
  try {
    for (const [, permission] of channels) lp(`group default permission set trchat.${permission} true`)
    lp('group default meta setprefix 10 [Local]')
    await check(() => gateway.read().includes('[Local]') && channels.every(([, key]) => gateway.read().includes('trchat.' + key)), 'local LuckPerms grants')
    for (const [, permission] of channels) lp(`user ${nameToMcOfflineUUID(prefix + 'E')} permission set trchat.${permission} false`)
    await check(() => channels.every(([, key]) => gateway.read().includes(`trchat.${key} to false`)), 'isolated negative grants')
    const remote = await login('P')
    const a = await login('A')
    const b = await login('B')
    await check(() => a.lines.some(line => line.includes('[+]') && line.includes('[Local]') && line.includes(b.label)), 'lobby presence')
    await local(a, [a, b], '[大厅]')
    for (const [cmd, permission] of channels) {
      await cross(a, cmd, permission, [a, b])
      const text = token()
      publish(peer, remote, 'trchat.' + permission, text)
      await recipients(text, [a, b])
      console.log('PASS real TrChat /' + cmd + ' both directions')
    }
    await a.ask('/sc', '已切换到')
    await cross(a, '', 'staff', [a, b])
    await a.ask('/nc', '已切回本地')
    await local(a, [a, b], '[大厅]')
    const c = await login('C')
    const d = await login('D')
    await tabs([], [a, b, c, d])
    await a.ask(`/party invite ${b.username}`, '已发出邀请')
    await b.ask('/party accept', '已加入小队')
    await a.ask('/ac', '已切换到')
    await Promise.all([a, c].map(bot => bot.ask('/cv queue proving NORMAL', '已加入匹配')))
    const seat = async bot => {
      const line = await check(() => bot.lines.find(s => /行动 #\d+ .*小队 \d+/.test(s)), 'arrive in raid')
      return line.match(/行动 #(\d+) .*小队 (\d+)/).slice(1)
    }
    const first = await seat(a)
    assert.deepEqual(await seat(b), first)
    const enemy = await seat(c)
    assert.equal(enemy[0], first[0])
    assert.notEqual(enemy[1], first[1])
    await tabs([[a, b], [c]], [d])
    await local(a, [a, b], '[小队]')
    await local(c, [c], '[小队]')
    await local(d, [d], '[大厅]')
    await a.ask('/ac ' + token(), '行动中只能使用小队聊天')
    await cross(d, 'sc', 'staff', [d])
    const inbound = token()
    publish(peer, remote, 'trchat.admin', inbound)
    await recipients(inbound, [d])
    console.log('PASS lobby, party and opposing squad, both network directions, real TAB header and listed flags')
    const e = await login('E')
    const notices = (bot, sign, who) => bot.lines.filter(s => s.includes(`[${sign}]`) && s.includes(who.label)).length
    await check(() => notices(d, '+', e), 'lobby join during a raid')
    await tabs([[a, b], [c]], [d, e])
    for (const [cmd, permission] of channels) {
      const blocked = token()
      await e.ask(`/${cmd} ${blocked}`, '该频道不可用或没有权限')
      const allowed = token()
      publish(peer, remote, 'trchat.' + permission, allowed)
      await recipients(allowed, [d])
      await recipients(blocked, [])
      assert(!broadcasts(peer).some(fields => fields.join(' ').includes(blocked)))
    }
    await local(e, [d, e], '[大厅]')
    console.log('PASS LuckPerms denied all three channels in both directions, local lobby unaffected')
    const oldNotices = notices(d, '+', b)
    await logout(b)
    await check(() => !a.players[b.username], 'old player removal')
    const back = await login('B')
    assert.deepEqual(await seat(back), first)
    await tabs([[a, back], [c]], [d, e])
    assert.equal(notices(d, '+', back), oldNotices, 'raid reconnect announced in lobby')
    assert.equal(notices(d, '-', back), 0, 'raid logout announced in lobby')
    await local(back, [a, back], '[小队]')
    console.log('PASS raid reconnect retained party chat and TAB')
    await logout(e)
    await sleep(900)
    for (const bot of [a, c, back]) {
      assert.equal(notices(bot, '+', e), 0, 'join leaked into raid')
      assert.equal(notices(bot, '-', e), 0, 'quit leaked into raid')
    }
    await Promise.all([a, back, c].map(bot => bot.ask('/cv leave confirm', '已放弃')))
    await check(() => game.read().includes(`Closed raid ${first[0]}`), 'raid cleanup')
    await tabs([], [a, back, c, d])
    await local(a, [a, back, c, d], '[大厅]')
    console.log('PASS lobby restored and previous channel selection cleared')
    await logout(remote)
    const lifecycle = await check(() => peer.read().match(/PEER LOGOUT .+/)?.[0], 'peer disconnect event')
    console.log(lifecycle)
    const presence = { joins: notices(d, '+', e), quits: notices(d, '-', e), lateJoins: notices(d, '+', back) - oldNotices }
    console.log('Lobby observer', presence)
    assert.deepEqual(presence, { joins: 1, quits: 1, lateJoins: 0 }, 'lobby presence counts')
    console.log('PASS lobby-only presence')
    if (sidebar || roles) {
      if (roles) {
        const from = performance.now()
        a._client.on('player_info', packet => {
          for (const row of packet.data) {
            if (row.uuid !== d._client.uuid || !packet.action.add_player && !packet.action.update_display_name) continue
            const display = a.players[d.username]?.displayName.toString()
            const label = display === d.username ? 'login' : display === '[List] ' + d.username ? 'TAB' :
              display === '[Local] ' + d.label ? 'alias' : 'other'
            console.log('TRACE peer transfer', Math.round(performance.now() - from), packet.action.add_player ? 'add' : 'update', label)
          }
        })
      }
      const trips = roles ? 5 : 1
      for (let trip = 0; trip < trips; trip++) {
        const before = ['-', '+'].map(sign => notices(a, sign, d))
        await d.ask('/server social-peer', 'SOCIAL-PEER')
        if (sidebar) await panel(d, true)
        else await check(() => !require('./tab-roles').mismatch(d, [d]), 'peer labels')
        await tabs([], [a, back, c])
        assert.equal(require('./tab-sidebar').unexpected(d, [d]), undefined)
        if (roles) assert.equal(require('./tab-roles').mismatch(d, [d]), undefined, 'peer display changed after transfer')
        await check(() => notices(a, '-', d) > before[0], 'leaving Craftov once')
        await d.ask('/server craftov-test', '独立测试档案')
        if (sidebar) await panel(d, false)
        await tabs([], [a, back, c, d])
        await check(() => notices(a, '+', d) > before[1], 'returning to Craftov once')
        assert.deepEqual(['-', '+'].map(sign => notices(a, sign, d)), before.map(n => n + 1))
        if (roles) console.log('PASS TAB round trip', trip + 1)
      }
      if (roles) console.log(gameLabels ? 'PASS backend aliases on Craftov and TAB labels on peer' : 'PASS TAB labels replace aliases on both backends')
      console.log(roles ? 'PASS TAB team prefixes, display names and squad visibility, reconnect and ten transfers' : 'PASS proxy sidebar and Craftov listed flags in raid, after reconnect, return and two transfers')
    }
  } catch (e) {
    console.error([...clients].map(b => [b.username, b.lines.filter(s => !s.includes('\n')).slice(-3)]), 'peer broadcasts', broadcasts(peer).length)
    throw e
  } finally {
    for (const bot of clients) { bot.closing = true; bot.quit() }
  }
}
