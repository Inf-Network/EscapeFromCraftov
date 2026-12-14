// node --test tools/minestom/smoke-guard-test.js. No game clients connect in these tests.
const assert = require('node:assert/strict')
const { spawn, spawnSync } = require('node:child_process')
const { once } = require('node:events')
const fs = require('node:fs')
const path = require('node:path')
const test = require('node:test')
const { verifiedPlayers, linuxOwner } = require('./smoke')
const port = 26223

function directory (t) {
  const root = path.resolve(__dirname, '../../build')
  fs.mkdirSync(root, { recursive: true })
  const temp = fs.realpathSync(fs.mkdtempSync(path.join(root, 'smoke guard-')))
  t.after(() => fs.rmSync(temp, { recursive: true, force: true }))
  return temp
}

function profiles (cwd) {
  const data = path.join(cwd, 'minestom-data')
  const players = path.join(data, 'players')
  fs.mkdirSync(players, { recursive: true })
  fs.writeFileSync(path.join(data, 'profiles.lock'), '', { flag: 'wx' })
  return players
}

function rejectWithoutWriting (cwd) {
  const result = spawnSync(process.execPath, [path.join(__dirname, 'smoke.js')], {
    cwd, encoding: 'utf8', timeout: 10000,
    env: { PATH: process.env.PATH, PORT: String(port), SERVER_DIR: cwd }
  })
  assert.equal(result.status, 1, result.stderr)
  assert.match(result.stderr, /Refusing to seed profiles/)
  assert.deepEqual(fs.readdirSync(path.join(cwd, 'minestom-data/players')), [])
}

test('a stale lock, a different cwd or a listener without the lock never receives test profiles', async t => {
  const dir = directory(t)
  const cwd = path.join(dir, 'unpacked')
  const wrong = path.join(dir, 'stopped')
  const players = profiles(cwd)
  profiles(wrong)
  const alias = path.join(dir, 'symlink')
  fs.symlinkSync(cwd, alias)
  const child = spawn(process.execPath, ['-e', `
    const fs = require('node:fs')
    const net = require('node:net')
    const server = net.createServer(socket => socket.destroy())
    server.listen(${port}, '127.0.0.1', () => process.send('listening'))
    process.on('message', () => {
      fs.openSync('minestom-data/profiles.lock', 'r+')
      process.send('open')
    })
  `], { cwd, stdio: ['ignore', 'ignore', 'inherit', 'ipc'] })
  const closed = once(child, 'close')
  try {
    await Promise.race([once(child, 'message'), closed.then(() => { throw Error('Unable to start local fixture') })])
    rejectWithoutWriting(cwd)
    const ready = once(child, 'message')
    child.send('open')
    await ready
    rejectWithoutWriting(wrong)
    assert.equal(verifiedPlayers(alias, port), players)
    assert.deepEqual(fs.readdirSync(players), [])
  } finally {
    if (child.exitCode == null && child.signalCode == null) child.kill()
    await closed
  }
  rejectWithoutWriting(cwd)
})

test('Linux matches IPv4 and mapped IPv6 socket inodes, lock and cwd on the same PID', t => {
  const dir = directory(t)
  const cwd = path.join(dir, 'server')
  const lock = path.join(cwd, 'minestom-data/profiles.lock')
  profiles(cwd)
  const proc = path.join(dir, 'proc')
  const tcp = path.join(proc, 'net/tcp')
  fs.mkdirSync(path.dirname(tcp), { recursive: true })
  const socket = (ip, inode, state = '0A') => `0: ${ip}:${port.toString(16)} 00000000:0000 ${state} 0 0 0 1000 0 ${inode}\n`
  const fds = path.join(proc, '123/fd')
  fs.mkdirSync(fds, { recursive: true })
  fs.symlinkSync(cwd, path.join(proc, '123/cwd'))
  fs.symlinkSync('socket:[456]', path.join(fds, '1'))
  fs.writeFileSync(tcp, 'header\n' + socket('0100007F', 456))
  assert.throws(() => linuxOwner(port, cwd, lock, proc))
  fs.symlinkSync(lock, path.join(fds, '2'))
  assert.equal(linuxOwner(port, cwd, lock, proc), '123')
  assert.throws(() => linuxOwner(port, dir, lock, proc))
  fs.writeFileSync(tcp, 'header\n' + socket('0100007F', 456, '01'))
  assert.throws(() => linuxOwner(port, cwd, lock, proc))
  fs.writeFileSync(tcp + '6', 'header\n' + socket('0000000000000000FFFF00000100007F', 456))
  assert.equal(linuxOwner(port, cwd, lock, proc), '123')
  fs.writeFileSync(tcp, 'header\n' + socket('0100007F', 789))
  assert.throws(() => linuxOwner(port, cwd, lock, proc))
  fs.unlinkSync(tcp + '6')
  assert.throws(() => linuxOwner(port, cwd, lock, proc))
  fs.writeFileSync(tcp, 'header\n' + socket('00000000', 456))
  assert.throws(() => linuxOwner(port, cwd, lock, proc))
})
