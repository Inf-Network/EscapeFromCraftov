"""Summarize all attempts from heap-run.sh, including the failed guard checks."""
import hashlib
import json
import re
import sys
from pathlib import Path
from statistics import mean, median

from report import check_heap, collect, summarize

ORDER = ('before', 'after', 'after', 'before') * 2
SAMPLES = {'lobby': 6, 'same': 11, 'parallel': 11, 'repeat': 11, 'released': 16}


def gc_metrics(log):
    # GC logs start at JVM launch, before the tick monitor is installed. Keep that
    # wider window explicit and exclude the forced diagnostic collection entirely.
    prefix, forced, _ = log.partition('Pause Full (Diagnostic Command)')
    assert forced and 'Using G1' in prefix, 'Missing G1 or diagnostic collection'
    pauses = [line for line in prefix.splitlines() if ' Pause ' in line]
    times = [float(re.search(r'([\d.]+)ms$', line).group(1)) for line in pauses]
    capacities = [int(value) for value in re.findall(r'->\d+M\((\d+)M\)', prefix)]
    assert capacities and times
    return dict(gcPauses=len(times), gcPauseMs=round(sum(times), 3), gcMaxMs=max(times),
                gcFull=sum('Pause Full' in line for line in pauses),
                gcPinned=prefix.count('Evacuation Failure: Pinned'), gcLastCapacityMiB=capacities[-1])


def sample_check(run):
    assert [phase['name'] for phase in run['phases']] == list(SAMPLES)
    assert [phase['raids'] for phase in run['phases']] == [0, 1, 4, 4, 0]
    for phase in run['phases']:
        samples = run['rss'][phase['name']]
        assert phase['online'] == 8 and len(samples) == SAMPLES[phase['name']] and min(samples) > 0
        assert abs(mean(samples) - phase['rssMiB']) <= .00501
        if phase['raids']:
            assert phase['visibleGuards'] > 0 and phase['markerUpdates'] == 0
    run['peakSampleMiB'] = max(max(row) for row in run['rss'].values())
    run['nightRaids'] = sum(phase['nights'] for phase in run['phases'])


def attempts(series):
    used = set()
    accepted = 0
    for line in (series / 'attempts').read_text().splitlines():
        label, status, name = line.split()
        assert accepted < len(ORDER) and label == ORDER[accepted], 'Unexpected order'
        assert re.fullmatch(label + r'-[a-zA-Z0-9]+', name)
        output = (series / name).read_text()
        folder = Path(output.splitlines()[0].rsplit(' ', 1)[0]).resolve()
        assert folder.parent == series.parent and folder.name.startswith('raid-' + label + '-')
        assert folder not in used, 'Repeated run directory'
        used.add(folder)
        server = (folder / 'server.log').read_text()
        gc = (folder / 'gc.log').read_text()
        port = 26215 if label == 'before' else 26216
        assert f'127.0.0.1:{port} maps=' in server
        assert 'stopped successfully' in server and 'ERROR' not in server and 'Exception' not in server
        entry = dict(label=label, status=status, directory=folder.name, driver=name,
                     sha256={key: hashlib.sha256(text.encode()).hexdigest()
                             for key, text in [('driver', output), ('server', server), ('gc', gc)]})
        if status == 'failed':
            error = re.search(r'AssertionError \[ERR_ASSERTION\]: (\w+ had no visible guards)', output)
            assert error and not (folder / 'report.json').exists(), 'Unexpected failure'
            times = [float(s.split()[2]) for s in server.splitlines() if s.startswith('tick ')]
            entry.update(reason=error[1], partial=[json.loads(s) for s in output.splitlines() if s.startswith('{"')],
                         loggedTicks=len(times), maxLoggedMs=round(max(times), 3))
        else:
            assert status == 'ok'
            record = collect(folder, heap_trial=True)
            assert record['label'] == label
            sample_check(record)
            record.update(gc_metrics(gc))
            entry['sha256']['report'] = hashlib.sha256((folder / 'report.json').read_bytes()).hexdigest()
            entry['run'] = record
            accepted += 1
        yield entry
    assert accepted == len(ORDER), 'Incomplete series'


def comparison(series):
    entries = list(attempts(series))
    runs = [e['run'] for e in entries if e['status'] == 'ok']
    check_heap(runs)
    assert len({r['pocketValue'] for r in runs}) == 1
    assert len({r['phases'][0]['chunks'] for r in runs}) == 1
    medians = {}
    for label in ('before', 'after'):
        group = [r for r in runs if r['label'] == label]
        stats = summarize(group)
        for key in ('peakSampleMiB', 'monotonicTps', 'tickWorkP99', 'gcPauses', 'gcPauseMs', 'gcMaxMs', 'gcLastCapacityMiB'):
            stats[key] = round(median(r[key] for r in group), 5)
        medians[label] = stats
    pairs = []
    for i in range(0, len(runs), 2):
        a, b = sorted(runs[i:i + 2], key=lambda r: r['label'] != 'before')
        pairs.append(dict(repeatMiB=round(b['phases'][3]['rssMiB'] - a['phases'][3]['rssMiB'], 2),
                          releasedMiB=round(b['phases'][4]['rssMiB'] - a['phases'][4]['rssMiB'], 2),
                          cpuSec=round(b['processCpuSec'] - a['processCpuSec'], 2)))
    return dict(base=(series / 'base').read_text().strip(), medians=medians,
                paired64Minus128=pairs, attempts=entries)


if __name__ == '__main__':
    if not __debug__ or len(sys.argv) != 2:
        sys.exit('Use python3 heap_report.py <series directory> with assertions enabled')
    print(json.dumps(comparison(Path(sys.argv[1]).resolve()), ensure_ascii=False, allow_nan=False, indent=2))
