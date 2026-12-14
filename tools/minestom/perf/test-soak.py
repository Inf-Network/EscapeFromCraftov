"""Exercise audit failures on copies of a finished soak or two-round smoke run."""
import json
import sys
from pathlib import Path
from tempfile import TemporaryDirectory

from soak import EMPTY, collect


def exercise(source, work):
    log = (source / 'server.log').read_text()
    report = json.loads((source / 'report.json').read_text())
    (work / 'report.json').write_text(json.dumps(report))
    copied = work / 'server.log'
    copied.write_text(log)
    result = collect(work, smoke=True)
    assert len(result['intervalsOver75ms']) == result['overall']['gapsOver75ms']
    assert result['counts']['close'] == 4 * report['rounds']
    assert result['counts']['spawn'] == 8 * report['rounds']
    assert result['overall']['gcCount'] == sum(p['gcCount'] for p in result['phases'].values())

    def reject(changed, reason, smoke=True):
        copied.write_text(changed)
        try:
            collect(work, smoke)
        except ValueError as error:
            if reason in str(error):
                print('PASS rejected', reason)
                return
            raise
        raise AssertionError(f'Accepted {reason}')

    if result['overall']['seconds'] < 600:
        reject(log, 'Less than 10 minutes', smoke=False)
    reject(log + log, 'one clean loopback run')
    reject(log.replace(EMPTY, 'unreleased', 1), 'Missing events')
    reject(log.replace('\nspawn ', '\nomitted ', 1), 'Missing events')
    # Keep the counts intact but retire a different generation on the second round.
    retire = [line for line in log.splitlines() if line.startswith('base-close ')][3]
    reject(log.replace(retire, 'base-close unknown'), 'Template generation')
    rows = [line for line in log.splitlines() if line.startswith('tick ')]
    for idx, field, value, reason in [(report['phases'][1]['start'], 3, '7', 'eight players'),
                                      (report['phases'][1]['released'] - 99, 7, '9999', 'Incomplete release')]:
        fields = rows[idx].split()
        fields[field] = value
        reject(log.replace(rows[idx], ' '.join(fields)), reason)


if __name__ == '__main__':
    folder = Path(sys.argv[1])
    with TemporaryDirectory(dir=folder.parent) as scratch:
        exercise(folder, Path(scratch))
