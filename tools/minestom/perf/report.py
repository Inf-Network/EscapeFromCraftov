"""Summarize matched runs. Pass directories explicitly so old runs never enter a new comparison."""
import json
import sys
from pathlib import Path
from statistics import median


def collect(folder, heap_trial=False):
    record = json.loads((folder / 'report.json').read_text())
    log = (folder / 'server.log').read_text()
    assert '在线 8 · 活动对局 0 · 保留席位 0' in log, folder
    assert 'ERROR' not in log and 'Exception' not in log, folder
    assert 'stopped successfully' in log and not (folder / 'sample.jfr').exists(), folder
    # Use the final teardown only. Stop before jcmd forces a collection.
    # The host now also confirms released seats immediately after the last round.
    # The final list command follows the 15 s retirement window, just before GC.
    tail = log.rsplit('\nclose ', 1)[1].rsplit('在线 8', 1)[0]
    ticks = [line.split() for line in tail.splitlines() if line.startswith('tick ')]
    assert len(ticks) >= 290, folder
    if 'totalAllocatedMiB' in record:
        measured = log.rsplit('在线 8', 1)[0]
        rows = [line.split() for line in measured.splitlines() if line.startswith('tick ')]
        times = [float(row[2]) for row in rows]
        record['measuredTicks'] = len(times)
        record['measuredMaxMs'] = round(max(times), 3)
        record['ticksOver50ms'] = sum(ms > 50 for ms in times)
        record['actualTps'] = round(1000 * (len(times) - 1) / (int(rows[-1][1]) - int(rows[0][1])), 3)
        assert log.count('\nopen ') == log.count('\nclose ') == 9, folder
        assert log.count('\nspawn ') == 24, folder
        assert all(int(t[3]) == 8 and int(t[4]) == int(t[5]) == int(t[8]) == 0 for t in ticks), folder
    warm = record['phases'][0]['chunks']
    last = next((tick for tick in ticks if int(tick[7]) == warm), None)
    assert last and all(int(tick[7]) == warm for tick in ticks[-100:]), folder
    record['warmAgainMs'] = int(last[1]) - int(ticks[0][1])
    for phase in record['phases']:
        if phase.get('raids') and 'visibleGuards' in phase:
            assert phase['visibleGuards'] > 0, folder
            if heap_trial or record['label'] == 'after':
                assert phase['markerUpdates'] == 0, folder
    record['final5sP95'] = round(sorted(float(row[2]) for row in ticks[-100:])[94], 3)
    return record


def summarize(runs):
    assert len(runs) >= 3 and len({r['jar'] for r in runs}) == 1
    stats = {}
    for phases in zip(*(r['phases'] for r in runs)):
        name = phases[0]['name']
        stats[name] = {key: median(p[key] for p in phases) for key in phases[0]
                       if key not in ('name', 'launches')}
        if 'launches' in phases[0]:
            stats[name]['launchMs'] = median(max(p['launches']) for p in phases)
    for key in ('liveMiB', 'postGcRssMiB', 'final5sP95', 'warmAgainMs'):
        values = [r[key] for r in runs]
        stats[key] = median(values) if None not in values else None
    for key in ('startupMs', 'totalAllocatedMiB', 'processCpuSec', 'elapsedSec',
                'measuredTicks', 'measuredMaxMs', 'ticksOver50ms', 'actualTps'):
        if all(key in r for r in runs):
            stats[key] = median(r[key] for r in runs)
    return stats


if __name__ == '__main__':
    heap_trial = sys.argv[1:2] == ['--heap-trial']
    directories = sys.argv[2:] if heap_trial else sys.argv[1:]
    records = [collect(Path(arg).resolve(), heap_trial) for arg in directories]
    if heap_trial:
        assert len({r['jar'] for r in records}) == 1, 'Different builds in a heap comparison'
        for r in records:
            initial = '-Xms128m' if r['label'] == 'before' else '-Xms64m'
            assert r['jvm'] == ['-Djava.awt.headless=true', '-Dminestom.chunk-view-distance=6', initial,
                                '-Xmx1024m', '-XX:+UseG1GC'], 'Unexpected JVM settings'
    else:
        assert len({tuple(r['jvm']) for r in records}) == 1
    assert len({'totalAllocatedMiB' in r for r in records}) == 1, 'Mixed probe versions'
    assert len(set(Path(arg).resolve() for arg in directories)) == len(records), 'Repeated run directory'
    assert len({r.get('pocketValue') for r in records}) == 1, 'Mixed profile fixtures'
    assert not any(r.get('checkAdmission') for r in records), 'Exclude admission regression runs from timings'
    data = {label: [r for r in records if r['label'] == label] for label in ('before', 'after')}
    assert len(data['before']) == len(data['after'])
    print(json.dumps({'medians': {label: summarize(group) for label, group in data.items()},
                      'runs': data}, indent=2))
