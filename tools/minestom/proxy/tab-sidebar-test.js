const { test } = require('node:test')
const assert = require('node:assert/strict')
const { spawnSync } = require('node:child_process')
const { EventEmitter } = require('node:events')
const { configure, observe } = require('./tab-sidebar')

test('the sidebar test owns both plugin versions and excludes the backend panel', () => {
  for (const args of [[], ['--mixed'], ['--scoreboard'], ['--packetevents'], ['--inf-match'], ['--probe']]) {
    const result = spawnSync(process.execPath, ['social.js', '--tab-sidebar', ...args], {
      cwd: __dirname, encoding: 'utf8', timeout: 5000,
      env: { ...process.env, CRAFTOV_STATUS_PANEL: args.length ? 'false' : 'true' }
    })
    assert.equal(result.status, 2)
    assert.match(result.stderr, /Use --tab-sidebar alone/)
    assert.equal(result.stdout, '')
  }
})

test('only the top-level scoreboard is replaced and a missing block fails closed', () => {
  const config = configure('header-footer:\n  enabled: true\nscoreboard:\n  enabled: false\n  scoreboards:\n    scoreboard:\n      title: old\nlayout:\n  enabled: false\n')
  assert.match(config, /^header-footer:\n  enabled: true\nscoreboard:\n  enabled: true/)
  assert.match(config, /layout:\n  enabled: false\n$/)
  assert.doesNotMatch(config, /title: old/)
  assert.throws(() => configure('layout:\n  enabled: false\n'), /Missing TAB/)
})

function fixture () {
  const client = new EventEmitter()
  const teamMap = { '§0§1§r': { prefix: 'Game sidebar', suffix: '' } }
  const check = observe({ _client: client, teamMap })
  const objective = (name, action, title) => client.emit('scoreboard_objective', {
    name, action, displayText: { value: { text: { value: title } } }
  })
  const select = name => client.emit('scoreboard_display_objective', { name, position: 1 })
  const score = itemName => client.emit('scoreboard_score', { scoreName: 'TAB', itemName })
  objective('TAB', 0, 'Craftov lobby')
  select('TAB')
  score('§0§1§r')
  assert.equal(check(), undefined)
  return { client, check, objective, teamMap, select, score }
}

test('switching backends requires a new title and the live team prefix', () => {
  const { check, objective, teamMap, select, score } = fixture()
  objective('TAB', 2, 'Peer lobby')
  assert.ok(check(true))
  teamMap['§0§1§r'].prefix = 'Peer sidebar'
  assert.equal(check(true), undefined)
  assert.ok(check())
  objective('TAB', 1)
  objective('TAB', 0, 'Peer lobby')
  score('§0§1§r')
  assert.ok(check(true))
  select('TAB')
  assert.equal(check(true), undefined)
  delete teamMap['§0§1§r']
  assert.ok(check(true))
})

test('orphaned scores, hidden objectives and any transient backend takeover fail', () => {
  const { client, check, objective, select, score } = fixture()
  score('other')
  assert.ok(check())
  client.emit('reset_score', { entity_name: 'other', objective_name: 'unrelated' })
  assert.ok(check())
  client.emit('reset_score', { entity_name: 'other', objective_name: null })
  assert.equal(check(), undefined)
  select('')
  assert.ok(check())
  select('TAB')
  objective('old', 0, 'Old board')
  assert.ok(check())
  objective('old', 1)
  assert.equal(check(), undefined)
  objective('craftov_status', 0, 'Other')
  objective('craftov_status', 1)
  assert.ok(check())
})

test('the score cannot carry visible stale suffixes or custom display names', () => {
  const { client, check, teamMap } = fixture()
  teamMap['§0§1§r'].suffix = 'Peer sidebar'
  assert.ok(check())
  teamMap['§0§1§r'].suffix = ''
  client.emit('scoreboard_score', { scoreName: 'TAB', itemName: '§0§1§r', display_name: { value: 'Peer' } })
  assert.ok(check())
})

test('the visible list excludes departed players and players from the peer backend', () => {
  const { unexpected } = require('./tab-sidebar')
  const a = { username: 'A', listed: true }
  const b = { username: 'B', listed: false }
  const viewer = { username: 'A', players: { A: a, B: b } }
  assert.equal(unexpected(viewer, [a]), undefined)
  assert.ok(unexpected(viewer, [a, b]))
  viewer.players.P = { username: 'P', listed: true }
  assert.ok(unexpected(viewer, [a]))
})
