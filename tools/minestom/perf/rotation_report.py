"""Reconcile template loading, registration and retirement in the eight-player benchmark."""
from bisect import bisect_left
from collections import defaultdict
from hashlib import sha256
from pathlib import Path
import subprocess


MAPS = ('chiyuan', 'proving', 'rustport')
PHASES = ('same', 'parallel', 'repeat', 'replacement')


def payload(region, x, z):
    """Mirror Terrain.regions on disk after JVM exit. No physical I/O estimates."""
    path = region / f'r.{x >> 5}.{z >> 5}.mca'
    if not path.is_file():
        return None
    with path.open('rb') as file:
        def integer():
            raw = file.read(4)
            assert len(raw) == 4
            return int.from_bytes(raw, 'big')
        file.seek(4 * ((x & 31) + 32 * (z & 31)))
        location = integer()
        if not location:
            return 0
        offset = (location >> 8) * 4096
        file.seek(offset)
        length = integer()
        assert 1 < length <= (location & 255) * 4096 - 4 and offset + 4 + length <= path.stat().st_size
        assert file.read(1) in (b'\1', b'\2', b'\3')
        return length - 1


def trace(text):
    lines = text.splitlines()
    assert lines and lines.pop() == f'records {len(lines)}', 'Incomplete rotation trace'
    maps = defaultdict(lambda: defaultdict(dict))
    for line in lines:
        event, name, uid, x, z, start, finish = line.split()
        name = name.removeprefix('craftov_tpl_')
        assert name in MAPS and event in ('initial', 'warm', 'begin', 'end', 'load', 'loaded', 'unload', 'copied')
        coord = int(x), int(z)
        record = maps[name][event]
        key = (uid, coord)
        assert key not in record and int(start) <= int(finish), 'Duplicate or reversed event'
        assert event == 'load' or start == finish
        record[key] = (int(start), int(finish))
    assert set(maps) == set(MAPS)
    return maps


def window(ticks, begin, end):
    """Include the complete ticks that bracket the events. CPU/allocation are whole-JVM deltas."""
    stamps = [int(t[11]) for t in ticks]
    left, right = bisect_left(stamps, begin) - 1, bisect_left(stamps, end)
    assert 0 <= left < right < len(ticks) and begin <= end
    a, b = ticks[left], ticks[right]
    assert all(t[3:6] == ['8', '0', '0'] for t in ticks[left:right+1])
    allocated, cpu = int(b[9]) - int(a[9]), int(b[10]) - int(a[10])
    assert allocated >= 0 and cpu >= 0
    return dict(ticks=right-left, elapsedMs=ms(stamps[right]-stamps[left]), allocatedBytes=allocated, cpuMs=ms(cpu))


def ms(ns):
    return round(ns / 1e6, 3)


def describe(events, region, opens, closed):
    ((old, _), (initial, _)), = events['initial'].items()
    ((new, _), (begin, _)), = events['begin'].items()
    ((retired, _), (end, _)), = events['end'].items()
    assert retired == old != new and initial < opens[0] < closed < begin < end
    warm = {coord for uid, coord in events['warm'] if uid == old}
    assert warm and len(warm) == len(events['warm'])
    assert all(initial <= t[0] < opens[0] for t in events['warm'].values())
    assert events['load'].keys() == events['loaded'].keys()
    added = {coord for uid, coord in events['load'] if uid == old}
    assert added and warm.isdisjoint(added)
    assert set(events['load']) == {(old, p) for p in added} | {(new, p) for p in warm}
    assert set(events['unload']) == {(old, p) for p in warm | added}
    copies = events.get('copied', {})
    for key, (observed, _) in copies.items():
        assert key in events['load'] and key[0] == new
        assert events['load'][key][1] <= observed <= events['loaded'][key][0]
    phases = {phase: [] for phase in PHASES}
    for key, (start, finish) in events['load'].items():
        uid, (x, z) = key
        loaded = events['loaded'][key][0]
        assert finish <= loaded
        if uid == new:
            assert begin <= start <= loaded < end
            phase = 'replacement'
        else:
            assert opens[0] <= start <= loaded < closed
            phase = 'repeat' if start >= opens[5] else 'parallel' if start >= opens[1] else 'same'
        phases[phase].append((payload(region, x, z), finish-start))
    last = max(t[0] for (uid, _), t in events['loaded'].items() if uid == new)
    first_unload = min(t[0] for t in events['unload'].values())
    assert last <= first_unload <= max(t[0] for t in events['unload'].values()) <= end
    stats = {}
    for phase, records in phases.items():
        stats[phase] = dict(loads=len(records), missingRegion=sum(n is None for n, _ in records),
                            emptyLocation=sum(n == 0 for n, _ in records), payloadBytes=sum(n or 0 for n, _ in records),
                            summedLoaderMs=ms(sum(duration for _, duration in records)))
    return dict(copied=len(copies), warm=len(warm), unloaded=len(events['unload']), warmMs=ms(last-begin),
                retireMs=ms(end-first_unload), phases=stats), (begin, last, end)


def input_digest(lib, content):
    # Match the original run.js digest, including JS's UTF-16 filename ordering.
    digest = sha256()
    for folder in (lib, content):
        names = (str(p.relative_to(folder)) for p in folder.rglob('*') if p.is_file())
        for name in sorted(names, key=lambda item: item.encode('utf-16-be')):
            digest.update(name.encode() + b'\0')
            digest.update((folder / name).read_bytes())
    return digest.hexdigest()


def lifecycle(log):
    opens, closes, live, seen = [], [], {}, set()
    for line in log.splitlines():
        if not line.startswith(('open ', 'spawn ', 'close ')):
            continue
        kind, uid, raw, _ = line.split()
        time = round(float(raw)*1e6)
        if kind == 'open':
            assert uid not in seen
            seen.add(uid)
            opens.append(time)
            live[uid] = (time, 8 if len(opens) == 1 else 2)
        else:
            assert uid in live
            last, pending = live[uid]
            assert time >= last
            if kind == 'spawn':
                assert pending > 0
                live[uid] = (time, pending-1)
            else:
                assert pending == 0
                del live[uid]
                closes.append(time)
    assert not live and opens == sorted(opens) and closes == sorted(closes)
    assert len(opens) == len(closes) == 9 and opens[0] < closes[0] < opens[1] < opens[4] < closes[1]
    assert closes[4] < opens[5] < opens[8] < closes[5] <= closes[8]
    return opens, closes


def allocation_samples(folder, ticks, begin, end):
    # Clock conversion is approximate. Keep samples separate from MXBean counters.
    stamps = [int(t[11]) for t in ticks]
    start = int(ticks[bisect_left(stamps, begin)-1][1])
    stop = int(ticks[bisect_left(stamps, end)][1])
    assert abs((stop-start) - ms(end-begin)) < 150
    recording = folder / 'rotation.jfr'
    assert recording.is_file() and not recording.is_symlink()
    reader = Path(__file__).with_name('RotationAllocation.java').resolve()
    output = subprocess.check_output(['java', '-Djava.awt.headless=true', str(reader), str(start), str(stop)],
                                     cwd=folder, text=True, timeout=30)
    totals = {}
    for line in output.splitlines():
        label, count, weight = line.split()
        assert label not in totals and int(count) > 0 and int(weight) >= 0
        totals[label] = dict(samples=int(count), estimatedBytes=int(weight))
    assert totals
    return totals


def collect(folder, templates, log, ticks, report):
    raw = (folder / 'rotation.log').read_text()
    maps = trace(raw)
    stamps = [int(t[11]) for t in ticks]
    assert all(a < b for a, b in zip(stamps, stamps[1:]))
    opens, closes = lifecycle(log)
    lib = templates.parents[2] / 'platform/minestom/build/install/craftov/lib'
    if report.get('rotationControl'):
        lib = templates.parents[1] / 'control-lib'
    assert input_digest(lib, templates.parent) == report['inputs'], 'Map or runtime changed since measurement'
    results, periods = {}, []
    for name in MAPS:
        region = templates / ('craftov_tpl_' + name) / 'region'
        assert region.is_dir()
        results[name], period = describe(maps[name], region, opens, closes[-1])
        periods.append(period)
    begin, end = min(p[0] for p in periods), max(p[2] for p in periods)
    assert sum(r['unloaded']-r['warm'] for r in results.values()) == report['phases'][3]['chunks'] - report['phases'][4]['chunks']
    assert report['phases'][0]['chunks'] == report['phases'][4]['chunks']
    assert input_digest(lib, templates.parent) == report['inputs'], 'Map or runtime changed during analysis'
    result = dict(traceSha256=sha256(raw.encode()).hexdigest(), maps=results, afterLastCloseMs=ms(begin-closes[-1]),
                cycleMs=ms(end-begin), cycleWindow=window(ticks, begin, end),
                idleWindow=window(ticks, begin-2_000_000_000, begin-1_000_000_000))
    if any(flag.startswith('-XX:StartFlightRecording=') for flag in report['jvm']):
        result['allocationSamples'] = allocation_samples(folder, ticks, begin, end)
    return result
