"""Summarize matched runs. Pass directories explicitly so old runs never enter a new comparison."""
import json
import sys
from math import ceil
from pathlib import Path
from statistics import median


def pacing_metrics(record, rows):
    """End-of-tick spacing includes gameplay. Estimate start spacing using monitor work time."""
    assert all(len(row) == 13 for row in rows), 'Missing monotonic or scheduler samples'
    assert abs((int(rows[-1][12]) - int(rows[0][12])) / 1e9 - record['schedulerCpuSec']) < .02
    assert 0 < record['schedulerCpuSec'] <= record['processCpuSec']
    starts = [int(row[11]) - round(float(row[2]) * 1e6) for row in rows]
    intervals = sorted((b - a) / 1e6 for a, b in zip(starts, starts[1:]))
    assert intervals[0] > 0
    for percentile in (1, 50, 99):
        value = intervals[ceil(len(intervals) * percentile / 100) - 1]
        record[f'estimatedStartP{percentile:02}'] = round(value, 3)
    record['estimatedStartMax'] = round(intervals[-1], 3)
    record['estimatedStartsOver55ms'] = sum(ms > 55 for ms in intervals)
    record['cpuMsPerTick'] = round(record['processCpuSec'] * 1000 / len(intervals), 3)
    record['schedulerMsPerTick'] = round(record['schedulerCpuSec'] * 1000 / len(intervals), 3)


def check_schedulers(records):
    assert {r['label'] for r in records} == {'before', 'after'}, 'Need both scheduler paths'
    assert len({r['jar'] for r in records}) == 1, 'Different builds in a scheduler comparison'
    opt_in = '-Dcraftov.paced-tick-scheduler=true'
    override = '-Dcraftov.stock-tick-scheduler=true'
    configs = set()
    for r in records:
        stock = r['label'] == 'before'
        assert r.get('scheduler') == ('stock' if stock else 'paced'), 'Wrong scheduler'
        assert opt_in in r['jvm'] and r['jvm'].count(override) == int(stock), 'Wrong flags'
        configs.add(tuple(arg for arg in r['jvm'] if arg != override))
    assert len(configs) == 1, 'Other JVM flags changed between schedulers'


def check_heap(records):
    assert {r['label'] for r in records} == {'before', 'after'}, 'Need both heap sizes'
    assert len({r['jar'] for r in records}) == 1, 'Different builds in a heap comparison'
    assert len({'heapTicks' in r for r in records}) == 1, 'Mixed heap probes'
    if 'heapTicks' in records[0]:
        assert len({(r['inputs'], r['java'], r['node'], r['os'], r['spawnSeed'], r['heapScheduler'])
                    for r in records}) == 1, 'Unmatched heap trial input'
    for r in records:
        initial = '-Xms128m' if r['label'] == 'before' else '-Xms64m'
        flags = ['-Djava.awt.headless=true', '-Dminestom.chunk-view-distance=6', initial,
                 '-Xmx1024m', '-XX:+UseG1GC']
        if 'heapTicks' in r:
            flags += ['-Dcraftov.pacingProbe=true', '-Xlog:gc:file=gc.log']
            assert r['settlements'] == [8, 8, 8] and not r['checkAdmission'], 'Incomplete settlement checks'
        assert flags == r['jvm'], 'Unexpected JVM settings'


def collect(folder, heap_trial=False):
    record = json.loads((folder / 'report.json').read_text())
    log = (folder / 'server.log').read_text()
    if 'scheduler' in record:
        assert log.count('Craftov tick scheduler=') == 1, folder
        assert f"Craftov tick scheduler={record['scheduler']} tps=20" in log, folder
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
        if 'heapTicks' in record:
            # A tick may end between the last driver sample and the server's list reply.
            # Use exactly the observations that produced the CPU and allocation deltas.
            count = record['heapTicks']
            assert heap_trial and 1 < count <= len(rows), folder
            extra = len(rows) - count
            assert extra < len(ticks), folder
            ticks = ticks[:len(ticks) - extra]
            rows = rows[:count]
            assert len(ticks) >= 290 and ticks[-1] == rows[-1], folder
            schedulers = [line.split('=')[1].split()[0] for line in log.splitlines()
                          if line.startswith('Craftov tick scheduler=') and line.endswith(' tps=20')]
            assert len(schedulers) == 1 and schedulers[0] in ('paced', 'stock'), folder
            record['heapScheduler'] = schedulers[0]
            assert abs((int(rows[-1][10]) - int(rows[0][10])) / 1e9 - record['processCpuSec']) < .006, folder
            assert abs((int(rows[-1][9]) - int(rows[0][9])) / 2**20 - record['totalAllocatedMiB']) < .006, folder
        if 'schedulerCpuSec' in record:
            pacing_metrics(record, rows)
        times = [float(row[2]) for row in rows]
        record['measuredTicks'] = len(times)
        record['measuredMaxMs'] = round(max(times), 3)
        record['ticksOver50ms'] = sum(ms > 50 for ms in times)
        record['actualTps'] = round(1000 * (len(times) - 1) / (int(rows[-1][1]) - int(rows[0][1])), 3)
        if 'heapTicks' in record:
            record['tickWorkP99'] = round(sorted(times)[ceil(len(times) * .99) - 1], 3)
            elapsed = (int(rows[-1][11]) - int(rows[0][11])) / 1e9
            record['monotonicTps'] = round((len(times) - 1) / elapsed, 4)
            record['slowTicks'] = [dict(elapsedSec=round((int(row[11]) - int(rows[0][11])) / 1e9, 3),
                                        workMs=round(float(row[2]), 3), raids=int(row[4]), chunks=int(row[7]))
                                   for row in rows if float(row[2]) > 50]
            assert log.count('在线 8 · 活动对局 0 · 保留席位 0') == 4, folder
            assert all(int(t[6]) == 0 for t in ticks), folder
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
                'measuredTicks', 'measuredMaxMs', 'ticksOver50ms', 'actualTps',
                'schedulerCpuSec', 'cpuMsPerTick', 'schedulerMsPerTick', 'intervalP01', 'intervalP50',
                'intervalP99', 'intervalMax', 'intervalsOver55ms', 'estimatedStartP01', 'estimatedStartP50',
                'estimatedStartP99', 'estimatedStartMax', 'estimatedStartsOver55ms'):
        if all(key in r for r in runs):
            stats[key] = median(r[key] for r in runs)
    return stats


if __name__ == '__main__':
    heap_trial = sys.argv[1:2] == ['--heap-trial']
    admission = sys.argv[1:2] == ['--scheduler-check']
    directories = sys.argv[2:] if heap_trial or admission else sys.argv[1:]
    records = [collect(Path(arg).resolve(), heap_trial) for arg in directories]
    if admission or any('scheduler' in r for r in records):
        assert not heap_trial
        check_schedulers(records)
    elif heap_trial:
        check_heap(records)
    else:
        assert len({tuple(r['jvm']) for r in records}) == 1
    assert len({'totalAllocatedMiB' in r for r in records}) == 1, 'Mixed probe versions'
    assert len(set(Path(arg).resolve() for arg in directories)) == len(records), 'Repeated run directory'
    assert len({r.get('pocketValue') for r in records}) == 1, 'Mixed profile fixtures'
    if any('schedulerCpuSec' in r for r in records):
        assert all('schedulerCpuSec' in r and 'spawnSeed' in r for r in records), 'Mixed pacing probes'
        assert len({(r['spawnSeed'], r['java'], r['node']) for r in records}) == 1, 'Unmatched pacing input'
    if admission:
        assert len(records) == 2 and all(r['checkAdmission'] for r in records), 'Expected one admission run per scheduler'
        print(json.dumps({'admissionChecks': records}, indent=2))
        sys.exit(0)
    assert not any(r.get('checkAdmission') for r in records), 'Exclude admission regression runs from timings'
    data = {label: [r for r in records if r['label'] == label] for label in ('before', 'after')}
    assert len(data['before']) == len(data['after'])
    print(json.dumps({'medians': {label: summarize(group) for label, group in data.items()},
                      'runs': data}, indent=2))
