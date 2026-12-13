// Test fixture only. Supply the original starter kit and a high-value item in a legal pocket.
const { createRequire } = require('node:module')
const { execFileSync } = require('node:child_process')
const path = require('node:path')
const fs = require('node:fs')
const fromBot = createRequire(path.resolve(__dirname, '../bot/package.json'))
const { nameToMcOfflineUUID } = fromBot('minecraft-protocol/src/datatypes/uuid')
const assert = require('node:assert/strict')

module.exports = function eligible (cwd, name, balance = 150000) {
  const dir = path.join(cwd, 'minestom-data', 'players')
  fs.mkdirSync(dir, { recursive: true })
  assert.equal(fs.realpathSync(dir), fs.realpathSync(cwd) + '/minestom-data/players')
  const uuid = nameToMcOfflineUUID(name)
  const source = path.resolve(__dirname, '../../src/main/resources')
  const loadout = JSON.parse(execFileSync('python3', ['-c', `
from pathlib import Path
import sys, json, yaml, uuid
source = Path(sys.argv[1])
items = yaml.safe_load((source/'items.yml').read_text())['items']
supply = yaml.safe_load((source/'config.yml').read_text())['starter']['loadout']
kit = {}
for slot, record in supply.items():
    parts = record.split(':')
    item = dict(id=parts[0], amount=int(parts[1]) if len(parts) > 1 else 1)
    if len(parts) > 2:
        item.update(uid=str(uuid.uuid4()), ammoType=parts[2], ammo=10)
    if 'durability' in items[parts[0]]: item['dura'] = items[parts[0]]['durability']
    kit[slot] = item
kit['5'] = dict(id='gramophone', amount=1)
print(json.dumps(kit))`, source], { encoding: 'utf8' }))
  const file = path.join(dir, uuid + '.json')
  fs.writeFileSync(file, JSON.stringify({ uuid, name, level: 10, receivedStarter: true, loadout, money: balance }), { flag: 'wx' })
  return file
}
