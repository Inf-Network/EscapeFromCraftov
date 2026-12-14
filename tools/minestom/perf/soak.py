"""Audit one uninterrupted eight-player run. Never pool ticks across JVMs or retries."""
import argparse
import hashlib
import json
from collections import Counter, namedtuple
from datetime import datetime, timezone
from math import ceil, isfinite
from pathlib import Path
from statistics import mean, median

MIB = 1 << 20
Tick = namedtuple('Tick', 'epoch ms online raids players entities chunks attached allocated cpu '
                          'clock bases heap committed gc gc_ms')
EMPTY = '在线 8 · 活动对局 0 · 保留席位 0 · 练习实例 0'
POOLS = ['rustport NORMAL', 'rustport CONFIDENTIAL', 'chiyuan SECRET', 'proving NORMAL']


def check(ok, message):
    if not ok:
        raise ValueError(message)


def parse(log):
    check(log.count('probe ready') == log.count('stopped successfully') == 1 and
          log.count('Craftov 1.21.11 127.0.0.1:26215 ') == 1, 'Expected one clean loopback run')
    check('ERROR' not in log and 'Exception' not in log, 'Server error, inspect server.log')
    ticks, events = [], []
    for line in log.splitlines():
        if line.startswith('tick '):
            tick = Tick(*(float(x) if i in (1, 10) else int(x) for i, x in enumerate(line.split()[1:])))
            check(isfinite(tick.ms) and tick.ms >= 0 and 0 < tick.heap <= tick.committed, 'Bad sample')
            ticks.append(tick)
        elif line.startswith(('open ', 'spawn ', 'close ', 'base-open ', 'base-close ')):
            events.append((len(ticks), *line.split()))
        elif EMPTY in line:
            events.append((len(ticks), 'empty'))
    return ticks, events


def tail(values):
    values = sorted(values)
    return {key: round(values[ceil(q * len(values)) - 1], 3)
            for key, q in [('p50', .5), ('p95', .95), ('p99', .99), ('p999', .999), ('max', 1)]}


def summarize(ticks, rss, indices):
    # Charge the interval ending at each tick to its phase, including the first interval.
    rows = [ticks[i] for i in indices]
    prev = [ticks[i - 1] for i in indices]
    gaps = [r.clock - p.clock for r, p in zip(rows, prev)]
    seconds = sum(gaps) / 1000
    samples = [value for i, value in rss if i in indices]

    def delta(key):
        return sum(getattr(r, key) - getattr(p, key) for r, p in zip(rows, prev))

    cpu = delta('cpu') / 1e9
    return dict(ticks=len(rows), seconds=round(seconds, 3), tps=round(len(rows) / seconds, 3),
                tickMs=tail(r.ms for r in rows), over50ms=sum(r.ms > 50 for r in rows),
                intervalMs=tail(gaps), gapsOver75ms=sum(g > 75 for g in gaps),
                gapsOver100ms=sum(g > 100 for g in gaps),
                cpuSec=round(cpu, 3), cpuPct=round(100 * cpu / seconds, 2),
                allocatedMiB=round(delta('allocated') / MIB, 2), gcCount=delta('gc'), gcMs=delta('gc_ms'),
                rssSamples=len(samples), rssMeanMiB=round(mean(samples), 2) if samples else None,
                rssMaxMiB=max(samples, default=None),
                heapMeanMiB=round(mean(r.heap for r in rows) / MIB, 2),
                heapMinMiB=round(min(r.heap for r in rows) / MIB, 2),
                heapMaxMiB=round(max(r.heap for r in rows) / MIB, 2),
                committedMaxMiB=round(max(r.committed for r in rows) / MIB, 2),
                peaks={k: max(getattr(r, k) for r in rows) for k in
                       ('raids', 'players', 'entities', 'chunks', 'attached', 'bases')})


def validate_events(phase, events, previous, seen):
    # The initial three map templates were registered before the probe attached.
    check(Counter(e[1] for e in events) == {'open': 4, 'spawn': 8, 'close': 4,
          'base-open': 3, 'base-close': 3, 'empty': 1}, f"Missing events in round {phase['name']}")
    opened, retired = set(), set()
    active = {}
    closed_at = 0
    for at, kind, *fields in events:
        if kind == 'empty':
            check(not active and phase['end'] <= at <= phase['closed'], 'Unconfirmed release')
            continue
        uid = fields[0]
        if kind.startswith('base-'):
            check(at >= phase['end'], 'Unexpected template change during play')
            (opened if kind == 'base-open' else retired).add(uid)
        elif kind == 'open':
            check(uid not in seen and phase['queue'] <= at <= phase['start'], 'Unexpected raid')
            active[uid] = 0
            seen.add(uid)
        elif kind == 'spawn':
            check(uid in active and at <= phase['start'], 'Unexpected arrival')
            active[uid] += 1
        else:
            check(active.pop(uid, 0) == 2 and phase['end'] <= at <= phase['closed'], 'Unpaired exit')
            closed_at = max(closed_at, float(fields[1]))
    check(len(retired) == len(opened) == 3 and not opened & retired and
          (previous is None or retired == previous), 'Template generation was not retired')
    return opened, closed_at


def collect(folder, smoke=False):
    raw = (folder / 'report.json').read_bytes()
    log = (folder / 'server.log').read_bytes()
    report = json.loads(raw)
    ticks, events = parse(log.decode())
    lobby, *rounds = report['phases']
    check(report['label'] == 'soak' and report['pools'] == POOLS and report['checkAdmission'] and
          report['rounds'] == len(rounds) >= 2, 'Incomplete workload')
    start, end = lobby['start'], rounds[-1]['released']
    check(lobby['name'] == 'lobby' and 0 < start < lobby['end'] < end < len(ticks), 'Bad boundaries')
    check(all(r.online == 8 for r in ticks[start:end]), 'Expected eight players throughout')
    check(all(ticks[i].clock > ticks[i - 1].clock and ticks[i].cpu >= ticks[i - 1].cpu > 0
              and ticks[i].allocated >= ticks[i - 1].allocated > 0 for i in range(start, end)), 'Invalid counters')
    check(ticks[-1].gc > ticks[end - 1].gc and report['liveMiB'] > 0, 'Missing end-of-run GC')
    rss = report['rss']
    check(rss[0][0] <= start and rss[-1][0] >= end - 1 and all(v > 0 for _, v in rss), 'Incomplete RSS')
    check(all(0 <= ticks[b].clock - ticks[a].clock < 3000 for (a, _), (b, _) in zip(rss, rss[1:])),
          'Gap in RSS samples')
    warm = ticks[lobby['end'] - 1]

    def restored(row):
        return (row.raids == row.players == row.entities == row.attached == 0 and
                row.chunks == warm.chunks and row.bases == warm.bases)

    check(warm.bases == 4 and warm.chunks > 0 and all(map(restored, ticks[start:lobby['end']])), 'Bad lobby')
    sections = {'lobby': set(range(start, lobby['end'])), 'launch': set(), 'play': set(),
                'leave': set(), 'retire': set(), 'warm': set()}
    results = []
    previous, seen = None, set()
    cursor = lobby['end']
    for number, phase in enumerate(rounds, 1):
        first, play, leave, closed, done = (phase[k] for k in ('from', 'start', 'end', 'closed', 'released'))
        check(number == phase['name'] and cursor == first <= phase['queue'] < play < leave <= closed <= done - 100,
              f'Bad boundaries in round {number}')
        cursor = done
        cycle = [e for e in events if first <= e[0] < done]
        previous, last_close = validate_events(phase, cycle, previous, seen)
        check(ticks[leave - 1].clock - ticks[play - 1].clock >= 15000 and
              phase['markerUpdates'] == 0 and len(phase['launches']) == 4 and
              all(r.raids == r.attached == 4 and r.players == 8 and r.entities >= 8 and r.chunks > warm.chunks
                  for r in ticks[play:leave]), f'Invalid active load in round {number}')
        check(all(r.raids == r.players == r.entities == r.attached == 0 for r in ticks[closed:done]) and
              all(map(restored, ticks[done - 100:done])), f'Incomplete release in round {number}')
        # First tick of the final uninterrupted warm stretch, not a transient dip.
        stable = done - 100
        while stable > closed and restored(ticks[stable - 1]):
            stable -= 1
        for key, low, high in [('launch', first, play), ('play', play, leave), ('leave', leave, closed),
                               ('retire', closed, done - 100), ('warm', done - 100, done)]:
            sections[key].update(range(low, high))
        summary = summarize(ticks, rss, range(first, done))
        release_rss = [v for i, v in rss if done - 100 <= i < done]
        results.append(dict(round=number, ticks=done - first, seconds=summary['seconds'],
                            queueMs=phase['clientMs'], arrivalMs=phase['launches'], leaveMs=phase['closeMs'],
                            restoreMs=round(ticks[stable].clock - last_close, 2),
                            nights=phase['nights'], visibleGuards=phase['visibleGuards'], rewards=phase['rewards'],
                            tickMs=summary['tickMs'], over50ms=summary['over50ms'],
                            maxIntervalMs=summary['intervalMs']['max'], cpuPct=summary['cpuPct'],
                            allocatedMiB=summary['allocatedMiB'], gcCount=summary['gcCount'],
                            heapMinMiB=summary['heapMinMiB'], heapMaxMiB=summary['heapMaxMiB'],
                            heapEndMiB=round(ticks[done - 1].heap / MIB, 2),
                            committedEndMiB=round(ticks[done - 1].committed / MIB, 2),
                            rssMaxMiB=summary['rssMaxMiB'], warmRssMeanMiB=round(mean(release_rss), 2),
                            peaks=summary['peaks']))
    check(all(lobby['end'] <= e[0] < end for e in events[:-1]) and events[-1][0] >= end and events[-1][1] == 'empty',
          'Unexpected events outside measured rounds')
    overall = summarize(ticks, rss, range(start, end))
    check(smoke or ticks[end - 1].clock - ticks[start - 1].clock >= 600000,
          'Less than 10 minutes, use --smoke only for validation')
    phases = {key: summarize(ticks, rss, indices) for key, indices in sections.items()}
    check(sum(p['ticks'] for p in phases.values()) == end - start, 'Unaccounted ticks')
    # A long interval may end with a short tick. Select by interval alone.
    long_intervals = []
    for i in range(start, end):
        tick, before = ticks[i], ticks[i - 1]
        gap = tick.clock - before.clock
        if gap > 75:
            long_intervals.append(dict(tick=i - start + 1, phase=next(k for k, v in sections.items() if i in v),
                                       round=next((r['name'] for r in rounds if r['from'] <= i < r['released']), None),
                                       intervalMs=round(gap, 3), tickMs=round(tick.ms, 3),
                                       gcCount=tick.gc - before.gc, gcMs=tick.gc_ms - before.gc_ms))
    post_gc = [ticks[i].heap / MIB for i in range(start, end) if ticks[i].gc > ticks[i - 1].gc]
    # Separate the cold first launch from fixed-size groups. Preserve the final partial group.
    windows = []
    for offset in [0, *range(1, len(rounds), 10)]:
        stop = 1 if offset == 0 else min(offset + 10, len(rounds))
        indices = range(rounds[offset]['from'], rounds[stop - 1]['released'])
        group = summarize(ticks, rss, indices)
        windows.append(dict(first=offset + 1, last=stop, rssMeanMiB=group['rssMeanMiB'],
                            warmRssMeanMiB=round(mean(r['warmRssMeanMiB'] for r in results[offset:stop]), 2),
                            rssMaxMiB=group['rssMaxMiB'], heapMinMiB=group['heapMinMiB'],
                            heapMaxMiB=group['heapMaxMiB'], committedMaxMiB=group['committedMaxMiB'],
                            allocatedMiB=group['allocatedMiB'], gcCount=group['gcCount'], cpuPct=group['cpuPct'],
                            tickMs=group['tickMs']))
    return dict(mode='smoke' if smoke else 'soak',
                startUtc=datetime.fromtimestamp(ticks[start - 1].epoch / 1000, timezone.utc).isoformat(),
                run={k: report[k] for k in ('commit', 'jar', 'content', 'os', 'java', 'node', 'jvm', 'pools', 'rounds')},
                rawSha256={'server.log': hashlib.sha256(log).hexdigest(), 'report.json': hashlib.sha256(raw).hexdigest()},
                counts=dict(Counter(e[1] for e in events)), warm=dict(bases=warm.bases, chunks=warm.chunks, ticks=100),
                overall=overall, phases=phases, intervalsOver75ms=long_intervals,
                lifecycleMs=dict(arrivalMs=tail(ms for r in results for ms in r['arrivalMs']),
                                 **{key: tail(r[key] for r in results) for key in ('queueMs', 'leaveMs', 'restoreMs')}),
                afterNaturalGcMiB=dict(samples=len(post_gc), min=round(min(post_gc), 2),
                                       median=round(median(post_gc), 2), max=round(max(post_gc), 2)) if post_gc else None,
                afterForcedGcMiB=dict(heap=report['liveMiB'], rss=report['postGcRssMiB']), windows=windows, rounds=results)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('run', type=Path)
    parser.add_argument('--smoke', action='store_true', help='Allow a short validation run')
    args = parser.parse_args()
    print(json.dumps(collect(args.run, args.smoke), indent=2, allow_nan=False))
