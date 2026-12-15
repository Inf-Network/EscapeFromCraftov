const { test } = require('node:test')
const assert = require('node:assert/strict')
const { spawnSync } = require('node:child_process')
const { configure, mismatch } = require('./tab-roles')

test('role fixtures pin their proxy inputs and cannot share a backend sidebar or other login mode', () => {
  for (const args of [['--tab-roles'], ['--tab-roles=unknown'], ['--tab-roles=legacy-game=other'],
    ['--tab-roles=legacy', '--probe'], ['--tab-roles=candidate', '--inf-match'], ['--tab-roles=candidate-game', '--tab-sidebar'],
    ['--tab-roles=legacy', '--packetevents=2.15.1'], ['--tab-roles=candidate-game']]) {
    const result = spawnSync(process.execPath, ['social.js', ...args], { cwd: __dirname, encoding: 'utf8', timeout: 5000,
      env: { ...process.env, CRAFTOV_STATUS_PANEL: args.length === 1 && args[0].endsWith('candidate-game') ? 'true' : 'false' } })
    assert.equal(result.status, 2)
    assert.match(result.stderr, /Use --tab-roles/)
    assert.equal(result.stdout, '')
  }
})

test('only the Craftov display name is exempted, teams and global-list settings stay independent', () => {
  const base = 'tablist-name-formatting:\n  enabled: false\nscoreboard-teams:\n  enabled: false\nproxy-support:\n  enabled: false\nglobal-playerlist:\n  enabled: false\n'
  const game = configure(base, true)
  assert.match(game, /tablist-name-formatting:\n  enabled: true\n  disable-condition: '%server%=craftov-test'/)
  assert.match(game, /scoreboard-teams:\n  enabled: true/)
  assert.match(game, /global-playerlist:\n  enabled: false/)
  assert.equal(game.replace("  disable-condition: '%server%=craftov-test'\n", ''), configure(base, false))
  assert.throws(() => configure(base.replace('proxy-support:', 'absent:')), /Missing TAB/)
})

test('a late name reset after a transfer fails even with the right team prefix', () => {
  const actor = { username: 'Alice', label: 'NickAlice' }
  const viewer = { username: 'Bob', players: { Alice: { displayName: '[Local] NickAlice' } }, teamMap: { Alice: { prefix: '[Team] ' } } }
  assert.equal(mismatch(viewer, [actor], true), undefined)
  viewer.players.Alice.displayName = 'Alice'
  assert.ok(mismatch(viewer, [actor], true))
  viewer.players.Alice.displayName = '[List] Alice'
  assert.ok(mismatch(viewer, [actor], true))
  assert.equal(mismatch(viewer, [actor], false), undefined)
  viewer.teamMap.Alice.prefix = ''
  assert.ok(mismatch(viewer, [actor], false))
})
