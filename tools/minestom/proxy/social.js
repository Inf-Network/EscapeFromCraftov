// Local macOS integration harness. See docs/migration/social-test.md.
const assert = require('node:assert/strict')
const { spawn, spawnSync, execFileSync } = require('node:child_process')
const { randomBytes, createHash } = require('node:crypto')
const fs = require('node:fs')
const path = require('node:path')
const { setTimeout: sleep } = require('node:timers/promises')
const root = path.resolve(__dirname, '../../..')
const build = path.join(root, 'build/social')
const common = path.join(root, 'build/proxy/input')
const lib = path.join(root, 'platform/minestom/build/install/craftov/lib')
const adapter = path.join(root, 'platform/velocity/build/libs/craftov-velocity.jar')
// Keep the original inputs as controls. Different releases use different JAR naming conventions.
const packetJars = {
  '2.14.0': ['packetevents-velocity-2.14.0.jar', '0772f64b51aaf79132c76bb1503707ea0d35433713d5312e67401eaa599d271b'],
  '2.15.1': ['packetevents-velocity-2.15.1.jar', 'c6e191886b41da2c3925346833e5f9925a6685b1b1b3fe76db643b20374fb073']
}
const scoreboardJars = {
  '2.1.1': ['VelocityScoreboardAPIv.2.1.1.jar', '1235ec12f52796ea14520c4d7781c32532ddf9e8ee2ef0e39333b162eda560ce'],
  '2.1.2': ['VelocityScoreboardAPI.v2.1.2.jar', '8adf274fc76231a58b9bf106e571b142b6522dfeed3e719cb6cf0a6376980b3a']
}
const args = process.argv.slice(2)
// A frozen 1.21.11 control uses the deployed proxy binaries, never its secrets or database.
const current = args.find(arg => /^--current(?:=|$)/.test(arg))
if (current && (args.length !== 1 || !/^--current=(vanilla|inf)(-bridge)?$/.test(current) || process.env.CRAFTOV_STATUS_PANEL === 'true')) {
  console.error('Use --current=vanilla or --current=inf alone, optionally suffixed with -bridge')
  process.exit(2)
}
const currentBridge = current?.endsWith('-bridge')
const roles = args.find(arg => /^--tab-roles(?:=|$)/.test(arg))
const legacyRoles = roles?.startsWith('--tab-roles=legacy')
const gameLabels = roles?.endsWith('-game')
if (roles && (args.length !== 1 || !/^--tab-roles=(legacy|candidate)(-game)?$/.test(roles) || process.env.CRAFTOV_STATUS_PANEL === 'true')) {
  console.error('Use --tab-roles=legacy or --tab-roles=candidate with optional -game alone and the backend sidebar disabled')
  process.exit(2)
}
if (roles) args.push(legacyRoles ? '--packetevents=2.14.0' : '--packetevents=2.15.1', legacyRoles ? '--scoreboard=2.1.1' : '--scoreboard=2.1.2')
const sidebar = args.includes('--tab-sidebar')
if (sidebar && (args.length !== 1 || process.env.CRAFTOV_STATUS_PANEL === 'true')) {
  console.error('Use --tab-sidebar alone with the backend sidebar disabled')
  process.exit(2)
}
if (sidebar) args.push('--craftov-tab', '--packetevents=2.15.1', '--scoreboard=2.1.2')
const supported = ['--tab-sidebar', '--proxy44', '--mixed', '--probe', '--meta-probe', '--craftov-tab', '--no-fixture']
if (roles) supported.push(roles)
if (current) supported.push(current)
const clients = ['26.3', '26.4', '1.21.11', '26.1', '26.1.1', '26.1.2', '26.2']
const limbo = args.find(arg => /^--limbo(?:-778)?(?:=|$)/.test(arg))
const solo = args.find(arg => /^--auth-(?:solo|extract)(?:=|$)/.test(arg))
const extract = !!current || (!!solo && solo.startsWith('--auth-extract'))
const singleFlag = extract ? '--auth-extract' : '--auth-solo'
if (solo && (args.length !== 1 || !clients.some(v => solo === `${singleFlag}=${v}`))) {
  console.error(`Use ${singleFlag}=VERSION alone with a known vanilla client`)
  process.exit(2)
}
if (solo) supported.push(solo)
const infPlay = args.find(arg => ['--inf-play', '--inf-import-play', '--inf-enroll', '--inf-match', '--inf-route', '--inf-route-first'].includes(arg))
const firstBay = infPlay === '--inf-route-first'
const route = infPlay === '--inf-route' || firstBay
// A targeted run may borrow an existing test cache. Only the disposable plugin directory
// receives links, and both JVMs are denied writes to the source by their sandbox.
const input = firstBay && process.env.CRAFTOV_ROUTE_INPUT
  ? path.resolve(process.env.CRAFTOV_ROUTE_INPUT) : path.join(build, 'input')
if (infPlay && args.length !== 1) {
  console.error(`Use ${infPlay} alone with the built client and local Fabric cache`)
  process.exit(2)
}
if (infPlay) supported.push(infPlay)
const authPlay = !!current || !!solo || !!infPlay || args.includes('--auth-play')
if (authPlay && args.length !== 1) {
  console.error('Use --auth-play alone with the isolated protocol 778 build')
  process.exit(2)
}
if (authPlay) supported.push('--auth-play')
const candidate = (!current && authPlay) || (!!limbo && limbo.split('=')[0] === '--limbo-778')
const limboVersion = limbo?.split('=')[1]
if (limbo && (args.length !== 1 || limbo.split('=').length > 2 ||
    (limboVersion !== undefined && !clients.includes(limboVersion)))) {
  console.error(`Use --limbo alone or --limbo-778 alone, optionally with one cached version: ${clients.join(', ')}`)
  process.exit(2)
}
if (limbo) supported.push(limbo)
const mixed = args.includes('--mixed')
const metaProbe = authPlay || !!limbo || args.includes('--meta-probe')
const tabProfile = args.includes('--craftov-tab')
function version (flag, jars, fallback) {
  const options = [flag, ...Object.keys(jars).map(v => `${flag}=${v}`)]
  supported.push(...options)
  const selections = args.filter(arg => options.includes(arg))
  if (selections.length > 1) {
    console.error(`Choose a single ${flag} version`)
    process.exit(2)
  }
  if (!metaProbe && !selections.length) return null
  return selections[0]?.split('=')[1] ?? fallback
}
const packets = version('--packetevents', packetJars, current ? '2.14.0' : '2.15.1')
const scoreboard = version('--scoreboard', scoreboardJars, !current && (limbo || authPlay) ? '2.1.2' : '2.1.1')
for (const arg of args) {
  if (!supported.includes(arg)) {
    console.error(`Unknown argument ${arg}. Supported: ${supported.join(' ')}`)
    process.exit(2)
  }
}
const combined = !legacyRoles && (mixed || !!packets || !!scoreboard || tabProfile || args.includes('--proxy44'))
const velocity = path.join(common, combined && !current ? 'velocity-4.4.0-1.jar' : 'velocity-4.2.1-SNAPSHOT-36.jar')
const via = path.join(common, 'ViaVersion-5.13.0.jar')
const packBridge = path.join(common, 'PackBridge-0.1.0.jar')
const pack = path.join(common, 'craftov.zip')
const content = path.join(root, 'build/world-content')
const digest = (file, hash = 'sha256') => createHash(hash).update(fs.readFileSync(local(file))).digest('hex')
const host = '127.0.0.1'
const port = { proxy: 26230, game: 26231, peer: 26232, ...(combined ? { origin: 26175, bridge: 26176 } : {}), ...(metaProbe ? { pg: 26177 } : {}) }
const withMeta = !args.includes('--no-fixture')
const probe = metaProbe || args.includes('--probe')
if (probe && (mixed || !withMeta || (metaProbe && args.includes('--probe')))) {
  console.error('Choose one of --probe or --meta-probe, without --mixed or --no-fixture')
  process.exit(2)
}
const useAdapter = current ? currentBridge : !probe || combined
console.log(`Velocity ${current ? '4.2.1-SNAPSHOT-36 + PackBridge' : combined ? '4.4.0-1 + ViaVersion 5.13.0 + PackBridge' : '4.2.1-SNAPSHOT-36'} | ` +
  `LuckPerms + TAB + TrChat${useAdapter ? ' + Craftov Bridge' : ''}` +
  `${packets ? ` + PacketEvents ${packets}` : ''}${scoreboard ? ` + VelocityScoreboardAPI ${scoreboard}` : ''} | ` +
  (authPlay ? 'Meta + UniversalAuth + temporary PostgreSQL | synthetic account play' :
    limbo ? `Meta + UniversalAuth + temporary PostgreSQL | first screen only ${limbo}` :
    metaProbe ? 'Meta + UniversalAuth + temporary PostgreSQL | startup only, no logins' : probe ? 'startup only' :
    `${withMeta ? 'nickname fixture' : 'no Meta responder'} | six bots${mixed ? ' + vanilla 1.21.11 & 26.4' : ''}`) +
  ` | TAB ${tabProfile ? 'per-server' : 'default'}`)
const services = []
let failure
for (const sig of ['SIGINT', 'SIGTERM']) process.on(sig, () => { failure ??= Error(sig) })
function listeners (pid) {
  const target = pid ? ['-p', String(pid), '-iTCP'] : Object.values(port).map(n => '-iTCP:' + n)
  const check = spawnSync('/usr/sbin/lsof', ['-nP', '-a', ...target, '-sTCP:LISTEN', '-Fn'], { encoding: 'utf8' })
  if (![0, 1].includes(check.status) || check.stderr) throw check.error || Error(check.stderr)
  return check.stdout.split('\n').filter(x => x.startsWith('n')).map(x => x.slice(1))
}
function local (file) {
  assert.equal(fs.realpathSync(file), file, 'Unexpected input symlink')
  return file
}
function write (dir, name, value) {
  const file = path.join(dir, name)
  fs.mkdirSync(path.dirname(file), { recursive: true })
  fs.writeFileSync(file, value, { mode: 0o600, flag: 'wx' })
  return file
}
function copyLibraries (src, dest) {
  for (const item of fs.readdirSync(local(src), { withFileTypes: true })) {
    const file = path.join(src, item.name)
    const target = path.join(dest, item.name)
    if (item.isDirectory()) copyLibraries(file, target)
    else if (item.isFile() && /\.(jar|pom)(\.sha1)?$/.test(item.name)) {
      fs.mkdirSync(dest, { recursive: true })
      fs.copyFileSync(file, target, fs.constants.COPYFILE_EXCL)
    }
  }
}
function configure (proxy) {
  const plugins = path.join(proxy, 'plugins')
  write(plugins, 'bStats/config.txt', 'enabled=false\n')
  write(plugins, 'luckperms/config.yml', 'storage-method: yaml\nmessaging-service: none\nserver: local-social\n')
  copyLibraries(path.join(input, 'luckperms-libs'), path.join(plugins, 'luckperms/libs'))
  copyLibraries(path.join(input, 'libraries'), path.join(proxy, 'libraries'))
  const tab = path.join(input, 'TAB.v6.2.0.jar')
  const trchat = path.join(input, 'TrChat-2.5.4.jar')
  const jars = [tab, trchat, path.join(common, 'LuckPerms-Velocity-5.5.71.jar')]
  if (useAdapter) jars.push(adapter)
  for (const [versions, selected] of [[packetJars, packets], [scoreboardJars, scoreboard]]) {
    if (!selected) continue
    const [name, sha256] = versions[selected]
    const jar = path.join(input, name)
    assert.equal(digest(jar), sha256, `Unexpected SHA-256 for ${name}`)
    jars.push(jar)
  }
  if (metaProbe) {
    // A candidate must never silently replace the old comparison input.
    const auth = candidate ? 'UniversalAuth-778.jar' : 'UniversalAuth-1.0-SNAPSHOT-all.jar'
    const jar = path.join(input, auth)
    if (limbo || authPlay) {
      const expected = candidate
        ? '7489f9eab80861f6b066d75542b94743e0d87dd5a93464c8ae11a12558d8748d'
        : '2b0f4f861c2a21490ee8e9d6691cdb4a52cf2981975854a9b889537370eba970'
      assert.equal(digest(jar), expected, `Unexpected SHA-256 for ${auth}`)
    }
    jars.push(jar, path.join(input, 'Meta-5.0.0-SNAPSHOT-all.jar'))
    write(plugins, 'universalauth/config.yml', `config-version: 1
lobbies: [craftov-test]
database:
  jdbc-url: "jdbc:postgresql://127.0.0.1:${port.pg}/craftov_probe"
  username: probe_owner
  password-env: CRAFTOV_PROBE_DB_PASSWORD
  pool-size: 2
  connection-timeout-ms: 3000
  statement-timeout-ms: 5000
  migrate-on-startup: true
skin:
  defaults: []
`)
    write(plugins, 'meta/config.yml', `config-version: 1
lobby:
  servers: [craftov-test]
skins:
  pool: []
  random-on-nick: false
`)
  }
  if (combined && !current) {
    assert.equal(digest(velocity), '4a0961a649e969fb900b34402d4433dc8dc6e76b17f3b0b8e6c6f984e421c7ea')
    assert.equal(digest(via), 'ee701c51831df6a3e448fcbd25524c44a91fda0f5ce43b05cc4fe384c44f0c6f')
    jars.push(via)
    write(plugins, 'viaversion/config.yml', `checkforupdates: false
velocity-ping-interval: -1
velocity-ping-save: false
velocity-servers:
  craftov-test: 774
  social-peer: 774
`)
  }
  if (combined) {
    jars.push(packBridge)
    if (current) require('./current-inputs').verify(velocity, jars, useAdapter ? adapter : null, digest)
    write(plugins, 'packbridge/config.yml', `enabled: true
http:
  bind: "${host}"
  port: ${port.bridge}
  public-url: "http://${host}:${port.bridge}"
servers:
  craftov-test:
    upstream: "http://${host}:${port.origin}"
`)
    for (const file of [velocity, ...jars]) {
      if (firstBay && path.dirname(file) === input) continue
      console.log(path.basename(file), digest(file))
    }
    console.log('Pack SHA-1', digest(pack, 'sha1'))
  }
  for (const file of jars) {
    const target = path.join(plugins, path.basename(file))
    if (firstBay && path.dirname(file) === input) fs.symlinkSync(local(file), target)
    else fs.copyFileSync(local(file), target)
  }
  const defaults = (jar, entry) => execFileSync('unzip', ['-p', jar, entry], { encoding: 'utf8' }).replaceAll('\r', '')
  // Keep TAB's real header as a positive check and give Craftov sole ownership of listed flags.
  const craftovDesign = tabProfile ? `    craftov:
      display-condition: "%server%=craftov-test"
      header: [' ', ' ', 'SOCIAL-TAB Craftov']
      footer: ['Local fixture']
` : ''
  const config = defaults(tab, 'config/config.yml').replace(/^  enabled: true$/gm, '  enabled: false')
    .replace(/header-footer:[\s\S]*?\n(?=\S)/, `header-footer:
  enabled: true
  designs:
${craftovDesign}    default:
      header: ['SOCIAL-TAB']
      footer: ['Local fixture']
`)
  if (roles) {
    const layout = require('./tab-roles')
    write(plugins, 'tab/config.yml', layout.configure(config, gameLabels))
    write(plugins, 'tab/groups.yml', layout.groups)
    if (legacyRoles) for (const file of [velocity, ...jars]) console.log(path.basename(file), digest(file))
  } else write(plugins, 'tab/config.yml', sidebar ? require('./tab-sidebar').configure(config) : config)
  write(plugins, 'trchat/settings.yml', defaults(trchat, 'settings.yml').replace('Check-Update: true', 'Check-Update: false'))
  write(proxy, 'velocity.toml', `config-version = "2.9"
bind = "${host}:${port.proxy}"
online-mode = false
force-key-authentication = false
player-info-forwarding-mode = "MODERN"
forwarding-secret-file = "forwarding.secret"
[servers]
craftov-test = "${host}:${port.game}"
social-peer = "${host}:${port.peer}"
try = ["craftov-test"]
[forced-hosts]
"peer.test" = ["social-peer"]
[advanced]
login-ratelimit = 0
enable-reuse-port = false
[query]
enabled = false
port = ${port.proxy}
[metrics]
enabled = false
`)
}
async function wait (check, what, timeout = 15000) {
  const deadline = Date.now() + timeout
  while (true) {
    if (failure) throw failure
    for (const s of services) {
      if (s.child.exitCode !== null || s.child.signalCode) throw Error(`${s.name} exited. See ${s.log}`)
    }
    const value = await check()
    if (value) return value
    if (Date.now() > deadline) throw Error('Timeout: ' + what)
    await sleep(40)
  }
}
async function start (base, name, args, variables, number, ready) {
  const dir = path.join(base, name)
  fs.mkdirSync(dir, { recursive: true })
  const log = path.join(dir, 'console.log')
  const fd = fs.openSync(log, 'wx', 0o600)
  const ports = [number]
  if (combined && name === 'game') ports.push(port.origin)
  if (combined && name === 'proxy') ports.push(port.bridge)
  const policy = `(version 1)(allow default)(deny network*)
    ${firstBay ? `(deny file-write* (subpath ${JSON.stringify(input)}))` : ''}
    (allow network-bind (local ip "localhost:*"))
    (allow network-inbound ${ports.map(n => `(local ip "localhost:${n}")`).join(' ')})
    (allow network-outbound ${Object.values(port).map(n => `(remote ip "localhost:${n}")`).join(' ')})`
  const child = spawn('/usr/bin/sandbox-exec', ['-p', policy, '/usr/bin/java', '-Djava.awt.headless=true',
    '-Djava.net.preferIPv4Stack=true', '-Dterminal.ansi=false', '-Dterminal.jline=false',
    '-Duser.home=' + dir, '-Djava.io.tmpdir=' + dir, ...args], {
    cwd: dir, env: { PATH: process.env.PATH, HOME: dir, TMPDIR: dir, LANG: 'en_US.UTF-8', ...variables }, stdio: ['pipe', fd, fd]
  })
  fs.closeSync(fd)
  const service = { name, child, log, read: () => fs.readFileSync(log, 'utf8') }
  services.push(service)
  child.on('error', e => { failure ??= e })
  child.stdin.on('error', e => { failure ??= e })
  await wait(() => ready.test(service.read()), name + ' startup', 60000)
  assert.deepEqual(listeners(child.pid).sort(), ports.map(n => `${host}:${n}`).sort(), name + ' loopback listener')
  return service
}
async function stop ({ name, child }) {
  if (!child.pid || child.exitCode !== null || child.signalCode) return
  child.stdin.end(name === 'proxy' ? 'shutdown\n' : 'stop\n')
  for (let n = 0; n < 150 && child.exitCode === null && !child.signalCode; n++) {
    if (n === 100) child.kill('SIGTERM')
    await sleep(100)
  }
  if (child.exitCode === null && !child.signalCode) {
    child.kill('SIGKILL')
    for (let n = 0; n < 30 && child.exitCode === null && !child.signalCode; n++) await sleep(100)
    if (child.exitCode === null && !child.signalCode) child.unref()
  }
  if (child.exitCode !== 0) { process.exitCode = 1; console.error(`${name} did not stop cleanly`) }
}
function checkErrors (service) {
  const errors = service.read().split('\n').filter(line => / ERROR(?: |\])/.test(line))
  // Match only the known five-line banner. Any other plugin error still fails the run.
  if (service.name === 'proxy' && scoreboard === '2.1.1' && errors.length === 5) {
    const banner = errors.map(line => line.split(' ERROR] [VelocityScoreboardAPI]: ')[1])
    if (/^-+$/.test(banner[0]) && banner[4] === banner[0] &&
        banner[1] === 'Your Velocity build supports MC version 26.4, but this plugin version only supports up to 26.3.' &&
        banner[2] === 'Plugin will be disabled for players with unsupported versions to avoid risk.' &&
        banner[3] === 'Check for updates at https://github.com/NEZNAMY/VelocityScoreboardAPI/releases') return
  }
  if (authPlay && errors.length) throw Error(`Unexpected errors in ${service.name} during private account test`)
  assert.deepEqual(errors, [], `Unexpected errors in ${service.log}: ${errors.join(' | ')}`)
}
async function main () {
  assert(fs.statSync(path.join(root, '.git')).isFile(), 'Use a linked worktree')
  assert.deepEqual(listeners(), [], 'A social test port is already in use')
  if (authPlay) {
    for (const item of ['templates/craftov_lobby/region', 'templates/craftov_tpl_proving/region', 'maps/proving.yml']) {
      local(path.join(content, item))
    }
    assert.equal(digest(pack), digest(path.join(root, 'build/minestom/pack/craftov.zip')), 'Use the exported pack')
  }
  const run = fs.mkdtempSync(path.join(local(build), 'run-'))
  console.log(run)
  const proxy = path.join(run, 'proxy')
  const key = path.join(run, 'bridge-key')
  const secret = path.join(proxy, 'forwarding.secret')
  const channel = current && !useAdapter ? {} : { CRAFTOV_BRIDGE_FILE: key, CRAFTOV_BRIDGE_BACKEND: 'craftov-test', CRAFTOV_META: 'true', CRAFTOV_NETWORK_CHAT: 'true' }
  let pg
  try {
    if (!current || useAdapter) write(run, 'bridge-key', randomBytes(32))
    write(proxy, 'forwarding.secret', randomBytes(32).toString('hex'))
    configure(proxy)
    if (metaProbe) {
      pg = require('./temporary-pg')(run, port.pg)
      channel.CRAFTOV_PROBE_DB_PASSWORD = pg.password
    }
    let game, peer, startGame
    if (!probe || authPlay) {
      for (const file of [path.join(lib, 'minestom.jar'), ...(useAdapter ? [adapter] : [])]) {
        console.log(path.basename(file), createHash('sha256').update(fs.readFileSync(local(file))).digest('hex'))
      }
      const forward = { CRAFTOV_AUTH: 'velocity', CRAFTOV_FORWARDING_FILE: secret }
      if (!authPlay) {
        console.log(withMeta ? 'Meta protocol fixture' : 'No Meta responder')
        const fixtures = require('./social-fixtures')(run, velocity, lib, withMeta)
        peer = await start(run, 'peer', ['-cp', fixtures + ':' + lib + '/*', 'SocialPeer', String(port.peer)], forward, port.peer, /PEER READY/)
      }
      const observation = path.join(run, 'game', 'observer')
      if (route || extract) {
        fs.mkdirSync(observation, { recursive: true })
        execFileSync('javac', ['-J-Djava.awt.headless=true', '-proc:none', '-cp', lib + '/*', '-d', observation,
          path.join(__dirname, 'RouteObserver.java')])
        console.log('Original map SHA-256', digest(local(path.join(content, 'maps/proving.yml'))))
      }
      const server = ['-cp', lib + '/*', 'net.infnetwork.snowball.craftov.minestom.Server']
      const observed = ['-cp', observation + ':' + lib + '/*', 'RouteObserver']
      startGame = (extra = {}) => start(run, 'game', extract || (route && extra.CRAFTOV_TOURNAMENT_ROSTER) ? observed : server, {
        ...(authPlay ? { CRAFTOV_CONTENT: content } : {}),
        ...(combined ? { CRAFTOV_PACK_FILE: pack, CRAFTOV_PACK_PORT: String(port.origin) } : {}),
        // Opt into the private sidebar only on this backend, where the proxy has no scoreboard layout.
        ...(process.env.CRAFTOV_STATUS_PANEL === 'true' ? { CRAFTOV_STATUS_PANEL: 'true' } : {}),
        CRAFTOV_TEST_MAPS: 'true',
        ...forward, ...channel, ...extra, CRAFTOV_PORT: String(port.game), CRAFTOV_WAIT_SECONDS: '3', CRAFTOV_MAX_SQUADS: '2'
      }, port.game, /Done .*Craftov 1.21.11/)
      game = await startGame()
    }
    const gateway = await start(run, 'proxy', ['-jar', local(velocity)], channel, port.proxy, /Done \(/)
    await wait(() => /\[TrChat\].*已启用/.test(gateway.read()) && /\[TAB\]: Enabled in/.test(gateway.read()), 'plugin enablement', 10000)
    assert.match(gateway.read(), /Loaded plugin luckperms 5\.5\.71/i)
    assert.match(gateway.read(), /Loaded plugin trchat 2\.5\.4/i)
    assert.match(gateway.read(), /Loaded plugin tab 6\.2\.0/i)
    assert.match(gateway.read(), /\[TrChat\].*Velocity/)
    assert.match(gateway.read(), /\[TAB\]: Enabled in/)
    if (current) {
      assert.doesNotMatch(gateway.read(), /Loaded plugin viaversion/i)
      assert.equal(/Loaded plugin craftov-bridge/i.test(gateway.read()), useAdapter)
      assert.match(gateway.read(), /PackBridge active/)
      console.log('PASS pinned Velocity 4.2.1, eight plugins, optional identity bridge', useAdapter)
    } else if (combined) {
      assert.match(gateway.read(), /Loaded plugin viaversion 5\.13\.0/i)
      assert.match(gateway.read(), /Loaded plugin craftov-bridge/i)
      assert.match(gateway.read(), /PackBridge active/)
      console.log('PASS Velocity 4.4.0-1 + ViaVersion + Craftov Bridge + PackBridge')
    }
    if (packets) {
      const loaded = [...gateway.read().matchAll(/Loaded packetevents v(\S+)/ig)].map(match => match[1])
      assert.deepEqual(loaded, [packets], `Expected exactly one active PacketEvents ${packets}`)
      console.log(`PASS PacketEvents ${packets} loaded`)
    }
    if (scoreboard) {
      const loaded = [...gateway.read().matchAll(/Loaded plugin velocity-scoreboard-api (\S+)/ig)].map(match => match[1])
      assert.deepEqual(loaded, [scoreboard], `Expected exactly one VelocityScoreboardAPI ${scoreboard}`)
      assert.match(gateway.read(), /Successfully injected Scoreboard API/)
      console.log(`PASS VelocityScoreboardAPI ${scoreboard} injected`)
      if (scoreboard === '2.1.1' && gateway.read().includes('only supports up to 26.3')) {
        console.warn('LIMIT VelocityScoreboardAPI 2.1.1 only supports up to 26.3. Expect no scoreboard API for 26.4.')
      }
    }
    if (metaProbe) {
      const missing = gateway.read().match(/Can't load plugin meta due to missing dependency [\w-]+/i)
      if (missing) throw Error(`META BLOCKED: ${missing[0]}`)
      assert.match(gateway.read(), /Loaded plugin meta 5\.0\.0/i)
      assert.match(gateway.read(), /Loaded plugin universalauth 1\.0/i)
      await wait(() => gateway.read().includes('UniversalAuth enabled. state=READY') &&
        gateway.read().includes('Meta is managing nicknames through UniversalAuth'), 'Meta and UniversalAuth ready', 12000)
      const tables = pg.tables()
      console.log('Temporary tables', tables.join(', '))
      assert(tables.includes('ua_accounts') && tables.includes('flyway_schema_history'))
      assert.equal(pg.accounts(), '0')
      assert.match(gateway.read(), /Successfully applied 4 migrations/)
      console.log('PASS UniversalAuth READY, four migrations, empty accounts, no player login')
      console.log(gateway.read().match(/UniversalAuth enabled\. state=READY, Limbo protocols=[^,]+/)[0])
      console.log('PASS Meta loaded (no real accounts)')
    }
    checkErrors(gateway)
    console.log('PASS Velocity + TrChat 2.5.4 + TAB 6.2.0 + LuckPerms loaded')
    if (limbo) {
      assert.match(gateway.read(), candidate ? /Limbo protocols=1\.20\.\.26\.4,/ : /Limbo protocols=1\.20\.\.26\.3,/)
      assert.match(gateway.read(), /Highest supported version by the proxy: 26\.4 \(778\)/)
      const versions = limboVersion ? [limboVersion] : clients
      for (const v of versions) {
        const script = ['-B', path.join(__dirname, 'limbo.py'), run, String(gateway.child.pid), v]
        if (candidate) script.push('--candidate-778')
        await require('./mixed-process')(process.env.SHOTS_PYTHON || 'python3', script, { cwd: root, stdio: 'inherit', env: {
          PATH: process.env.PATH, HOME: run, TMPDIR: run, LANG: 'en_US.UTF-8'
        } }, wait, { timeout: 90000 })
        assert.equal(pg.accounts(), '0', 'Expected the temporary accounts table to remain empty')
        assert.doesNotMatch(gateway.read(), /\[server connection\]/i)
        console.log(`Checked ${v}: no accounts and no backend handoff`)
      }
      checkErrors(gateway)
    }
    if (authPlay) {
      assert.match(gateway.read(), current ? /Limbo protocols=1\.20\.\.26\.3,/ : /Limbo protocols=1\.20\.\.26\.4,/)
      const match = route || infPlay === '--inf-match'
      const enrollment = infPlay === '--inf-enroll' || match
      const players = match ? 2 : current || solo || enrollment ? 1 : 2
      const script = ['-B', path.join(__dirname, match ? 'competition_raid.py' : enrollment ? 'enroll.py' : 'auth_play.py'), run, String(gateway.child.pid), String(game.child.pid)]
      if (route) script.push(firstBay ? '--first-bay' : '--original')
      if (current) script.push(current)
      else if (extract) script.push('--extract')
      if (solo) script.push(solo.split('=')[1])
      if (infPlay && !enrollment) script.push(infPlay)
      let switches = 0
      const roster = path.join(run, 'game', 'enrolled.txt')
      // Keep the same isolated proxy, database and address for both sign-ins.
      const enrollmentWait = (check, label, timeout) => wait(async () => {
        if (check()) return true
        const restart = match && switches === 1 && fs.existsSync(path.join(run, 'game', 'restart'))
        if ((switches === 0 && fs.existsSync(roster)) || restart) {
          assert.equal(pg.accounts(), String(players))
          assert.equal(fs.readFileSync(local(roster), 'utf8').trim().split('\n').length, players)
          checkErrors(game)
          await stop(game)
          assert.equal(game.child.exitCode, 0)
          services.splice(services.indexOf(game), 1)
          fs.renameSync(game.log, path.join(run, 'game', restart ? 'first-match.log' : 'ordinary.log'))
          game = await startGame({ CRAFTOV_TOURNAMENT_ROSTER: roster,
            ...(match ? { CRAFTOV_CONTENT: route && !firstBay ? content : local(path.join(run, 'game', 'event-content')),
              CRAFTOV_GAME_CONFIG: local(path.join(run, 'game', 'event.yml')) } : {}) })
          switches++
          write(run, 'game/ready.tmp', String(game.child.pid))
          fs.renameSync(path.join(run, 'game/ready.tmp'), path.join(run, restart ? 'game/restarted' : 'game/ready'))
        }
        return false
      }, label, timeout)
      await require('./mixed-process')(process.env.SHOTS_PYTHON || 'python3', script, { cwd: root, stdio: 'inherit', env: {
        PATH: process.env.PATH, HOME: run, TMPDIR: run, LANG: 'en_US.UTF-8'
      } }, enrollment ? enrollmentWait : wait, match ? { timeout: 540000 } : {})
      if (enrollment) assert.equal(switches, match ? 2 : 1, 'Competition host transition missing')
      assert.equal(pg.accounts(), String(players), 'Unexpected number of temporary accounts after reconnect')
      for (const service of services) checkErrors(service)
      const connections = gateway.read().split('\n').filter(line => line.includes('[server connection]'))
      for (const status of ['connected', 'disconnected']) {
        const total = connections.filter(line => line.trimEnd().endsWith(` -> craftov-test has ${status}`)).length
        assert.equal(total, match ? 7 : enrollment ? 4 : 2 * players, `Unexpected backend ${status} count`)
        console.log(`Proxy backend ${status} count ${total}`)
      }
      console.log(players === 1 ? 'PASS single temporary account after authenticated play' : 'PASS two temporary accounts after authenticated play')
    }
    if (!probe) {
      assert.match(gateway.read(), /Loaded plugin craftov-bridge/i)
      await require('./social-clients')({ gateway, game, peer, withMeta, host, port, wait, tabProfile, sidebar, roles, gameLabels })
      if (mixed) {
        const python = process.env.SHOTS_PYTHON || 'python3'
        const args = ['-B', path.join(__dirname, 'mixed.py'), run, String(gateway.child.pid), String(game.child.pid), withMeta ? 'nickname' : 'fallback']
        await require('./mixed-process')(python, args, { cwd: root, stdio: 'inherit', env: {
          PATH: process.env.PATH, HOME: run, TMPDIR: run, LANG: 'en_US.UTF-8'
        } }, wait)
      }
      for (const service of services) checkErrors(service)
    }
  } finally {
    await require('./social-cleanup')({ run, services, stop, pg, authPlay, listeners })
    console.log('Stopped test services and released listeners')
  }
}
main().catch(e => { console.error(e.message.slice(0, 400)); process.exitCode = 1 })
