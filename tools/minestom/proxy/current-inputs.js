// Files observed on the group proxy. No deployment settings or account data are test inputs.
const assert = require('node:assert/strict')
const path = require('node:path')

const binaries = {
  'velocity-4.2.1-SNAPSHOT-36.jar': '62a06a6bbf3c48b72473ac64a1bdea38e940b82780a99998e83b42d34022b42c',
  'LuckPerms-Velocity-5.5.71.jar': 'a3ac92ef4e29fd87a4d706dc92445fd946f1caf1d33526ca18422a62554fa18a',
  'PackBridge-0.1.0.jar': 'f1f8426256a4e7cc07d2bdcb6f7b62aba6707f2c32043d672c24bd2e2d3f0ab7',
  'Meta-5.0.0-SNAPSHOT-all.jar': '37424a5f918a2ee7a9540ce30e6a40df832273b6f381e4f00a7b5f02ddcd21b7',
  'TAB.v6.2.0.jar': 'f94331947134242efa478b9b9bf04b29e37861721dee58c32b7ea57779aa735e',
  'TrChat-2.5.4.jar': '8df2b9814ae5b33dd01ba48173426387e5672be4ac3b6dc9fb0e8c5c07cd1b14',
  'UniversalAuth-1.0-SNAPSHOT-all.jar': '2b0f4f861c2a21490ee8e9d6691cdb4a52cf2981975854a9b889537370eba970',
  'VelocityScoreboardAPIv.2.1.1.jar': '1235ec12f52796ea14520c4d7781c32532ddf9e8ee2ef0e39333b162eda560ce',
  'packetevents-velocity-2.14.0.jar': '0772f64b51aaf79132c76bb1503707ea0d35433713d5312e67401eaa599d271b'
}

function verify (velocity, jars, adapter, digest) {
  const files = [velocity, ...jars.filter(f => f !== adapter)]
  assert.equal(jars.filter(f => f === adapter).length, adapter ? 1 : 0)
  assert.deepEqual(files.map(f => path.basename(f)).sort(), Object.keys(binaries).sort())
  for (const file of files) assert.equal(digest(file), binaries[path.basename(file)], path.basename(file))
}

module.exports = { binaries: Object.freeze(binaries), verify }
