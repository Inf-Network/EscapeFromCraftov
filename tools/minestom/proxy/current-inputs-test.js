// Exercise the release selection guard without starting a JVM or touching real plugins.
const { test } = require('node:test')
const { spawnSync } = require('node:child_process')
const assert = require('node:assert/strict')
const { binaries, verify } = require('./current-inputs')

const [velocity, ...plugins] = Object.keys(binaries)
const adapter = 'craftov-velocity.jar'
const digest = name => binaries[name]

test('require the entire eight-plugin set and explicitly opt into the optional bridge', () => {
  assert.equal(plugins.length, 8)
  assert.equal(velocity, 'velocity-4.2.1-SNAPSHOT-36.jar')
  assert(plugins.includes('UniversalAuth-1.0-SNAPSHOT-all.jar'))
  assert(plugins.includes('packetevents-velocity-2.14.0.jar'))
  assert(plugins.includes('VelocityScoreboardAPIv.2.1.1.jar'))
  verify(velocity, plugins, null, digest)
  verify(velocity, [adapter, ...plugins], adapter, digest)
  for (const invalid of [plugins.slice(1), [...plugins, plugins[0]], [...plugins, 'ViaVersion.jar'], [...plugins, adapter]]) {
    assert.throws(() => verify(velocity, invalid, null, digest))
  }
  assert.throws(() => verify(velocity, plugins, adapter, digest))
  assert.throws(() => verify(velocity, [...plugins, adapter, adapter], adapter, digest))
})

test('reject changes to each pinned input including the proxy binary', () => {
  for (const item of Object.keys(binaries)) {
    assert.match(binaries[item], /^[0-9a-f]{64}$/)
    assert.throws(() => verify(velocity, plugins, null, name => name === item ? '0'.repeat(64) : digest(name)))
  }
})

test('current profiles reject other switches and non-1.21.11 combinations before startup', () => {
  for (const args of [
    ['--current'], ['--current='], ['--current=26.4'], ['--current=inf-bridge=x'],
    ['--current=inf', '--current=inf'], ['--current=inf', '--auth-extract=1.21.11'],
    ['--packetevents=2.15.1', '--current=vanilla'], ['--current=vanilla-bridge', '--no-fixture']
  ]) {
    const result = spawnSync(process.execPath, ['social.js', ...args], { cwd: __dirname, encoding: 'utf8', timeout: 5000 })
    assert.equal(result.status, 2)
    assert.match(result.stderr, /Use --current=vanilla/)
    assert.equal(result.stdout, '')
  }
})
