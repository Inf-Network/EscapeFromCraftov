"""One private graphical listener and five independent local sound sources."""
from itertools import product
import json
from pathlib import Path
import subprocess

import numpy as np

from audio_pcm import HEADER, RATE, check_header, match, references, require, write_clip

SPAWNS = ((13.5, 95.5), (15.5, 95.5), (39.5, 95.5), (73.5, 95.5), (103.5, 95.5), (103.5, 15.5))
BANDS = ('near', 'mid', 'far')
EXPECTED = ((0,), (0, 1), (1,), (1, 2), (2,))


def prepare(root, folder):
    # The flat lanes and the listener's yaw stay fixed. Only the temporary map changes.
    content = folder / 'content'
    (content / 'maps').mkdir(parents=True)
    subprocess.run(['cp', '-cR', root / 'build/world-content/templates', content], check=True)
    spawns = [dict(group=i + 1, x=x, z=z, y=65, yaw=180) for i, (x, z) in enumerate(SPAWNS)]
    layout = dict(id='proving', template='craftov_tpl_proving', spawns=spawns,
                  extracts=[dict(name='常驻', type='ALWAYS', x=8.5, y=65, z=95.5, radius=2, seconds=3)])
    (content / 'maps/proving.yml').write_text(json.dumps(layout, ensure_ascii=False))
    return dict(CRAFTOV_CONTENT=str(content), CRAFTOV_WAIT_SECONDS='5', CRAFTOV_LOCAL_SPAWN_SEED='96488',
                CRAFTOV_MAX_SQUADS=str(len(SPAWNS)))


def capture(run, server, session, wait, chat):
    folder, audio = run / 'server', run / 'mix.wav'
    marks = []
    inode = audio.stat().st_ino
    script = Path(__file__).with_name('peer-sources.js')
    with (run / 'sources.log').open('xb') as out:
        bots = subprocess.Popen(['node', script, str(server.pid), folder], stdout=out, stderr=subprocess.STDOUT)
        try:
            def await_marker(name, limit):
                wait(lambda: (folder / name).is_file() or bots.poll() is not None, name, limit)
                require(bots.poll() is None, 'Source process exited early, see sources.log')

            await_marker('ready', 30)
            session.cmd('cv queue proving NORMAL solo')
            wait(lambda: '已加入匹配' in chat(), 'listener queue', 8)
            (folder / 'queue').touch(exist_ok=False)
            wait(lambda: '行动 #' in chat(), 'listener raid', 25)
            for i in range(len(EXPECTED)):
                await_marker(f'event-{i}', 14)
                marks.append(audio.stat().st_size)
            require(bots.wait(12) == 0, 'Source process failed')
            marks.append(audio.stat().st_size)
            require(audio.stat().st_ino == inode, 'Peer wave reset')
            (run / 'peer-marks.json').write_text(json.dumps(marks))
            session.cmd('cv leave confirm')
            wait(lambda: '已放弃' in chat(), 'listener exit', 12)
        finally:
            if bots.poll() is None:
                bots.terminate()
                bots.wait(timeout=12)


def fit(mono, groups):
    # Different bands may share similar attacks. Fit the actual samples together at one
    # onset. Require positive, balanced contributions from both sides of a midpoint.
    n = round(RATE * .30)
    heads = [{name: clip[:n] for name, clip in group.items()} for group in groups]
    offsets = {name: match(mono, {name: clip}, 0, RATE)['offset_frames']
               for group in heads for name, clip in group.items()}
    best = None
    for names in product(*heads):
        waves = np.stack([group[name] for group, name in zip(heads, names)], axis=1)
        # Correlated source variants can push the two individual estimates one or
        # two samples apart. Fit their sum at a common onset without drifting a band.
        starts = {offsets[name] + delta for name in names for delta in range(-2, 3)}
        for at in sorted(t for t in starts if 0 <= t < RATE):
            target = mono[at:at + n]
            rms = float(np.sqrt(np.mean(target ** 2)))
            if rms <= .0005:
                continue
            weights, _, rank, _ = np.linalg.lstsq(waves, target, rcond=None)
            if rank != len(names) or min(weights) <= 0 or min(weights) < .8 * max(weights):
                continue
            predicted = (waves * weights).sum(axis=1)
            error = float(np.linalg.norm(target - predicted) / np.linalg.norm(target))
            if best is None or error < best['relative_error']:
                best = dict(offset=at, names=names, coefficients=weights.tolist(), relative_error=error, rms=rms)
    require(best is not None and best['relative_error'] < .10, 'Missing or unbalanced peer mix')
    return best


def analyse(run, pack):
    raw = (run / 'mix.wav').read_bytes()
    check_header(raw)
    marks = json.loads((run / 'peer-marks.json').read_text())
    require(len(marks) == len(EXPECTED) + 1, 'Missing peer input')
    tracks = references(None, pack, extra=tuple(('gun.k47.' + k, 1.) for k in BANDS))[2:]
    result = []
    for i, expected in enumerate(EXPECTED):
        start, end = marks[i] - round(.25 * RATE) * 4, marks[i + 1]
        require(HEADER <= start < end <= len(raw) and (start - HEADER) % 4 == (end - HEADER) % 4 == 0
                and end - start >= round(RATE * 2.55) * 4, 'Short peer recording')
        stereo = np.frombuffer(raw, '<i2', 2 * round(RATE * 2.5), start).reshape(-1, 2)
        write_clip(run / f'dist-{i}.wav', stereo)
        result.append(fit(stereo.mean(axis=1) / 32768., [tracks[k] for k in expected]))
    return result
