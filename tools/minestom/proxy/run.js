// One invocation owns both JVMs. Never attach to a server found on an existing port.
const assert = require('node:assert/strict')
const fs = require('node:fs')
const path = require('node:path')
const { randomBytes, createHash } = require('node:crypto')
const { spawn, spawnSync, execFileSync } = require('node:child_process')
const { setTimeout: sleep } = require('node:timers/promises')
const mixedProcess = require('./mixed-process')

const root = path.resolve(__dirname, '../../..')
const build = path.join(root, 'build/proxy')
const input = path.join(build, 'input')
const bridge = path.join(input, 'PackBridge-0.1.0.jar')
const pack = path.join(input, 'craftov.zip')
const lib = path.join(root, 'platform/minestom/build/install/craftov/lib')
const host = '127.0.0.1'
const port = { proxy: 26170, game: 26172, origin: 26173, bridge: 26174 }
const identity = process.argv.includes('--identity')
const permissions = path.join(input, 'LuckPerms-Velocity-5.5.71.jar')
const adapter = path.join(root, 'platform/velocity/build/libs/craftov-velocity.jar')
const versions = process.argv.filter(arg => arg.startsWith('--vanilla=')).map(arg => arg.slice(10))
const vanillaOnly = process.argv.includes('--vanilla-only')
const content = path.join(root, 'build/world-content')
const velocity = path.join(input, versions.length ? 'velocity-4.4.0-1.jar' : 'velocity-4.2.1-SNAPSHOT-36.jar')
const via = path.join(input, 'ViaVersion-5.13.0.jar')
const services = []
let interrupted = false
for (const signal of ['SIGINT', 'SIGTERM']) process.on(signal, () => { interrupted = true })

function listeners (pid) {
  const args = pid ? ['-p', String(pid), '-iTCP'] : Object.values(port).map(p => '-iTCP:' + p)
  const result = spawnSync('lsof', ['-nP', '-a', ...args, '-sTCP:LISTEN', '-Fn'], { encoding: 'utf8' })
  if (result.error || (result.status !== 0 && result.status !== 1) || result.stderr) {
    throw result.error || Error(result.stderr || 'Cannot inspect local listeners')
  }
  return result.stdout.split('\n').filter(s => s.startsWith('n')).map(s => s.slice(1)).sort()
}

function configure (dir, secret) {
  const plugins = path.join(dir, 'plugins')
  fs.mkdirSync(path.join(plugins, 'packbridge'), { recursive: true })
  if (versions.length) {
    const config = path.join(plugins, 'viaversion')
    fs.mkdirSync(config)
    fs.copyFileSync(via, path.join(plugins, path.basename(via)))
    fs.writeFileSync(path.join(config, 'config.yml'), `checkforupdates: false
velocity-ping-interval: -1
velocity-ping-save: false
velocity-servers:
  craftov-test: 774
`)
  }
  fs.mkdirSync(path.join(plugins, 'bStats'))
  fs.writeFileSync(path.join(plugins, 'bStats/config.txt'), 'enabled=false\n')
  fs.copyFileSync(bridge, path.join(plugins, path.basename(bridge)))
  if (identity) {
    for (const plugin of [permissions, adapter]) fs.copyFileSync(plugin, path.join(plugins, path.basename(plugin)))
    const lp = path.join(plugins, 'luckperms')
    fs.mkdirSync(lp)
    fs.writeFileSync(path.join(lp, 'config.yml'), 'storage-method: yaml\nmessaging-service: none\nserver: local-test\n')
    const cache = path.join(input, 'luckperms-libs')
    if (fs.existsSync(cache)) fs.cpSync(cache, path.join(lp, 'libs'), { recursive: true })
  }
  fs.writeFileSync(secret, randomBytes(32).toString('hex'), { mode: 0o600, flag: 'wx' })
  fs.writeFileSync(path.join(dir, 'velocity.toml'), `config-version = "2.9"
bind = "${host}:${port.proxy}"
online-mode = false
force-key-authentication = false
player-info-forwarding-mode = "MODERN"
forwarding-secret-file = "forwarding.secret"
[servers]
craftov-test = "${host}:${port.game}"
try = ["craftov-test"]
[forced-hosts]
[advanced]
login-ratelimit = 0
enable-reuse-port = false
[query]
enabled = false
port = ${port.proxy}
[metrics]
enabled = false
`)
  fs.writeFileSync(path.join(plugins, 'packbridge/config.yml'), `enabled: true
http:
  bind: "${host}"
  port: ${port.bridge}
  public-url: "http://${host}:${port.bridge}"
servers:
  craftov-test:
    upstream: "http://${host}:${port.origin}"
`)
}

async function wait (check, description, timeout = 15000) {
  const end = Date.now() + timeout
  while (true) {
    if (interrupted) throw Error('Interrupted')
    for (const s of services) {
      if (s.error) throw s.error
      if (s.child.exitCode !== null || s.child.signalCode) throw Error(`${s.name} exited. See ${s.log}`)
    }
    if (check()) return
    if (Date.now() > end) throw Error('Timeout waiting for ' + description)
    await sleep(50)
  }
}

async function start (dir, name, args, env, ports, ready) {
  const log = path.join(dir, name + '.log')
  const fd = fs.openSync(log, 'wx')
  const local = '(version 1)(allow default)(deny network-outbound (remote ip "*:*"))' +
    `(allow network-outbound (remote ip "localhost:${port.game}") (remote ip "localhost:${port.origin}"))`
  const launch = vanillaOnly ? ['-p', local, '/usr/bin/java'] : []
  const child = spawn(vanillaOnly ? '/usr/bin/sandbox-exec' : 'java', [...launch, '-Djava.awt.headless=true', '-Djava.net.preferIPv4Stack=true',
    '-Duser.home=' + dir, '-Djava.io.tmpdir=' + dir, '-Dterminal.jline=false', '-Dterminal.ansi=false', ...args], {
    cwd: dir, stdio: ['pipe', fd, fd], env: { PATH: process.env.PATH, HOME: dir, LANG: 'en_US.UTF-8', ...env }
  })
  fs.closeSync(fd)
  const service = { name, child, log, read: () => fs.readFileSync(log, 'utf8') }
  services.push(service)
  child.on('error', error => { service.error = error })
  child.stdin.on('error', error => { service.error = error })
  await wait(() => ready.test(service.read()), `${name} startup (${log})`, 40000)
  const expected = ports.map(p => `${host}:${p}`).sort()
  assert.deepEqual(listeners(child.pid), expected, `${name} must own exactly its two loopback listeners`)
  console.log(name, child.pid, expected.join(' '))
  return service
}

async function stop ({ child, name }) {
  if (!child.pid || child.exitCode !== null || child.signalCode) return
  child.stdin.write(name === 'velocity' ? 'shutdown\n' : 'stop\n')
  for (let i = 0; i < 150 && child.exitCode === null && !child.signalCode; i++) {
    if (i === 100) child.kill('SIGTERM')
    await sleep(100)
  }
  if (child.exitCode === null && !child.signalCode) {
    await new Promise(resolve => {
      child.once('exit', resolve)
      child.kill('SIGKILL')
    })
  }
  if (child.exitCode !== 0) {
    console.error(`${name} did not stop cleanly`)
    process.exitCode = 1
  }
}

function createEvent (dir) {
  const { nameToMcOfflineUUID } = require('node:module').createRequire(path.join(root, 'tools/bot/package.json'))('minecraft-protocol/src/datatypes/uuid')
  const { generateKeyPairSync } = require('node:crypto')
  const prefix = 'px' + randomBytes(4).toString('hex')
  const devices = new Map()
  const roster = path.join(dir, 'roster')
  for (const suffix of ['MC', 'INF']) {
    const { publicKey, privateKey } = generateKeyPairSync('ed25519')
    const uuid = nameToMcOfflineUUID(prefix + suffix)
    devices.set(prefix + suffix, { uuid, privateKey })
    fs.appendFileSync(roster, uuid + ' ' + publicKey.export({ type: 'spki', format: 'der' }).toString('base64') + '\n')
  }
  return { prefix, devices, roster }
}

async function vanilla (version, run, backend, gateway) {
  const name = 'vc' + randomBytes(5).toString('hex')
  const args = ['-B', path.join(__dirname, 'version_client.py'), version, name, run, String(gateway.child.pid)]
  if (vanillaOnly) args.push('--hangar')
  await mixedProcess(process.env.SHOTS_PYTHON || 'python3', args, {
    stdio: 'inherit', cwd: root, env: { PATH: process.env.PATH, LANG: 'en_US.UTF-8', HOME: run, TMPDIR: run }
  }, wait)
  const status = backend.read().split('\n').filter(line => line.includes(`player=${name} status=`))
  assert.equal(status.filter(line => line.endsWith('status=SUCCESSFULLY_LOADED')).length, version === '26.2' ? 2 : 1,
    `Expected one pack load per connection for ${version}`)
  assert(status.at(-1)?.endsWith('status=SUCCESSFULLY_LOADED'), `Last pack result: ${status.at(-1)}`)
  for (const view of ['lobby', 'terminal', 'maps', 'deploy', 'raid', 'raid-menu', 'settlement', 'returned', ...(version === '26.2' ? ['rejoin'] : [])]) {
    assert(fs.statSync(path.join(run, 'shots', `${view}-${version}.png`)).size > 0)
  }
  console.log(`PASS ${version} vanilla pack, deployment, raid settlement and lobby. Inspect ${run}/shots`)
}

async function main () {
  for (const option of process.argv.slice(2)) {
    assert(['--identity', '--competition', '--vanilla-only'].includes(option) || option.startsWith('--vanilla='),
      `Unknown argument ${option}. Specify each client as --vanilla=26.2`)
  }
  assert(fs.statSync(path.join(root, '.git')).isFile(), 'Use a linked worktree')
  if (vanillaOnly) {
    assert(versions.length && !identity && !process.argv.includes('--competition'), 'Use --vanilla-only with --vanilla=VERSION')
    for (const item of ['templates/craftov_lobby/region', 'templates/craftov_tpl_proving/region', 'maps/proving.yml']) {
      const source = path.join(content, item)
      assert.equal(fs.realpathSync(source), source)
    }
    assert(fs.readFileSync(pack).equals(fs.readFileSync(path.join(root, 'build/minestom/pack/craftov.zip'))), 'Use this checkout’s pack')
  }
  for (const file of [velocity, bridge, pack, path.join(lib, 'minestom.jar')]) {
    assert(fs.realpathSync(file) === file, `Expected local input: ${file}`)
  }
  if (versions.length) {
    assert(!process.argv.includes('--competition'))
    assert.equal(process.platform, 'darwin')
    assert(versions.every(v => /^(1\.21\.11|26\.(?:1(?:\.[12])?|2|3|4))$/.test(v)))
    assert.equal(new Set(versions).size, versions.length)
    assert.equal(createHash('sha256').update(fs.readFileSync(velocity)).digest('hex'), '4a0961a649e969fb900b34402d4433dc8dc6e76b17f3b0b8e6c6f984e421c7ea')
    assert.equal(fs.realpathSync(via), via)
    assert.equal(createHash('sha256').update(fs.readFileSync(via)).digest('hex'), 'ee701c51831df6a3e448fcbd25524c44a91fda0f5ce43b05cc4fe384c44f0c6f')
    assert.equal(process.env.SHOTS_JOIN, undefined)
  }
  assert.deepEqual(listeners(), [], 'Test port already in use')
  execFileSync('unzip', ['-tq', pack])
  const sha1 = createHash('sha1').update(fs.readFileSync(pack)).digest('hex')
  const run = fs.mkdtempSync(path.join(build, 'run-'))
  console.log('Run directory', run, '\nPack SHA-1', sha1)
  const proxy = path.join(run, 'proxy')
  const game = path.join(run, 'game')
  const secret = path.join(proxy, 'forwarding.secret')
  fs.mkdirSync(game)
  const key = path.join(run, 'bridge-key')
  const event = process.argv.includes('--competition') ? createEvent(run) : null
  const channel = identity ? { CRAFTOV_BRIDGE_FILE: key } : {}
  if (identity) fs.writeFileSync(key, randomBytes(32), { mode: 0o600, flag: 'wx' })
  try {
    configure(proxy, secret)
    const backend = await start(game, 'minestom', ['-cp', lib + '/*', 'net.infnetwork.snowball.craftov.minestom.Server'], {
      ...(vanillaOnly ? { CRAFTOV_CONTENT: content } : {}),
      ...(event ? { CRAFTOV_TOURNAMENT_ROSTER: event.roster } : {}),
      ...channel, CRAFTOV_AUTH: 'velocity', CRAFTOV_TEST_MAPS: 'true', CRAFTOV_FORWARDING_FILE: secret, CRAFTOV_PORT: String(port.game),
      CRAFTOV_PACK_FILE: pack, CRAFTOV_PACK_PORT: String(port.origin), CRAFTOV_WAIT_SECONDS: '3'
    }, [port.game, port.origin], /Done \(.*Craftov 1.21.11/)
    const gateway = await start(proxy, 'velocity', ['-jar', velocity], channel, [port.proxy, port.bridge], /Done \(/)
    assert.match(backend.read(), /Velocity mode with modern IP forwarding/)
    assert.match(gateway.read(), /PackBridge active/)
    if (identity) {
      assert.match(gateway.read(), /Loaded plugin craftov-bridge|Loaded plugin Craftov Bridge|craftov-bridge 1\.0\.0/i)
      gateway.child.stdin.write('lpv group default meta setprefix 10 [Local]\n')
      await wait(() => gateway.read().includes('[Local]'), 'temporary LuckPerms prefix')
    }
    if (versions.length) {
      assert.match(gateway.read(), /Loaded plugin viaversion 5\.13\.0/i)
      console.log('Vanilla versions:', versions.join(', '))
      for (const version of versions) await vanilla(version, run, backend, gateway)
    }
    if (!vanillaOnly) await require('./clients').regression({ host, port, sha1, wait, backend, identity, gateway, event })
    if (event) assert(!fs.existsSync(path.join(game, 'minestom-data')))
  } finally {
    try {
      for (const service of services.reverse()) await stop(service)
    } finally {
      fs.rmSync(secret, { force: true })
      fs.rmSync(key, { force: true })
    }
    assert.deepEqual(listeners(), [], 'Listener left after shutdown')
  }
  if (!process.exitCode) console.log('PASS proxy regression, both JVMs stopped and ports released')
}

main().catch(error => { console.error(error); process.exitCode = 1 })
