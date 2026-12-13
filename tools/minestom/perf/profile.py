"""Read `jfr print --json` from stdin. Weights are estimates and inclusive stacks overlap."""
import json
import sys
from collections import Counter

weights = Counter()
samples = Counter()
for event in json.load(sys.stdin)['recording']['events']:
    values = event['values']
    frames = (values['stackTrace'] or {}).get('frames', [])
    methods = {frame['method']['type']['name'] + '.' + frame['method']['name'] for frame in frames}
    for method in methods:
        if method.startswith('net/minestom/server/'):
            if event['type'] == 'jdk.ObjectAllocationSample':
                weights[method] += values['weight']
            elif event['type'] == 'jdk.ExecutionSample':
                samples[method] += 1
for suffix in ['entity/Entity.tick', 'entity/Entity.movementTick', 'entity/Entity.touchTick',
               'instance/InstanceContainer.retrieveChunk', 'thread/TickSchedulerThread.waitUntilNextTick']:
    name = 'net/minestom/server/' + suffix
    print(f'{suffix}: {weights[name] / 2**20:.2f} MiB, {samples[name]} samples')
