"""Offline analysis of the private Wave File Writer stream. No host audio APIs."""
import hashlib
import io
import json
import struct
import wave
import zipfile

import numpy as np
from PIL import Image, ImageDraw, ImageFont
from scipy.signal import correlate, find_peaks
import soundfile as sf

RATE = 44100
FRAMES = round(RATE * 2.3)
HEAD_FRAMES = round(RATE * .07)
MIN_PRIMARY = .25
HEADER = 68
# Packed cue variants are chosen independently by the real game. Test every declared variant.
PACKED = (('gun.k47.fp', 1.), ('hit.body', 1.))
PLAIN = (('entity.firework_rocket.blast', 1.6), ('entity.experience_orb.pickup', 1.3))


def require(ok, message):
    if not ok:
        raise ValueError(message)


def check_header(raw):
    # A stopped JVM can leave the two provisional 0xffffffff lengths in WAVE_FORMAT_EXTENSIBLE.
    # Use only whole frames witnessed on disk while the client was still running.
    require(raw[:4] == b'RIFF' and raw[8:16] == b'WAVEfmt ' and raw[60:64] == b'data', 'Missing wave header')
    fields = struct.unpack_from('<IHHIIHHHHI', raw, 16)
    require(fields == (40, 65534, 2, RATE, RATE * 4, 4, 16, 22, 16, 3)
            and raw[44:60] == bytes.fromhex('0100000000001000800000aa00389b71'), 'Expected stereo PCM16')


def segments(raw, marks, guard=0):
    check_header(raw)
    spans = {}
    pairs = [('quiet', 'confirmed'), ('confirmed', 'input'), ('input', 'end')]
    if 'series' in marks or 'series_end' in marks:
        require(marks['series'] >= marks['end'], 'Overlapping practice sessions')
        pairs.append(('series', 'series_end'))
    for key, stop in pairs:
        a, b = marks[key], marks[stop]
        require(HEADER <= a < b <= len(raw) and (a - HEADER) % 4 == (b - HEADER) % 4 == 0,
                'Bad or truncated wave offset')
        count = FRAMES if key == 'quiet' else FRAMES + guard
        require(a + 4 * count <= b, 'Not enough independent PCM at ' + key)
        spans[key] = np.frombuffer(raw, '<i2', 2 * count, a).reshape(count, 2)
    return spans


def references(cache, pack, *, extra=()):
    def asset(name):
        digest = index['objects']['minecraft/' + name]['hash']
        blob = (cache / 'assets/objects' / digest[:2] / digest).read_bytes()
        require(hashlib.sha1(blob).hexdigest() == digest, 'Changed cached asset ' + name)
        return blob

    def decode(bank, read, cues):
        result = []
        for event, pitch in cues:
            choices = {}
            for entry in bank[event]['sounds']:
                name = entry if isinstance(entry, str) else entry['name']
                key = 'sounds/' + name.removeprefix('craftov:') + '.ogg'
                pcm, rate = sf.read(io.BytesIO(read(key)), always_2d=True)
                mono = pcm.mean(axis=1)
                choices[name] = np.interp(np.arange(0, len(mono), pitch * rate / RATE), np.arange(len(mono)), mono)
            require(choices, 'Missing cue ' + event)
            result.append(choices)
        return result

    if pack is not None:
        with zipfile.ZipFile(pack) as archive:
            def read(name):
                return archive.read('assets/craftov/' + name)
            return decode(json.loads(read('sounds.json')), read, PACKED + extra)
    meta = json.loads((cache / 'versions/1.21.11/1.21.11.json').read_text())['assetIndex']
    data = (cache / 'assets/indexes' / (meta['id'] + '.json')).read_bytes()
    require(hashlib.sha1(data).hexdigest() == meta['sha1'], 'Changed asset index')
    index = json.loads(data)
    return decode(json.loads(asset('sounds.json')), asset, PLAIN)


def match(mono, choices, start=0, stop=RATE // 2):
    # Positive evidence must start promptly, or within its own receipt window.
    best = None
    for name, ref in choices.items():
        require(0 < len(ref) <= len(mono) and np.isfinite(ref).all(), 'Invalid reference ' + name)
        ref = ref - ref.mean()
        norm = float(np.linalg.norm(ref))
        require(norm > 0, 'Silent reference ' + name)
        scores = correlate(mono[start:stop + len(ref) - 1], ref, mode='valid', method='fft')
        pos = int(np.argmax(scores))
        window = mono[start + pos:start + pos + len(ref)]
        score = float(scores[pos] / max(1e-12, norm * np.linalg.norm(window - window.mean())))
        if best is None or score > best['correlation']:
            best = dict(asset=name, correlation=score, offset_frames=start + pos)
    return best


def subtract(signal, choices, event):
    # A long decaying tone has many correlated side lobes. Remove each fitted cue once
    # so its tail cannot stand in for the next receipt or look like a duplicate.
    start = event['offset_frames']
    ref = choices[event['asset']]
    window = signal[start:start + len(ref)]
    ref = ref[:len(window)] - ref[:len(window)].mean()
    energy = np.dot(ref, ref)
    require(energy > 0, 'Silent reference')
    window -= ref * max(0., np.dot(window, ref) / energy)


def unexpected(residual, choices, floor=.00025, *, frames=FRAMES):
    # Normalize *every* possible onset separately. A loud early input must not hide a
    # quieter late confirmation. Live clips include real post-roll through the last lag.
    best = None
    for name, ref in choices.items():
        n = len(ref)
        ref = ref - ref.mean()
        count = min(frames, len(residual))
        voice = np.pad(residual, (0, max(0, count + n - 1 - len(residual))))
        dots = correlate(voice, ref, mode='valid', method='fft')[:count]
        sums = np.cumsum(np.r_[0., voice])
        squares = np.cumsum(np.r_[0., voice ** 2])
        energy = squares[n:] - squares[:-n] - (sums[n:] - sums[:-n]) ** 2 / n
        # Do not amplify dither, or faint tails of overlapping events in a series.
        scores = dots / (np.linalg.norm(ref) * np.sqrt(np.maximum(n * floor ** 2, energy[:len(dots)])))
        pos = int(np.argmax(scores))
        if best is None or scores[pos] > best['correlation']:
            best = dict(asset=name, correlation=float(scores[pos]), offset_frames=pos)
    return best


def onset_peaks(mono, choices, start, stop, gap):
    # Compare positive matched-filter amplitudes in common units across variants.
    # Keep the actual PCM positions. Normalized acceptance is checked separately.
    strength = np.zeros(stop - start)
    for ref in choices.values():
        ref = ref - ref.mean()
        norm = np.linalg.norm(ref)
        require(norm > 0 and np.isfinite(norm), 'Invalid onset reference')
        dots = correlate(mono[start:stop + len(ref) - 1], ref, mode='valid', method='fft')
        np.maximum(strength, dots / norm, out=strength)
    peaks, _ = find_peaks(np.pad(strength, 1), distance=gap)
    return [(start + int(i), float(strength[i])) for i in peaks - 1]


def assign_onsets(mono, heads, windows, gap):
    # Overlapping server windows may both prefer a louder neighbour. Find the
    # strongest complete ordered path of pairs before subtracting any waveform.
    peaks = []
    for group, threshold in zip(heads, (MIN_PRIMARY, .40)):
        found = onset_peaks(mono, group, windows[0][0], windows[-1][1], gap)
        # Subtraction can make a tail appear stronger. Require the onset to be
        # present at the original threshold in the unmodified mix as well.
        peaks.append([(pos, weight) for pos, weight in found
                      if any(left <= pos < right for left, right in windows)
                      and match(mono, group, pos, pos + 1)['correlation'] >= threshold])
    paths = [(-gap, 0., [])]
    for left, right in windows:
        candidates = [[(pos, weight) for pos, weight in group if left <= pos < right] for group in peaks]
        following = []
        for primary, p in candidates[0]:
            for confirm, c in candidates[1]:
                if abs(primary - confirm) > .10 * RATE:
                    continue
                first, last = sorted((primary, confirm))
                prior = max((path for path in paths if path[0] + gap <= first),
                            key=lambda path: path[1], default=None)
                if prior is not None:
                    following.append((last, prior[1] + p + c, prior[2] + [(primary, confirm)]))
        require(following, 'Missing distinct practice onsets')
        paths = following
    return max(paths, key=lambda path: path[1])[2]


def series_matches(mono, refs, anchors, *, frames=FRAMES, server=False):
    require(len(anchors) >= 2 and all(0 <= a < frames for a in anchors)
            and all(a < b for a, b in zip(anchors, anchors[1:])), 'Missing or ambiguous receipt anchors')
    boundaries = [0] + [(a + b) // 2 for a, b in zip(anchors, anchors[1:])] + [frames]
    heads = [{k: v[:HEAD_FRAMES] for k, v in choices.items()} for choices in refs]
    margin = RATE // 50 if server else 0
    windows = []
    for i, anchor in enumerate(anchors):
        left = max(0, boundaries[i] - margin, anchor - round(.06 * RATE))
        right = min(frames, boundaries[i + 1] + margin, anchor + round(.08 * RATE))
        require(right > left and right + max(len(v) for group in heads for v in group.values()) <= len(mono),
                'Bad receipt window')
        windows.append((left, right))
    pairs = assign_onsets(mono, heads, windows, margin) if server else []
    events = []
    residual = mono.copy()
    primary_residual = mono.copy() if server else None
    for i, (left, right) in enumerate(windows):
        if pairs:
            pos, center = pairs[i]
            primary = match(mono, heads[0], pos, pos + 1)
            if events:
                # A previous input's long tail can match even a different variant.
                # Recheck the same asset and frame without disturbing the confirmation scan.
                subtract(primary_residual, refs[0], events[-1]['primary'])
                asset = primary['asset']
                independent = match(primary_residual, {asset: heads[0][asset]}, pos, pos + 1)
                require(independent['correlation'] >= MIN_PRIMARY, 'Missing independent practice input')
            # Subtracting an earlier cue can shift the confirmation peak slightly.
            # Refine inside its own half-period without taking a neighbour's onset.
            left = max(left, center - margin // 2, pos - RATE // 10)
            right = min(right, center + margin // 2 + 1, pos + RATE // 10 + 1)
            if events:
                left = max(left, max(events[-1][key]['offset_frames'] for key in ('primary', 'confirm')) + margin)
            if i + 1 < len(pairs):
                right = min(right, min(pairs[i + 1]) - margin + 1)
            require(left <= center < right, 'Conflicting practice onsets')
        else:
            primary = match(mono, heads[0], left, right)
        cue = match(residual, heads[1], left, right)
        subtract(residual, refs[1], cue)
        events.append(dict(number=i + 1, receipt_frame=anchors[i], primary=primary, confirm=cue))
    extra = unexpected(residual, refs[1], floor=.005, frames=frames)
    if server:
        # A following loud sound can mask an extra cue in a full-length window.
        # Keep that scan and also test every onset using the same leading 70 ms.
        head = unexpected(residual, heads[1], floor=.005, frames=frames)
        extra = max(extra, head, key=lambda item: item['correlation'])
    return events, extra


def measure(spans, refs, anchors=()):
    result = {}
    for key, pcm in spans.items():
        stereo = pcm[:FRAMES].astype(float) / 32768.
        mono = pcm.mean(axis=1) / 32768.
        row = result[key] = dict(rms=float(np.sqrt(np.mean(stereo ** 2))), peak=float(np.max(np.abs(stereo))))
        if key == 'series':
            row['events'], row['extra'] = series_matches(mono, refs, anchors)
        else:
            row['primary'] = match(mono, refs[0])
            row['confirm'] = unexpected(mono, refs[1]) if key == 'input' else match(mono, refs[1])
            if key == 'confirmed':
                subtract(mono, refs[1], row['confirm'])
                row['extra'] = unexpected(mono, refs[1])
    return result


def verify(result):
    quiet, single, both = (result[k] for k in ('quiet', 'input', 'confirmed'))
    require(quiet['rms'] < .00025, 'Control window was not quiet')
    require(single['rms'] > .001, 'Missing practice audio')
    require(single['primary']['correlation'] >= .85, 'Input-only reference was not found')
    require(single['confirm']['correlation'] < .25, 'Confirmation detected in input-only control')
    for row in [both] + ([result['series']] if 'series' in result else []):
        require(row['rms'] > .001, 'Missing practice audio')
        require(row['extra']['correlation'] < .40, 'Unexpected additional confirmation')
        for event in row.get('events', [row]):
            primary, cue = event['primary'], event['confirm']
            require(primary['correlation'] >= .25, 'Missing primary in mixed event')
            require(cue['correlation'] >= .40 and cue['correlation'] - single['confirm']['correlation'] >= .25,
                    'Missing distinct confirmation in mixed event')
            require(abs(primary['offset_frames'] - cue['offset_frames']) <= .10 * RATE, 'Cues are not concurrent')


def write_clip(path, pcm):
    with wave.open(str(path), 'wb') as out:
        out.setparams((2, 2, RATE, 0, 'NONE', 'not compressed'))
        out.writeframes(pcm.astype('<i2', copy=False).tobytes())


def draw(run, spans, result):
    image = Image.new('RGB', (1120, 708), '#101923')
    pen = ImageDraw.Draw(image)
    face = ImageFont.truetype('/System/Library/Fonts/Hiragino Sans GB.ttc', 19)
    title = {'plain': '原版无包', 'inf': 'INF 带包', 'vanilla': '原版带包'}[run.name]
    pen.text((24, 16), title + '   1.21.11    |    Wave File Writer    44.1 kHz    |    同比例波形，每段 2.3 秒',
             fill='#e5edf6', font=face)
    for i, (k, label, color) in enumerate([('quiet', '静默', '#abbac9'), ('input', '只有输入', '#67cdd1'),
                                           ('confirmed', '输入及确认', '#ffc567'),
                                           ('series', '连续输入', '#9ce79a')]):
        mid = 144 + 160 * i
        v = result[k]
        if k == 'series':
            detail = '确认起点 (ms)    ' + ' / '.join(f"{e['confirm']['offset_frames'] * 1000 / RATE:.1f}"
                                                  for e in v['events'])
        else:
            detail = f"输入相关 {v['primary']['correlation']:.3f}     确认相关 {v['confirm']['correlation']:.3f}"
        pen.text((24, mid - 81), f"{label}     双声道 RMS {v['rms']:.5f}     {detail}", font=face, fill=color)
        pen.line((24, mid, 1095, mid), fill='#3f5061')
        for event in v.get('events', []):
            x = 24 + round(1072 * event['confirm']['offset_frames'] / FRAMES)
            pen.line((x, mid - 48, x, mid + 48), fill='#778fba')
        for x, seq in enumerate(np.array_split(spans[k] / 32768., 1072), 24):
            lo, hi = round(seq.min() * 155), round(seq.max() * 155)
            pen.line((x, mid - min(48, hi), x, mid - max(-48, lo)), fill=color)
    image.save(run / 'waveform.png')


def receipt_frame(event, first):
    # A server confirmation precedes the local render and mixer queues. Advance only
    # the centre of the search window by one tick. Preserve all recorded PCM positions.
    ahead = RATE // 20 if event.get('source') == 'server' else 0
    return (event['byte'] - first) // 4 + ahead


def analyse(run, cache, pack):
    raw = (run / 'mix.wav').read_bytes()
    marks = json.loads((run / 'marks.json').read_text())
    receipts = json.loads((run / 'receipts.json').read_text())
    anchors = [receipt_frame(event, marks['series']) for event in receipts]
    refs = references(cache, pack)
    extended = segments(raw, marks, max(map(len, refs[1].values())) - 1)
    result = measure(extended, refs, anchors)
    spans = {k: v[:FRAMES] for k, v in extended.items()}
    for key, pcm in spans.items():
        write_clip(run / (key + '.wav'), pcm)
    (run / 'correlations.json').write_text(json.dumps(result, indent=2) + '\n')
    draw(run, spans, result)
    verify(result)
    return result
