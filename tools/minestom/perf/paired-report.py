"""Collect separate JVM runs, or verify the published paired measurements without a server."""
import json
import math
import re
import sys
from datetime import datetime
from pathlib import Path
from statistics import mean, median

ORDER = ['paper', 'minestom', 'minestom', 'paper', 'paper', 'minestom']
WINDOWS = {'empty': 10, 'lobby': 30, 'raid': 30}


def require(test, message):
    if not test:
        raise ValueError(message)


def window(points, seconds):
    require(len(points) == seconds + 1, 'Incomplete window')
    for i, (ms, rss, cpu) in enumerate(points):
        require(abs(ms - i * 1000) < 500 and rss > 0 and math.isfinite(cpu), 'Bad ps sample')
        if i:
            require(ms > points[i-1][0] and cpu >= points[i-1][2], 'Clock or CPU regression')
    rss = [p[1] / 1024 for p in points]
    elapsed = (points[-1][0] - points[0][0]) / 1000
    cpu = points[-1][2] - points[0][2]
    return dict(elapsedSec=round(elapsed, 3), cpuSec=round(cpu, 2), cpuPct=round(cpu * 100 / elapsed, 2),
                rssMeanMiB=round(mean(rss), 2), rssMinMiB=round(min(rss), 2), rssMaxMiB=round(max(rss), 2))


def check_graphics(records):
    require(len(records) == len(ORDER) and all('graphicFrames' in r and 'graphicWindows' in r for r in records),
            'Expected six segmented HUD runs')
    for r in records:
        check_run(r)


def check_run(r):
    require(r['mode'] == 'measure' and re.fullmatch('[0-9a-f]{10}', r['tag']), 'Invalid run')
    if 'graphicFrames' in r:
        frames = r['graphicFrames']
        require(isinstance(frames, list) and len(frames) == 8, 'Missing HUD viewers')
        for frame in frames:
            require(isinstance(frame, dict) and set(frame) == {'titles', 'panels', 'reticles'} and
                    all(type(n) is int and n > 0 for n in frame.values()) and
                    max(frame.values()) == frame['titles'], 'Missing graphic HUD')
    if 'graphicWindows' in r:
        parts = r['graphicWindows']
        require('graphicFrames' in r and isinstance(parts, list) and len(parts) == 8, 'Missing HUD intervals')
        for counts, frame in zip(parts, r['graphicFrames']):
            require(isinstance(counts, list) and len(counts) == 3 and
                    all(type(n) is int and n > 0 for n in counts), 'Empty HUD interval')
            require(frame['panels'] + frame['reticles'] - frame['titles'] <= sum(counts) <=
                    min(frame['panels'], frame['reticles']), 'Inconsistent HUD totals')
    names = [f"pb{r['tag']}{i}" for i in range(8)]
    require([len(g) for g in r['groups']] == [4, 4] and sorted(sum(r['groups'], [])) == names, 'Raid membership')
    for k in ('lobby', 'entered', 'maxDisplacement', 'finalPositions'):
        require(len(r[k]) == 8, k)
    for entry in r['lobby']:
        require(entry['packs'] == [r['packHash']] and math.dist(entry['pos'], [.5, 65, 18.5]) < 3, 'Lobby/pack')
    for group in r['groups']:
        members = [r['entered'][names.index(name)] for name in group]
        require(all(p['mode'] == 'adventure' for p in members), 'Entry cinematic still active')
        require(sorted(p['pos'][0] for p in members) == [13.5, 43.5, 73.5, 103.5] and
                all(p['pos'][1:] == [65, 95.5] for p in members), 'Unexpected proving spawns')
    require(min(r['maxDisplacement']) > .5, 'Stationary client')
    start, end = r['launch']
    require(end[0] > start[0] and end[2] >= start[2], 'Invalid launch interval')
    return dict(launchMs=round(end[0] - start[0], 2), launchCpuSec=round(end[2] - start[2], 2),
                **{k: window(r['phases'][k], seconds) for k, seconds in WINDOWS.items()})


def summarize(records):
    require([r['target'] for r in records] == ORDER, 'Need three complete pairs in planned order')
    require(len({('graphicFrames' in r, 'graphicWindows' in r) for r in records}) == 1, 'Mixed graphics measurements')
    for key in ('java', 'os', 'jvm', 'build', 'terrain', 'terrainFiles', 'pack', 'packHash', 'mineflayer', 'node'):
        require(all(r[key] == records[0][key] for r in records), f'Different {key}')
    require(len({r['tag'] for r in records}) == 3 and all(a['tag'] == b['tag'] for a, b in
            zip(records[::2], records[1::2])), 'Missing or reused pair')
    for a, b in zip(records, records[1:]):
        require(datetime.fromisoformat(a['finishedUtc'].replace('Z', '+00:00')) <
                datetime.fromisoformat(b['startUtc'].replace('Z', '+00:00')), 'Overlapping windows')
    summaries = [check_run(r) for r in records]
    result = {}
    for engine in ('paper', 'minestom'):
        selected = [i for i, r in enumerate(records) if r['target'] == engine]
        require(all(records[i]['jars'] == records[selected[0]]['jars'] for i in selected), 'Mixed jars')
        values = [summaries[i] for i in selected]
        stat = {key: median(v[key] for v in values) for key in ('launchMs', 'launchCpuSec')}
        for k in WINDOWS:
            stat[k] = {metric: median(v[k][metric] for v in values) for metric in ('rssMeanMiB', 'cpuPct', 'cpuSec')}
        result[engine] = stat
    return {'medians': result, 'summaries': summaries, 'records': records}


if __name__ == '__main__':
    source = Path(sys.argv[1])
    if source.is_dir():
        records = [json.loads((Path(d) / 'record.json').read_text()) for d in (source / 'legs').read_text().splitlines()]
        print(json.dumps(summarize(records), indent=2, allow_nan=False))
    else:
        data = json.loads(source.read_text())
        require(summarize(data['records']) == data, 'Published summaries do not match samples')
        print(json.dumps(data['medians'], indent=2))
