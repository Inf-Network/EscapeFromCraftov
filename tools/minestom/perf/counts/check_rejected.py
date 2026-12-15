"""Replay timing failures without treating rejected trials as benchmark results."""
import hashlib
import json
import sys
from pathlib import Path
from zipfile import ZipFile

from report import inspect, paired, require


def check(source):
    trial = json.loads(source.read_text())
    records = trial['records']
    require(trial['status'] == 'rejected' and [r['target'] for r in records] == paired['ORDER'],
            'Expected one rejected six-run series')
    errors = []
    with ZipFile(source.with_suffix('.zip')) as archive:
        require(archive.namelist() == [f'{i}.bin' for i in range(1, 7)], 'Wrong trace set')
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
                require(str(error) in ('Wall clock vs ps', 'Input timing drift'), 'Unexpected tick failure')
                times = dict(record['phases'], launch=record['launch'])
                deltas = {k: round(end - start - times[k][-1][0] + times[k][0][0], 3)
                          for k, (start, end) in record['windows'].items()}
                errors.append(dict(leg=index, engine=record['target'], reason=str(error), deltasMs=deltas))
                origin = record['windows']['raid'][0]
                print(index, 'max input error (ms)', max(abs(ms - origin - i * 500)
                                                          for i, (ms, _) in enumerate(record['inputs'])))
    require(errors and errors == trial['errors'], 'Rejection record does not match traces')
    print(source.name, errors)


if __name__ == '__main__':
    if len(sys.argv) < 2:
        raise SystemExit('Pass the paths to the rejected JSON files')
    for arg in sys.argv[1:]:
        check(Path(arg))
