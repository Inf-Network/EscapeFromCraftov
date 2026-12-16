"""Replay an isolated practice scene using only the game framebuffer and its private WAV."""
import json
import subprocess
import time

import numpy as np
from practice_trace import observe

from audio_pcm import (HEADER, HEAD_FRAMES, RATE, check_header, match, receipt_frame, references, require, series_matches,
                       subtract, unexpected, write_clip)

FPS = 30
SECONDS = 9
SAMPLES = RATE * SECONDS
LATE = round(2.8 * RATE)
VIDEO_CUES = (('gun.ads', 1.), ('gun.reload_done', 1.))
# Leave time for the completion cue before switching slots. The old timing sometimes
# interrupted the action. Keep the original schedule readable for offline audits.
ACTIONS = ((.70, 'click', '1'), (1.80, 'mousedown', '1'), (2.18, 'mouseup', '1'),
           (3.10, 'mousedown', '3'), (4.24, 'mouseup', '3'), (4.90, 'key', 'q'),
           (8.00, 'key', '2'), (8.50, 'key', '1'))
OLD_ACTIONS = ACTIONS[:-2] + ((7.45, 'key', '2'), (8.15, 'key', '1'))


def capture(session, run):
    folder = run / 'frames'
    folder.mkdir()
    wave = run / 'mix.wav'
    inode = wave.stat().st_ino
    frames, actions = [], []
    start = time.monotonic()

    def clock():
        return time.monotonic() - start

    with observe(run, start) as receipts:
        while clock() < SECONDS + .30:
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
            # Bound the number of uncompressed framebuffers held by the asynchronous encoder.
            if index % 32 == 31:
                session.link.call('flush')
            time.sleep(max(0., before + 1 / 36 - clock()))
    session.link.call('flush')
    (run / 'timeline.json').write_text(json.dumps(dict(frames=frames, actions=actions, receipts=receipts), indent=2))
    print('Captured', len(frames), 'frames', receipts, flush=True)


def align(frames, raw, guard=0):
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
    require(HEADER <= first and first + 4 * SAMPLES <= positions[-1], 'Incomplete clip')
    # Older timelines stop before the post-roll, but the same JVM continues mixing
    # until shutdown. Read whole recorded frames only, never synthesize padding.
    require(first + 4 * (SAMPLES + guard) <= len(raw), 'Missing video post-roll')
    pcm = np.frombuffer(raw, '<i2', 2 * (SAMPLES + guard), first).reshape(-1, 2)
    samples = np.arange(FPS * SECONDS) / FPS
    indices = np.argmin(np.abs(samples[:, None] - times), axis=1)
    return pcm, indices, dict(first_byte=first, captured=len(frames), used=len(set(indices)),
                             max_gap_ms=round(1000 * float(max(np.diff(times))), 2),
                             max_mixer_residual_ms=round(1000 * jitter, 2))


def post_roll(refs):
    # Late input uses the same 70 ms attack as the receipt checks. Confirmations use
    # the entire reference, even for an onset on the last sample of the exported clip.
    primary = min(HEAD_FRAMES, max(map(len, refs[0].values())))
    return max(primary, max(map(len, refs[1].values()))) - 1


def rms(pcm):
    return float(np.sqrt(np.mean((pcm / 32768.) ** 2)))


def check_events(timeline, pcm, first, refs):
    actions = timeline['actions']
    require(len(actions) == len(ACTIONS) and any(
        all((a['command'], a['value']) == (cmd, value) and at <= a['begin'] <= a['end'] < at + .35
            for a, (at, cmd, value) in zip(actions, plan)) for plan in (ACTIONS, OLD_ACTIONS)),
        'Missed practice input')
    receipts = timeline['receipts']
    require(len(receipts) >= 3 and [e['number'] for e in receipts] == list(range(1, len(receipts) + 1))
            and actions[0]['begin'] <= receipts[0]['time'] < actions[1]['begin']
            and all(actions[1]['begin'] <= r['time'] <= actions[2]['end'] + .35 for r in receipts[1:]),
            'Expected one click, consecutive confirmations and a clean release')
    require(len(pcm) >= SAMPLES + post_roll(refs), 'Missing video post-roll')
    clip = pcm[:SAMPLES]
    overall = rms(clip)
    late = rms(clip[round(2.9 * RATE):])
    require(overall > .001, 'Low stereo RMS in practice clip')
    require(late > .001, 'Low stereo RMS after 2.9 seconds')
    mono = pcm.mean(axis=1) / 32768.
    anchors = [receipt_frame(e, first) for e in receipts]
    require(all(RATE // 2 <= a < LATE for a in anchors), 'Receipt outside input window')
    events, extra = series_matches(mono, refs[:2], anchors, frames=SAMPLES,
                                   server=all(e.get('source') == 'server' for e in receipts))
    require(extra['correlation'] < .40, 'Additional confirmation in practice clip')
    for event in events:
        primary, confirm = event['primary'], event['confirm']
        for cue in (primary, confirm):
            start = cue['offset_frames']
            require(rms(clip[start:start + round(.07 * RATE)]) > .001, 'Low stereo RMS in practice event')
        require(primary['correlation'] >= .25 and confirm['correlation'] >= .40
                and abs(primary['offset_frames'] - confirm['offset_frames']) <= .10 * RATE,
                'Missing mixed input or confirmation')

    # Use the observed input times. Local energy is necessary because normalized
    # correlation alone can accept a nearly silent copy of the correct cue.
    report = dict(primary_ms=[round(e['primary']['offset_frames'] * 1000 / RATE, 1) for e in events],
                  confirmation_ms=[round(e['confirm']['offset_frames'] * 1000 / RATE, 1) for e in events],
                  stereo_rms=overall, late_rms=late, extra_confirmation=extra)
    for label, choices, start, stop in (
            ('focus', refs[2], actions[3]['begin'], actions[3]['end'] + .50),
            ('restored', refs[3], actions[5]['begin'] + 2.25, actions[5]['end'] + 3.05)):
        cue = match(mono, choices, round(start * RATE), round(stop * RATE))
        pos = cue['offset_frames']
        level = rms(clip[pos:pos + len(choices[cue['asset']])])
        require(cue['correlation'] >= .85 and level > .001,
                f"Missing {label} cue in practice clip (correlation {cue['correlation']:.3f}, RMS {level:.6f})")
        report[label] = dict(cue, rms=level)
        subtract(mono, choices, cue)

    # Exclude the two known later cues before looking for another input onset.
    heads = {k: v[:HEAD_FRAMES] for k, v in refs[0].items()}
    stray = unexpected(mono[LATE:], heads, floor=.005, frames=SAMPLES - LATE)
    stray['offset_frames'] += LATE
    require(stray['correlation'] < .40, 'Unexpected input after the practice series')
    report['late_input'] = stray
    return report


def inspect_recording(run, cache, pack):
    timeline = json.loads((run / 'timeline.json').read_text())
    refs = references(cache, pack, extra=VIDEO_CUES)
    pcm, indices, report = align(timeline['frames'], (run / 'mix.wav').read_bytes(), post_roll(refs))
    report.update(check_events(timeline, pcm, report['first_byte'], refs))
    return pcm[:SAMPLES], indices, report


def export(run, cache, pack):
    pcm, indices, report = inspect_recording(run, cache, pack)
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
