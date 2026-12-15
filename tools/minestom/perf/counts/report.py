"""Recompute #434 process windows and #456 server measurements from the six raw traces."""
import argparse
import hashlib
import json
import math
import runpy
import struct
import sys
from collections import Counter
from datetime import datetime
from pathlib import Path
from statistics import mean, median
from zipfile import ZipFile, ZipInfo, ZIP_DEFLATED

paired = runpy.run_path(str(Path(__file__).resolve().parents[1] / 'paired-report.py'))
require = paired['require']
# Two clocks, online players, entity count, then eight (signed world, x, y, z) tuples.
ROW = struct.Struct('>qq34i')
PHASES = ['empty', 'lobby', 'launch', 'raid']


def motion(rows):
    distances, moves = [], []
    small = jumps = 0
    for i in range(5, 36, 4):
        total = count = 0
        for a, b in zip(rows, rows[1:]):
            # The caller already proved that these players stay in the same world.
            delta = math.hypot(b[i] - a[i], b[i + 2] - a[i + 2])
            if delta > 1000:
                jumps += 1
            elif delta >= 10:
                count += 1
                total += delta
            elif delta:
                small += 1
        distances.append(round(total / 1000, 3))
        moves.append(count)
    return dict(blocks=distances, movementTicks=moves, meanBlocks=round(mean(distances), 3),
                playerSteps=sum(moves), tiny=small, jumps=jumps)


def group_ids(ids):
    return sorted(tuple(i for i, key in enumerate(ids) if key == value) for value in set(ids))


def phase(r, name, ticks):
    start, end = r['windows'][name]
    samples = r['launch'] if name == 'launch' else r['phases'][name]
    require(abs(end - start - (samples[-1][0] - samples[0][0])) <= 5, 'Wall clock vs ps')
    rows = [row for row in ticks if start <= row[0] < end]
    require(rows and ticks[0][0] < start < end <= ticks[-1][0], 'Trace does not bracket ' + name)
    players = [row[4::4] for row in rows]
    online = 0 if name == 'empty' else 8
    require(all(row[2] == online for row in rows), 'Online player count')
    active = [sum(i != 0 for i in ids) for ids in players]
    amounts = [row[3] for row in rows]
    require(all(amount >= count for amount, count in zip(amounts, active)), 'Missing player entities')
    result = dict(ms=end-start, ticks=len(rows), ticksPerSecond=round(len(rows)*1000/(end-start), 3),
                  online=online, activeMin=min(active), activeMax=max(active), playerTicks=sum(active),
                  raidPlayerTicks=sum(i > 0 for ids in players for i in ids),
                  entitiesMin=min(amounts), entitiesMean=round(mean(amounts), 2), entitiesMax=max(amounts))
    if name == 'launch':
        return result  # Includes entry cameras and world switches. No trajectory comparison here.
    require(min(active) == max(active) == online, 'Unexpected inactive player in ' + name)
    ids = players[0]
    require(all(row == ids for row in players), 'Changed world in ' + name)
    if name == 'empty':
        require(max(amounts) == 0, 'Unexpected occupied world')
        return result
    if name == 'lobby':
        require(len(set(ids)) == 1 and ids[0] < 0, 'Not one lobby')
    else:
        keys = r['raidKeys']
        require(min(ids) > 0 and sorted(Counter(ids).values()) == [4, 4], 'Expected two raids')
        require(group_ids(ids) == group_ids(keys) == sorted(tuple(sorted(int(n[-1]) for n in g))
                for g in r['groups']), 'Mismatch with saved seats')
    locations = r['lobby' if name == 'lobby' else 'entered']
    for i, entry in enumerate(locations):
        pos = rows[0][5 + 4*i:8 + 4*i]
        require(math.dist([x / 1000 for x in pos], entry['pos']) < 1, 'Different starting position')
    result['motion'] = motion(rows)
    if name == 'raid':
        require(min(result['motion']['blocks']) > .5, 'Stationary server player')
    return result


def inspect(r, data):
    require(hashlib.sha256(data).hexdigest() == r['trace'], 'Trace fingerprint')
    ticks = list(ROW.iter_unpack(data))
    require(ticks and all(a[0] <= b[0] and a[1] < b[1] for a, b in zip(ticks, ticks[1:])), 'Non-monotonic clocks')
    skew = max(abs((t[1]-ticks[0][1])/1e6 - (t[0]-ticks[0][0])) for t in ticks)
    require(skew < 10, 'JVM clock discontinuity')
    windows = r['windows']
    require(all(windows[a][1] < windows[b][0] for a, b in zip(PHASES, PHASES[1:])), 'Overlapping phases')
    for key, stamp in [('empty', 'startUtc'), ('raid', 'finishedUtc')]:
        epoch = datetime.fromisoformat(r[stamp].replace('Z', '+00:00')).timestamp() * 1000
        require(abs(windows[key][0 if key == 'empty' else 1] - epoch) < 1500, 'Wrong leg boundaries')
    require([x[1] for x in r['inputs']] == ['forward', 'back'] * 30, 'Wrong input sequence')
    errors = [abs(ms - windows['raid'][0] - i*500) for i, (ms, _) in enumerate(r['inputs'])]
    require(max(errors) < 100, 'Input timing drift')
    return dict(maxClockSkewMs=round(skew, 3), maxInputErrorMs=max(errors),
                **{name: phase(r, name, ticks) for name in PHASES})


def summarize(records, traces):
    result = paired['summarize'](records)
    require(len(traces) == len(records), 'Missing trace')
    for r, data, item in zip(records, traces, result['summaries']):
        item['server'] = inspect(r, data)
    for engine, stats in result['medians'].items():
        legs = [s['server'] for r, s in zip(records, result['summaries']) if r['target'] == engine]
        require(len({r['probe'] for r in records if r['target'] == engine}) == 1, 'Mixed probes')
        for name in PHASES:
            dest = stats.setdefault(name, {})
            for metric in ('ticks', 'ticksPerSecond', 'playerTicks', 'raidPlayerTicks', 'entitiesMean'):
                dest[metric] = median(leg[name][metric] for leg in legs)
            if name in ('lobby', 'raid'):
                for metric in ('meanBlocks', 'playerSteps'):
                    dest[metric] = median(leg[name]['motion'][metric] for leg in legs)
    return result


def collect(series, graphics=False):
    folders = list(map(Path, (series / 'legs').read_text().splitlines()))
    records, traces = [], []
    for folder in folders:
        record = json.loads((folder / 'record.json').read_text())
        log = (folder / 'host.log').read_text()
        record['compassWarnings'] = log.count('Unable to update craftov_compass')
        records.append(record)
        traces.append((folder / 'paired-ticks.bin').read_bytes())
    if graphics:
        paired['check_graphics'](records)
    result = summarize(records, traces)
    with ZipFile(series / 'paired-456.zip', 'w') as archive:
        for i, data in enumerate(traces):
            archive.writestr(ZipInfo(f'{i+1}.bin'), data, compress_type=ZIP_DEFLATED)
    (series / 'paired-456.json').write_text(json.dumps(result, indent=2, allow_nan=False) + '\n')
    return result


def verify(source, graphics=False):
    result = json.loads(source.read_text())
    if graphics:
        paired['check_graphics'](result['records'])
    with ZipFile(source.with_suffix('.zip')) as archive:
        require(archive.namelist() == [f'{i}.bin' for i in range(1, 7)], 'Wrong trace set')
        traces = [archive.read(file) for file in archive.namelist()]
    require(result == summarize(result['records'], traces), 'Published statistics mismatch')
    return result


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('source', type=Path)
    parser.add_argument('--graphics', action='store_true', help='Require both panels and the reticle in all three intervals')
    args = parser.parse_args()
    fn = collect if args.source.is_dir() else verify
    print(json.dumps(fn(args.source, args.graphics)['medians'], indent=2))
