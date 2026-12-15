"""Audit the captured render-thread stream without starting a client."""
import hashlib
import json
import math
from pathlib import Path
import statistics
import struct
import sys

EXPECTED = {
    '1.8.1': 'f4289790f01401ce4dc9014efcc536d9ad9dc190793ebd05cf731c37253a9541',
    '1.8.2': '511cbcebe26ab94f8b43de78ea415caab969642bda249f4138cc80f5816c615d',
}


def require(condition, message):
    if not condition:
        raise ValueError(message)


def sample(events, cycles):
    require(all(k in (b'A', b'T', b'F') and math.isfinite(x) for k, t, x in events), 'bad trace')
    require(all(a[1] <= b[1] for a, b in zip(events, events[1:])), 'clock reversed')
    changes = [(t, x) for k, t, x in events if k == b'A']
    require(changes and abs(changes[0][1] - .1) < 1e-5, 'missing initial ability')
    changes = changes[1:]
    require(len(changes) == 2 * cycles, 'wrong number of ability packets')
    rows = []
    for i, (sent, speed) in enumerate(changes):
        narrow = i % 2 == 0
        require(abs(speed - (.2 if narrow else .1)) < 1e-5, 'unexpected step')
        origin, goal = (70., 52.5) if narrow else (52.5, 70.)
        if i:
            require(1.2e9 < sent - changes[i-1][0] < 1.8e9, 'unexpected step interval')
        previous = [x for k, t, x in events if k == b'F' and -200e6 <= t - sent < 0]
        require(len(previous) >= 3 and all(abs(x-origin) <= .01 for x in previous), 'unstable starting FOV')
        target = [t for k, t, x in events if k == b'T' and 0 <= t-sent < 1100e6 and abs(x-goal/70) < 1e-5]
        require(len(target) >= 15 and target[0]-sent < 150e6, 'missing or delayed tick target')
        start = target[0]
        require(all(abs(x-goal/70) < 1e-5 for k, t, x in events if k == b'T' and start <= t < sent+1100e6),
                'tick target changed during the hold')
        frames = [(t, x) for k, t, x in events if k == b'F' and 0 <= t-start < 1000e6]
        require(len(frames) >= 15 and frames[-1][0] - start > 900e6, 'missing world frames')
        gaps = [(b[0]-a[0])/1e6 for a, b in zip(frames, frames[1:])]
        require(max(gaps) < 250 and frames[0][0]-start < 150e6, 'transition crossed a long frame gap')
        progress = [(x-origin)/(goal-origin) for t, x in frames]
        require(all(-.001 <= f <= 1.001 for f in progress), 'FOV overshoot')
        require(all(a <= b+.001 for a, b in zip(progress, progress[1:])), 'non-monotonic transition')
        require(all(abs(x-goal) < .01 for t, x in frames if t-start >= 800e6), 'wrong final FOV')
        # Use the first observed world frame at or beyond 90%. Keep the previous sample
        # so the frame quantization is visible even when two runs have different FPS.
        hit = next(j for j, progress in enumerate(progress) if progress >= .9)
        require(hit > 0, 'no pre-threshold sample')
        time = frames[hit][0]
        rows.append(dict(direction='in' if narrow else 'out', packetToTargetMs=(start-sent)/1e6,
                         fromPacketMs=(time-sent)/1e6, fromTickMs=(time-start)/1e6,
                         precedingMs=(frames[hit-1][0]-start)/1e6, frameMs=statistics.median(gaps),
                         maxGapMs=max(gaps), finalDegrees=frames[-1][1],
                         curve=[[round((t-start)/1e6, 3), round(x, 5)] for t, x in frames if t-start <= 350e6]))
    return rows


def trial(folder):
    data = json.loads((folder / 'trial.json').read_text())
    require(data['sha256'] == EXPECTED[data['version']], 'candidate digest mismatch')
    raw = (folder / 'client/camera.bin').read_bytes()
    require(hashlib.sha256(raw).hexdigest() == data['trace'], 'trace changed')
    log = (folder / 'server.log').read_text()
    require('CAMERA failed' not in log and 'stopped successfully' in log, 'fixture did not finish')
    require([line for line in log.splitlines() if line.startswith('CAMERA ')] == ['CAMERA base 0.1'] +
            [f'CAMERA step {i+1} {(.2 if i % 2 == 0 else .1)}' for i in range(data['cycles']*2)] +
            [f"CAMERA done {data['cycles']*2}"], 'unexpected server steps')
    data['steps'] = sample(list(struct.iter_unpack('>cqf', raw)), data['cycles'])
    return data


def summary(runs):
    require(len({run['trace'] for run in runs}) == len(runs), 'duplicate trial')
    require(len({run['server'] for run in runs}) == 1, 'different server JARs')
    for fps, version in sorted({(r['fps'], r['version']) for r in runs}):
        for direction in ['in', 'out']:
            steps = [s for r in runs if (r['fps'], r['version']) == (fps, version)
                     for s in r['steps'] if s['direction'] == direction]
            medians = {name: round(statistics.median(s[name] for s in steps), 3)
                       for name in ['fromPacketMs', 'fromTickMs', 'precedingMs', 'frameMs', 'finalDegrees']}
            print(fps, version, direction, len(steps), medians, 'maxGapMs', round(max(s['maxGapMs'] for s in steps), 2))


if __name__ == '__main__':
    summary([trial(Path(arg)) for arg in sys.argv[1:]])
