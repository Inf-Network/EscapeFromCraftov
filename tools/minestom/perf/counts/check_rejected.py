"""Replay timing failures without treating rejected trials as benchmark results."""
import hashlib
import json
import sys
from pathlib import Path
from zipfile import ZipFile

from report import PHASES, ROW, inspect, paired, phase, require, verify


def check(source):
    trial = json.loads(source.read_text())
    records = trial['records']
    if trial['status'] == 'rejected-pair':
        # A rejected attempt must bracket the same planned pair with new synthetic players.
        number = trial['pair']
        require(type(number) is int and 1 <= number <= 3 and trial['attempt'] == 1, 'Invalid attempt')
        require(source.stem.endswith('-rejected'), 'Missing accepted series name')
        accepted = verify(source.with_name(source.stem.removesuffix('-rejected') + '.json'))['records']
        start = 2 * (number - 1)
        require(len(records) == 2 and records[0]['tag'] == records[1]['tag'], 'Expected one complete pair')
        require(all(r['tag'] != records[0]['tag'] for r in accepted), 'Reused pair')
        for i, r in enumerate(records):
            for key in ('target', 'java', 'os', 'jvm', 'build', 'terrain', 'terrainFiles', 'pack', 'packHash',
                        'mineflayer', 'node', 'jars', 'probe'):
                require(r[key] == accepted[start + i][key], 'Different ' + key)
        ordered = accepted[:start] + records + accepted[start:]
        require(all(a['finishedUtc'] < b['startUtc'] for a, b in zip(ordered, ordered[1:])), 'Wrong trial order')
    else:
        require(trial['status'] == 'rejected' and [r['target'] for r in records] == paired['ORDER'],
                'Expected one rejected six-run series')
    errors = []
    with ZipFile(source.with_suffix('.zip')) as archive:
        require(archive.namelist() == [f'{i}.bin' for i in range(1, len(records) + 1)], 'Wrong trace set')
        for index, record in enumerate(records, 1):
            data = archive.read(f'{index}.bin')
            require(hashlib.sha256(data).hexdigest() == record['trace'], 'Trace fingerprint')
            try:
                paired['check_run'](record)
            except ValueError as error:
                require(str(error) == 'Bad ps sample', 'Unexpected sampling failure')
                errors.append(dict(leg=index, engine=record['target'], reason=str(error)))
                for name, points in record['phases'].items():
                    for second, (ms, _, _) in enumerate(points):
                        if abs(ms - second * 1000) >= 500:
                            print(index, name, second, 'sample error (ms)', round(ms - second * 1000, 3))
            try:
                inspect(record, data)
            except ValueError as error:
                require(str(error) in ('Wall clock vs ps', 'Input timing drift', 'JVM clock discontinuity'),
                        'Unexpected tick failure')
                times = dict(record['phases'], launch=record['launch'])
                deltas = {k: round(end - start - times[k][-1][0] + times[k][0][0], 3)
                          for k, (start, end) in record['windows'].items()}
                errors.append(dict(leg=index, engine=record['target'], reason=str(error), deltasMs=deltas))
                origin = record['windows']['raid'][0]
                offsets = [ms - origin - i * 500 for i, (ms, _) in enumerate(record['inputs'])]
                worst = max(range(len(offsets)), key=lambda i: abs(offsets[i]))
                if str(error) == 'JVM clock discontinuity':
                    # Reconstruct the failed threshold from the two original clocks. Never adjust
                    # timestamps or reuse a shifted window for an accepted performance estimate.
                    ticks = list(ROW.iter_unpack(data))
                    wall, monotonic = ticks[0][:2]
                    skew = [abs((t[1] - monotonic) / 1e6 - (t[0] - wall)) for t in ticks]
                    errors[-1].update(maxClockSkewMs=round(max(skew), 3),
                                      firstInvalidTick=next(i for i, value in enumerate(skew, 1) if value >= 10))
                elif trial['status'] == 'rejected-pair' and str(error) == 'Input timing drift':
                    # inspect stops at the first problem. Independently check the clock
                    # windows, player counts, saved seats and positions on the rejected leg.
                    ticks = list(ROW.iter_unpack(data))
                    for name in PHASES:
                        phase(record, name, ticks)
                    errors[-1].update(inputNumber=worst + 1, offsetMs=offsets[worst],
                                      lateInputs=[[i + 1, value] for i, value in enumerate(offsets) if abs(value) >= 100])
                print(index, 'max input error (ms)', abs(offsets[worst]))
    require(errors and errors == trial['errors'], 'Rejection record does not match traces')
    print(source.name, errors)


if __name__ == '__main__':
    if len(sys.argv) < 2:
        raise SystemExit('Pass the paths to the rejected JSON files')
    for arg in sys.argv[1:]:
        check(Path(arg))
