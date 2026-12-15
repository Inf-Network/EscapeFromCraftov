"""Read `jfr print --json` on stdin. Pass server.log to exclude JVM and server startup."""
import json
import re
import sys
from collections import Counter
from datetime import datetime
from pathlib import Path

start = None
if len(sys.argv) == 2:
    rows = Path(sys.argv[1]).read_text().splitlines()
    start = int(next(row for row in rows if row.startswith('tick ')).split()[1])

weights = Counter()
samples = Counter()
reads = Counter()
for event in json.load(sys.stdin)['recording']['events']:
    values = event['values']
    if start is not None:
        # Python 3.9 supports 3 or 6 fractional digits. Keep the offset and truncate to milliseconds.
        stamp = re.sub(r'\.(\d+)', lambda m: '.' + (m[1] + '000')[:3], values['startTime']).replace('Z', '+00:00')
        if datetime.fromisoformat(stamp).timestamp() * 1000 < start:
            continue
    if event['type'] == 'jdk.FileRead':
        path = values.get('path') or ''
        if path.endswith('.yml'):
            reads[Path(path).name] += 1
        continue
    frames = (values['stackTrace'] or {}).get('frames', [])
    methods = {frame['method']['type']['name'] + '.' + frame['method']['name'] for frame in frames}
    for method in methods:
        if event['type'] == 'jdk.ObjectAllocationSample':
            weights[method] += values['weight']
        elif event['type'] == 'jdk.ExecutionSample':
            samples[method] += 1

for suffix in ['entity/Entity.tick', 'entity/Entity.movementTick', 'entity/Entity.touchTick',
               'entity/Entity.synchronizePosition', 'instance/InstanceContainer.retrieveChunk',
               'thread/TickSchedulerThread.waitUntilNextTick', 'TickPacer.awaitNext', 'org/yaml/snakeyaml/Yaml.load',
               'Game.launch', 'encounter/Actions.<init>', 'loot/Crates.<init>',
               'world/Terrain.loadChunk', 'world/Terrain.decode', 'world/RegionTags.read',
               'network/player/PlayerSocketConnection.flushSync', 'net/kyori/adventure/nbt/BinaryTagReaderImpl.read']:
    if suffix.startswith(('org/', 'net/kyori/')):
        name = suffix
    elif suffix.startswith(('Game.', 'TickPacer.', 'encounter/', 'loot/', 'world/')):
        name = 'net/infnetwork/snowball/craftov/minestom/' + suffix
    else:
        name = 'net/minestom/server/' + suffix
    print(f'{suffix}: {weights[name] / 2**20:.2f} MiB, {samples[name]} samples')
print('YAML file read events:', dict(reads))
