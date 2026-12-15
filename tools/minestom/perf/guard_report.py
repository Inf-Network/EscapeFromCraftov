"""Summarize a local `node tools/minestom/perf/run.js memory baseline --guards` trace.

Run with python3 -B tools/minestom/perf/guard_report.py tools/minestom/perf/guards-639/*.json
or pass build/raid-baseline-*/guards.json from a fresh observation.
The server samples every tick and emits cumulative values every 20 ticks, plus the
first range hit. The driver indexes incoming events by the last observed tick count.
This report never decides acceptance or changes the memory benchmark's retry policy.
"""
import json
from pathlib import Path
import sys


def summarize(trace):
    start, moving, end = (trace[key] for key in ('begin', 'moving', 'end'))
    assert start < moving < end
    spawns, bodies, samples = [], set(), []
    for tick, kind, *values in trace['server']:
        assert start <= tick <= end
        if kind == 'spawn':
            spawns.append(tuple(map(int, values)))
        elif kind == 'body':
            bodies.add(int(values[0]))
        else:
            assert kind == 'sample'
            samples.append((tick, *map(float, values)))
    assert len(spawns) == 8 and all(group > 0 for group, *_ in spawns)
    assert samples and len({s[3] for s in samples}) == 1
    tick, observed, full, time, radius, nearest, far, nearest_far, inside, loaded, count, viewers = samples[-1]
    assert 0 < full <= observed and 0 <= loaded <= inside <= observed and count <= len(bodies)
    assert moving <= tick <= end and end - tick <= 20, 'missing final server interval'
    events, packets = trace['events'], trace['packets']
    assert all(start <= t <= end and 0 <= bot < 8 for t, bot, _ in events + packets)
    visible = {entity for _, _, entity in events}
    packet_ids = {entity for _, _, entity in packets}
    assert len(visible) == trace['visible']
    origin = min(row[0] for row in trace['server'] if row[1] == 'spawn')
    def first(rows):
        return min((row[0] - origin for row in rows), default=None)
    return dict(clock=int(time), night=time == 18000, groups=sorted(row[0] for row in spawns),
                ticksFromFirstSpawn=dict(serverBody=first(row for row in trace['server'] if row[1] == 'body'),
                                         packet=first(packets), client=first(events), movement=moving - origin, end=end - origin),
                viewDistances=sorted(set(row[1:] for row in spawns)),
                sampleTicks=int(observed), eightPlayerTicks=int(full), trailingTicks=end - tick,
                minDistance=[nearest, nearest_far], activationRadius=[radius, far],
                ticksInRange=int(inside), ticksInLoadedRange=int(loaded),
                serverBodies=len(bodies), peakViewersPerBody=int(viewers),
                spawnPackets=len(packets), clientEvents=len(events), visibleGuards=len(visible),
                bodiesWithoutPacket=len(bodies - packet_ids), packetsWithoutBody=len(packet_ids - bodies),
                sameClientDeliveries=sorted(packets) == sorted(events),
                guardsBeforeMovement=len({entity for t, _, entity in events if t < moving}))


if __name__ == '__main__':
    if len(sys.argv) < 2:
        raise SystemExit(__doc__)
    for filename in sys.argv[1:]:
        path = Path(filename)
        print(path, json.dumps(summarize(json.loads(path.read_text()))))
