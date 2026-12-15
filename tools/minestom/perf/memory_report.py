"""Run isolated eight-player trials and export aggregate memory evidence only."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import shutil
import statistics
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[3]
BUILD = ROOT / 'build'
PHASES = ('lobby', 'same', 'parallel', 'repeat', 'released')
APP = 'net.infnetwork.snowball.craftov.minestom.'
WATCH = ['world.Terrain$StaticChunk', 'world.Worlds$Template$1', 'Game$Seat', 'Game$Raid',
         'encounter.Actions', 'encounter.ai.Guards', 'loot.Crates']


def histogram(text):
    count, size = map(int, re.search(r'^Total\s+(\d+)\s+(\d+)\s*$', text, re.M).groups())
    rows = [(name, int(n), int(b)) for n, b, name in re.findall(
        r'^\s*\d+:\s+(\d+)\s+(\d+)\s+(\S+)', text, re.M)]
    assert sum(n for _, n, _ in rows) == count and sum(b for _, _, b in rows) == size
    # Do not export hidden-class addresses, JVM process identifiers or the tail of the histogram.
    assert all('/' not in name for name, _, _ in rows[:15])
    counts = {name: n for name, n, _ in rows}
    watched = {name: counts.get(APP + name, 0) for name in WATCH}
    return dict(liveBytes=size, objects=count, top15=rows[:15], instances=watched)


def native(text):
    total = int(re.search(r'^Total: reserved=\d+KB, committed=(\d+)KB', text, re.M)[1])
    values = {key: int(size) for key, size in re.findall(
        r'^-\s+(.+?) \(reserved=\d+KB, committed=(\d+)KB', text, re.M)}
    assert {'Java Heap', 'GC', 'Code', 'Thread', 'Metaspace', 'Native Memory Tracking'} <= values.keys()
    # HotSpot omits categories below 1 KiB and rounds the others independently.
    assert abs(sum(values.values()) - total) <= len(values)
    return dict(totalCommittedKiB=total, nonHeapCommittedKiB=total - values['Java Heap'], committedKiB=values)


def collect(folder, mode):
    report = json.loads((folder / 'report.json').read_text())
    assert '-Dcraftov.guardProbe=true' not in report['jvm'], 'Guard diagnostics are not memory measurements'
    log = (folder / 'server.log').read_text()
    gc = (folder / 'gc.log').read_text()
    assert 'Using G1' in gc and 'Craftov tick scheduler=paced tps=20' in log
    assert 'stopped successfully' in log and 'ERROR' not in log and 'Exception' not in log
    assert report['mode'] == mode and report['settlements'] == [8] * 3
    assert ('-XX:NativeMemoryTracking=summary' in report['jvm']) == (mode == 'diagnostic')
    assert all(flag in report['jvm'] for flag in ('-Xms128m', '-Xmx1024m', '-XX:+UseG1GC', '-Dminestom.chunk-view-distance=6'))
    assert log.count('在线 8 · 活动对局 0 · 保留席位 0') >= 3
    assert log.count('\nopen ') == log.count('\nclose ') == 9 and log.count('\nspawn ') == 24
    assert report['retainedWarmTicks'] >= 100
    ticks = [line.split() for line in log.splitlines() if line.startswith('tick ')][:report['heapTicks']]
    assert len(ticks) == report['heapTicks']
    elapsed = (int(ticks[-1][11]) - int(ticks[0][11])) / 1e9
    pauses = [float(ms) for ms in re.findall(r' Pause .*? ([\d.]+)ms$', gc, re.M)]
    inspections = [float(ms) for ms in re.findall(r' Pause Full \(Heap Inspection Initiated GC\).*? ([\d.]+)ms$', gc, re.M)]
    assert len(inspections) == len(report['captures']) == (5 if mode == 'diagnostic' else 0)
    assert gc.count('Pause Full') == len(inspections)
    report.update(tps=round((len(ticks)-1) / elapsed, 3), gcPauses=len(pauses), gcPauseMs=round(sum(pauses), 3),
                  inspectionMs=inspections, peakSampleMiB=max(max(v) for v in report['rss'].values()),
                  maxDirectBytes=max(int(t[16]) for t in ticks), slowTicks=sum(float(t[2]) > 50 for t in ticks))
    assert [p['name'] for p in report['phases']] == list(PHASES)
    for phase, n in zip(report['phases'], (6, 11, 11, 11, 16)):
        name = phase['name']
        rss = report['rss'][name]
        assert len(rss) == n and min(rss) > 0 and abs(statistics.mean(rss) - phase['rssMiB']) <= .00501
        assert phase['online'] == 8 and (not phase['raids'] or phase['visibleGuards'] > 0 and phase['markerUpdates'] == 0)
    assert ('-Dcraftov.rotationProbe=true' in report['jvm']) == (mode == 'rotation')
    if mode == 'rotation':
        import rotation_report
        report['rotation'] = rotation_report.collect(folder, BUILD / 'world-content/templates', log, ticks, report)
    if mode == 'diagnostic':
        assert [p['name'] for p in report['captures']] == list(PHASES)
    for phase, point in zip(report['phases'], report['captures']):
        name = point['name']
        point.update(histogram((folder / (name + '.histo')).read_text()))
        point.update(native((folder / (name + '.nmt')).read_text()))
        # A class histogram follows a live collection. Check all the watched types even on
        # the warm stages: an omitted class then really means a count of zero.
        for key, value in point['instances'].items():
            expected = phase['raids']
            if key == 'world.Terrain$StaticChunk':
                expected = phase['chunks']
            elif key == 'Game$Seat' and expected:
                expected = 8
            assert value == expected, (name, key, value, expected)
        point['diagnosticWindowMs'] = point.pop('pauseWindowMs')
    report['logSha256'] = {key: hashlib.sha256(text.encode()).hexdigest() for key, text in [('server', log), ('gc', gc)]}
    del report['label']
    return report


def attempt(output, mode):
    match = re.search(r'^(.+/raid-' + mode + r'-[a-zA-Z0-9]+) (\d+)$', output, re.M)
    if not match:
        raise RuntimeError('Probe failed before startup, check the build and the selected port')
    path = match[1]
    folder = Path(path).resolve(strict=True)
    assert folder == Path(path) and folder.parent == BUILD and re.fullmatch(f'raid-{mode}-[a-zA-Z0-9]+', folder.name)
    assert not (folder / 'guards.json').exists(), 'Guard diagnostics are not memory measurements'
    if (folder / 'report.json').is_file():
        return folder, collect(folder, mode)
    failed = re.search(r'AssertionError \[ERR_ASSERTION\]: (same|parallel|repeat) had no visible guards', output)
    log = (folder / 'server.log').read_text()
    assert failed and 'stopped successfully' in log and 'ERROR' not in log, 'Unexpected failure, inspect local trial'
    return folder, dict(mode=mode, rejected=failed[1] + ' had no visible guards',
                        serverSha256=hashlib.sha256(log.encode()).hexdigest())


def finish_trial(result, mode, seen):
    """Only the live runner can vouch for a stopped child. Never clean up imported logs."""
    paths = re.findall(r'^MEMORY_TRIAL_DIR (.+)$', result.stdout, re.M)
    if len(paths) != 1:
        raise RuntimeError(f'Cannot identify the trial directory. Check {BUILD} for a retained raid-{mode}-* folder')
    folder = Path(paths[0])
    if (folder.parent != BUILD or not re.fullmatch(f'raid-{mode}-[a-zA-Z0-9]+', folder.name)
            or not folder.is_dir() or folder.resolve(strict=True) != folder or folder in seen):
        raise RuntimeError(f'Unrecognized or repeated trial directory. No cleanup performed: {folder}')
    before = folder.stat()
    try:
        starts = re.findall(r'^' + re.escape(str(folder)) + r' ([1-9][0-9]*)$', result.stdout, re.M)
        stops = re.findall(r'^MEMORY_TRIAL_STOPPED (.+)$', result.stdout, re.M)
        if len(starts) != 1 or stops != [f'{folder} {starts[0]}']:
            raise RuntimeError('Missing matching JVM exit and listener release receipt')
        source, data = attempt(result.stdout, mode)
        if source != folder or result.returncode != int('rejected' in data):
            raise RuntimeError('Trial output does not match the completed child')
        after = folder.lstat()
        if folder.resolve(strict=True) != folder or (before.st_dev, before.st_ino) != (after.st_dev, after.st_ino):
            raise RuntimeError('Trial directory changed during verification')
        shutil.rmtree(folder)
        return folder, data
    except BaseException:
        print(f'Trial files may remain at {folder}. Inspect before removal.', file=sys.stderr)
        raise


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    count = parser.add_mutually_exclusive_group()
    count.add_argument('--rotation', type=int, choices=range(1, 6), help='Template trace trials instead of memory pairs')
    count.add_argument('--pairs', type=int, choices=range(1, 6), default=3)
    parser.add_argument('--collect', nargs='+', type=Path, help='Review previous run.js logs in order, without launching or deleting anything')
    args = parser.parse_args()
    if not __debug__ or not (ROOT / '.git').is_file():
        raise RuntimeError('Use a linked worktree with Python assertions enabled')
    series = Path(tempfile.mkdtemp(dir=BUILD, prefix='memory-map-'))
    print(series, flush=True)
    trials = []
    logs = iter(args.collect or [])
    seen = set()
    modes = ('rotation',) * args.rotation if args.rotation else ('baseline', 'diagnostic') * args.pairs
    for mode in modes:
        for _ in range(4):
            if args.collect:
                folder, data = attempt(next(logs).read_text(), mode)
            else:
                result = subprocess.run(['node', 'tools/minestom/perf/run.js', 'memory', mode], cwd=ROOT,
                                        text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
                folder, data = finish_trial(result, mode, seen)
            assert folder not in seen, 'Repeated trial'
            seen.add(folder)
            trials.append(data)
            print(mode, data.get('rejected', 'passed'), flush=True)
            if 'rejected' not in data:
                break
        else:
            raise RuntimeError('Four consecutive rounds without visible guards')
    assert next(logs, None) is None
    valid = [trial for trial in trials if 'rejected' not in trial]
    assert len({(t['jar'], t['inputs'], t['java'], t['node'], t['spawnSeed'], t['os'],
                 'allocationSamples' in t.get('rotation', {})) for t in valid}) == 1
    (series / 'memory.json').write_text(json.dumps(trials, ensure_ascii=False, indent=2) + '\n')


if __name__ == '__main__':
    main()
