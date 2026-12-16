"""Read one focus run without launching Minecraft. All timestamps use the client JVM clock."""
import hashlib
import json
import math
from pathlib import Path
from statistics import median
import struct
import sys

RECORD = struct.Struct('>cqf')


def require(condition, message):
    if not condition:
        raise ValueError(message)


def frames(trace, start, stop):
    # Never join a hand transform to a nearby projection from another renderLevel call.
    require(len(trace) % RECORD.size == 0, 'Truncated sample')
    rows, xs = [], []
    world = last = None
    for kind, t, value in RECORD.iter_unpack(trace):
        require(kind in (b'F', b'X', b'T', b'E') and math.isfinite(value), 'Invalid sample')
        require(last is None or t >= last, 'Clock reversed')
        last = t
        if kind == b'F':
            require(world is None, 'Unclosed world frame')
            world, xs = (t, value), []
        elif kind == b'X':
            require(world is not None or not start <= t <= stop, 'Orphan translation')
            xs.append((t, value))
        elif kind == b'E':
            require(world is not None or not start <= t <= stop, 'Frame has no world FOV')
            if world and start <= world[0] <= stop:
                require(value >= 1 and len(xs) == 1, f'Expected exactly one main-hand translation at {world[0]}')
                rows.append((world[0], xs[0][1], world[1], xs[0][0] - world[0], int(value)))
            world = None
    require(world is None or not start <= world[0] <= stop, 'Unclosed final world frame')
    require(rows and rows[0][0] <= start + 50e6 and rows[-1][0] >= stop - 50e6, 'Incomplete render interval')
    return rows


def channel(series, column):
    before = [r[column] for r in series if r[0] < 0]
    after = [r[column] for r in series if r[0] >= 800]
    require(len(before) >= 5 and len(after) >= 5, 'Missing endpoint samples')
    origin, goal = median(before), median(after)
    require(abs(goal - origin) > (.01 if column == 1 else 1), 'Missing focus transition')
    progress = [(r[0], (r[column] - origin) / (goal - origin)) for r in series]
    require(all(abs(p) < .02 for t, p in progress if t < 0) and
            all(abs(1 - p) < .02 for t, p in progress if t >= 800), 'Unstable endpoints')
    result = dict(start=origin, end=goal)
    # Include exact decimal thresholds after float subtraction (e.g. 70 to 57.4 degrees).
    for threshold in (10, 50, 90):
        j = next(j for j, (t, p) in enumerate(progress) if t >= 0 and p >= threshold / 100 - 1e-12)
        result[f't{threshold}Ms'] = progress[j][0]
        result[f'before{threshold}Ms'] = progress[j - 1][0]
    result['span10to90Ms'] = round(result['t90Ms'] - result['t10Ms'], 4)
    result['maxStep'] = round(max(abs(a[1]-b[1]) for a, b in zip(progress, progress[1:])), 5)
    result['intermediateFrames'] = sum(.01 < p < .99 for t, p in progress if t >= 0)
    return result, [p for _, p in progress]


def measure(trace, edges, cycles):
    require(cycles >= 3 and [action for action, _ in edges] == [1, 0] * cycles, 'Missing synthetic edges')
    intervals = [(b[1] - a[1]) / 1e6 for a, b in zip(edges, edges[1:])]
    require(all(1190 <= ms <= 1400 for ms in intervals), 'Unexpected hold or release interval')
    rows = frames(trace, edges[0][1] - 200_000_000, edges[-1][1] + 1_000_000_000)
    gaps = [(b[0] - a[0]) / 1e6 for a, b in zip(rows, rows[1:])]
    require(gaps and min(gaps) > 0 and median(gaps) <= 1000 / 60 and max(gaps) < 50, 'Insufficient sampling rate')
    steps = []
    for i, (action, edge) in enumerate(edges):
        series = [[round((t-edge)/1e6, 4), round(x, 7), round(fov, 5), round(delta/1e6, 4), layers]
                  for t, x, fov, delta, layers in rows if -180e6 <= t-edge <= 1000e6]
        x, xp = channel(series, 1)
        fov, fp = channel(series, 2)
        mismatch = [abs(a - b) for a, b in zip(xp, fp)]
        worst = mismatch.index(max(mismatch))
        require((fov['end'] < fov['start']) == bool(action), 'Unexpected FOV direction')
        require((x['end'] < x['start']) == bool(action), 'Unexpected right-hand direction')
        steps.append(dict(cycle=i // 2 + 1, direction='in' if action else 'out', x=x, fov=fov,
                          maxProgressGap=round(mismatch[worst], 5), maxProgressGapMs=series[worst][0],
                          extraLayerFrames=sum(r[4] > 1 for r in series if r[0] >= 0),
                          xMinusFov90Ms=round(x['t90Ms']-fov['t90Ms'], 4), curve=series))
    return dict(frames=len(rows), medianGapMs=round(median(gaps), 4), maxGapMs=round(max(gaps), 4),
                holdMs=intervals[::2], steps=steps,
                columns=['worldMsFromEdge', 'translationX', 'worldFov', 'xAfterWorldMs', 'mainLayers'])


def report(folder):
    metadata = json.loads((folder / 'trial.json').read_text())
    trace, edges = (folder / 'client/camera.bin').read_bytes(), (folder / 'edges.json').read_bytes()
    for blob, key in [(trace, 'traceSha256'), (edges, 'edgesSha256')]:
        require(hashlib.sha256(blob).hexdigest() == metadata[key], 'Changed ' + key)
    data = measure(trace, json.loads(edges), metadata['cycles'])
    print(metadata['version'], data['frames'], 'frames, median/max gaps (ms)', data['medianGapMs'], data['maxGapMs'])
    for step in data['steps']:
        print(step['cycle'], step['direction'], 'X/FOV T90 (ms)', step['x']['t90Ms'], step['fov']['t90Ms'],
              'X intermediate frames', step['x']['intermediateFrames'], 'max step', step['x']['maxStep'],
              'max X/FOV progress gap', step['maxProgressGap'], 'extra layers', step['extraLayerFrames'])
    return dict(metadata, **data)


if __name__ == '__main__':
    for path in sys.argv[1:]:
        report(Path(path))
