"""Replay an isolated practice scene using only the game framebuffer and its private WAV."""
import json
import re
import subprocess
import time

import numpy as np

from audio_pcm import HEADER, RATE, check_header, references, require, series_matches, write_clip

FPS = 30
SECONDS = 9
ACTIONS = ((.70, 'click', '1'), (1.80, 'mousedown', '1'), (2.18, 'mouseup', '1'),
           (3.10, 'mousedown', '3'), (4.24, 'mouseup', '3'), (4.90, 'key', 'q'),
           (7.45, 'key', '2'), (8.15, 'key', '1'))


def capture(session, run, chat):
    folder = run / 'frames'
    folder.mkdir()
    wave = run / 'mix.wav'
    inode = wave.stat().st_ino
    offset = len(chat())
    frames, actions, receipts = [], [], []
    start = time.monotonic()

    def clock():
        return time.monotonic() - start

    while clock() < SECONDS + .10:
        if len(actions) < len(ACTIONS) and clock() >= ACTIONS[len(actions)][0]:
            _, command, value = ACTIONS[len(actions)]
            before = clock()
            session.xdo(command, value)
            actions.append(dict(begin=before, end=clock(), command=command, value=value))
        index = len(frames)
        require(index < 500, 'Excessive frame count')
        before = clock()
        session.link.call(f'shot 0 {folder / (str(index) + ".png")}')
        after = clock()
        stat = wave.stat()
        require(stat.st_ino == inode and (not frames or stat.st_size >= frames[-1]['byte']), 'Wave reset')
        frames.append(dict(begin=before, end=after, byte=stat.st_size))
        hits = re.findall(r'\[CHAT\] 命中\S+ · 共 (\d+) 次', chat()[offset:])
        for hit in hits[len(receipts):]:
            receipts.append(dict(number=int(hit), time=clock(), byte=stat.st_size))
        # Bound the number of uncompressed framebuffers held by the asynchronous encoder.
        if index % 32 == 31:
            session.link.call('flush')
        time.sleep(max(0., before + 1 / 36 - clock()))
    session.link.call('flush')
    (run / 'timeline.json').write_text(json.dumps(dict(frames=frames, actions=actions, receipts=receipts), indent=2))
    print('Captured', len(frames), 'frames', receipts, flush=True)


def align(frames, raw):
    check_header(raw)
    # The monotonic clock and the real-time mixer run at the same speed. Estimate only
    # their constant offset, without stretching audio to hide a stall or a dropped frame.
    times = np.array([f['end'] for f in frames])
    positions = np.array([f['byte'] for f in frames])
    require(len(frames) >= 10 * SECONDS and 0 <= times[0] <= .2 and times[-1] >= SECONDS
            and np.all((np.diff(times) > 0) & (np.diff(times) <= .25)), 'Missing video interval')
    require(HEADER <= positions[0] and positions[-1] <= len(raw) and np.all(np.diff(positions) >= 0)
            and np.all((positions - HEADER) % 4 == 0), 'Invalid mixer offsets')
    origins = (positions - HEADER) // 4 - times * RATE
    origin = round(float(np.median(origins)))
    jitter = float(np.max(np.abs(origins - origin))) / RATE
    require(jitter <= .08, 'Mixer stalled or drifted')
    first = HEADER + 4 * origin
    require(HEADER <= first and first + 4 * SECONDS * RATE <= positions[-1], 'Incomplete clip')
    pcm = np.frombuffer(raw, '<i2', 2 * SECONDS * RATE, first).reshape(-1, 2)
    samples = np.arange(FPS * SECONDS) / FPS
    indices = np.argmin(np.abs(samples[:, None] - times), axis=1)
    return pcm, indices, dict(first_byte=first, captured=len(frames), used=len(set(indices)),
                             max_gap_ms=round(1000 * float(max(np.diff(times))), 2),
                             max_mixer_residual_ms=round(1000 * jitter, 2))


def check_events(timeline, pcm, first, refs):
    actions = timeline['actions']
    require(len(actions) == len(ACTIONS) and all((a['command'], a['value']) == (cmd, value)
            and at <= a['begin'] <= a['end'] < at + .35 for a, (at, cmd, value) in zip(actions, ACTIONS)),
            'Missed practice input')
    receipts = timeline['receipts']
    require(len(receipts) >= 3 and [e['number'] for e in receipts] == list(range(1, len(receipts) + 1))
            and actions[0]['begin'] <= receipts[0]['time'] < actions[1]['begin']
            and all(actions[1]['begin'] <= r['time'] <= actions[2]['end'] + .35 for r in receipts[1:]),
            'Expected one click, consecutive confirmations and a clean release')
    # Include both the initial click and the brief hold in the existing 2.3s analysis window.
    offset = RATE // 2
    anchors = [(e['byte'] - first) // 4 - offset for e in receipts]
    events, extra = series_matches(pcm[offset:].mean(axis=1) / 32768., refs, anchors)
    require(extra['correlation'] < .40, 'Additional confirmation in the input window')
    for event in events:
        primary, confirm = event['primary'], event['confirm']
        require(primary['correlation'] >= .25 and confirm['correlation'] >= .40
                and abs(primary['offset_frames'] - confirm['offset_frames']) <= .10 * RATE,
                'Missing mixed input or confirmation')
    return [round((offset + e['confirm']['offset_frames']) * 1000 / RATE, 1) for e in events]


def export(run, cache, pack):
    timeline = json.loads((run / 'timeline.json').read_text())
    pcm, indices, report = align(timeline['frames'], (run / 'mix.wav').read_bytes())
    report['confirmation_ms'] = check_events(timeline, pcm, report['first_byte'], references(cache, pack))
    write_clip(run / 'practice.wav', pcm)
    command = ['ffmpeg', '-nostdin', '-n', '-v', 'error', '-xerror', '-threads', '2', '-f', 'image2pipe',
               '-framerate', str(FPS), '-c:v', 'png', '-i', 'pipe:0', '-i', 'practice.wav', '-c:v', 'libx264',
               '-threads', '2', '-preset', 'veryfast', '-crf', '15', '-pix_fmt', 'yuv420p', '-c:a', 'aac',
               '-b:a', '192k', '-movflags', '+faststart', 'practice.mp4']
    with subprocess.Popen(command, cwd=run, stdin=subprocess.PIPE) as encoder:
        for index in indices:
            encoder.stdin.write((run / 'frames' / f'{index}.png').read_bytes())
        encoder.stdin.close()
        require(encoder.wait(timeout=60) == 0, 'Video encoding failed')
    info = subprocess.check_output(['ffprobe', '-v', 'error', '-show_streams', '-of', 'json', run / 'practice.mp4'])
    video, audio = json.loads(info)['streams']
    require((video['codec_name'], video['width'], video['height'], int(video['nb_frames'])) ==
            ('h264', 1280, 720, len(indices)) and (audio['codec_name'], audio['channels']) == ('aac', 2)
            and all(abs(float(s['duration']) - SECONDS) < 1 / FPS for s in (audio, video)), 'Bad export')
    return report
