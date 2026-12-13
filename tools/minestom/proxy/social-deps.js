// Prepare TrChat's public Maven artifacts without allowing a network connection from Velocity.
const fs = require('node:fs')
const path = require('node:path')
const { execFile, execFileSync } = require('node:child_process')
const { promisify } = require('node:util')
const { createHash } = require('node:crypto')
const input = path.resolve(__dirname, '../../../build/social/input')
const plugin = path.join(input, 'TrChat-2.5.4.jar')
const env = execFileSync('unzip', ['-p', plugin, 'META-INF/taboolib/env.properties'], { encoding: 'utf8' })
const modules = ['common', 'common-env', 'common-util', 'common-legacy-api', 'common-platform-api', ...env.match(/^module=(.+)$/m)[1].split(',')]
const files = [
  ...modules.map(id => `io.izzel.taboolib:${id}:6.3.0-4bf7820`),
  ...['reflex', 'analyser'].map(id => `org.tabooproject.reflex:${id}:1.2.4`),
  ...['asm', 'asm-tree', 'asm-commons', 'asm-analysis', 'asm-util'].map(id => `org.ow2.asm:${id}:9.8`),
  ...['kotlin-stdlib', 'kotlin-stdlib-jdk7', 'kotlin-stdlib-jdk8', 'kotlin-stdlib-common'].flatMap(id => ['1.8.20', '1.7.20', '1.8.0'].map(v => `org.jetbrains.kotlin:${id}:${v}`)),
  'org.jetbrains.kotlinx:kotlinx-metadata-jvm:0.6.0', 'com.typesafe:config:1.4.2',
  'org.apache.logging.log4j:log4j-api:2.19.0', 'org.apache.logging.log4j:log4j-core:2.19.0', 'com.google.code.gson:gson:2.9.0', 'org.json:json:20220924',
  'org.jetbrains.kotlin:kotlin-stdlib-common:2.0.0-RC1', 'org.jetbrains.kotlin:kotlin-stdlib:2.0.0-RC1', 'org.jetbrains.kotlin:kotlin-metadata-jvm:2.0.0-RC1', 'org.jetbrains:annotations:24.0.0',
  'me.lucko:jar-relocator:1.7', 'com.guardsquare:proguard-base:7.4.2', 'com.guardsquare:proguard-core:9.1.1', 'com.guardsquare:proguard-core:9.1.3',
  'com.google.errorprone:error_prone_annotations:2.27.0', 'org.json:json:20211205', 'com.google.code.findbugs:jsr305:2.0.1',
  'com.google.code.gson:gson:2.8.0', 'org.apache.logging.log4j:log4j-api:2.8.1', 'com.google.guava:guava:21.0',
  'it.unimi.dsi:fastutil:7.1.0', ...['core', 'toml', 'json', 'yaml', 'hocon'].map(id => `com.electronwill.night-config:${id}:3.6.7`),
  'com.google.code.gson:gson:2.11.0', 'org.apache.commons:commons-pool2:2.11.1', 'com.zaxxer:HikariCP:4.0.3',
  'com.mojang:datafixerupper:4.0.26', 'com.typesafe:config:1.4.3',
  ...['asm', 'asm-tree', 'asm-commons', 'asm-analysis', 'asm-util'].map(id => `org.ow2.asm:${id}:7.3.1`),
  'net.md-5:bungeecord-chat:1.21-R0.4', 'net.md-5:bungeecord-dialog:1.21-R0.4', 'net.md-5:bungeecord-serializer:1.21-R0.4', 'org.postgresql:postgresql:42.7.9',
  'org.openjdk.nashorn:nashorn-core:15.4', 'redis.clients:jedis:4.2.3',
  'org.apache.commons:commons-lang3:3.5', 'org.slf4j:slf4j-api:2.0.8',
  'org.apache.commons:commons-jexl3:3.2.1', 'org.yaml:snakeyaml:2.6', ...['kotlin-stdlib', 'kotlin-stdlib-jdk8', 'kotlin-stdlib-jdk7'].map(id => `org.jetbrains.kotlin:${id}:2.4.10`), 'org.jetbrains:annotations:13.0'
]
async function download (spec, ext = 'jar') {
  const [group, id, version] = spec.split(':')
  const target = `${group.replaceAll('.', '/')}/${id}/${version}/${id}-${version}.${ext}`
  const file = path.join(input, 'libraries', target)
  fs.mkdirSync(path.dirname(file), { recursive: true })
  const repos = group === 'com.mojang' ? ['https://libraries.minecraft.net'] : group.includes('taboo') ? ['https://repo.tabooproject.org/repository/releases']
    : ['https://repo.maven.apache.org/maven2', 'https://maven.aliyun.com/repository/central']
  if (!fs.existsSync(file)) {
    for (const repo of repos) {
      const tmp = file + '.part'
      try {
        await promisify(execFile)('curl', ['-qfsSL', '--proto', '=https', '--max-time', '45', '--retry', '1', '-o', tmp, `${repo}/${target}`])
        if (ext === 'jar') await promisify(execFile)('unzip', ['-tq', tmp])
        fs.renameSync(tmp, file)
        break
      } catch (e) {
        if (repo === repos.at(-1)) throw e
      } finally { fs.rmSync(tmp, { force: true }) }
    }
  }
  // TabooLib's legacy resolver does not read the parent dependencyManagement in offline mode.
  if (id === 'log4j-core' && ext === 'pom') {
    const pom = fs.readFileSync(file, 'utf8').replace(/<artifactId>log4j-api<\/artifactId>\s*<\/dependency>/,
      `<artifactId>log4j-api</artifactId><version>${version}</version></dependency>`)
    fs.writeFileSync(file, pom)
  }
  fs.writeFileSync(file + '.sha1', createHash('sha1').update(fs.readFileSync(file)).digest('hex'))
}
async function worker () {
  while (files.length) {
    const next = files.shift()
    try { await download(next); if (!next.includes('taboo')) await download(next, 'pom') } catch (e) { console.error(next, e.message.slice(-140)); process.exitCode = 1 }
  }
}
Promise.all(Array.from({ length: 6 }, worker)).then(() => { if (!process.exitCode) console.log('Public TrChat libraries ready') })
