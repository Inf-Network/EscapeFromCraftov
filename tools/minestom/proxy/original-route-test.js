const { test } = require('node:test')
const assert = require('node:assert/strict')
const { spawnSync } = require('node:child_process')
const python = process.env.SHOTS_PYTHON || 'python3'

test('the full competition route cannot share another account, map or proxy scenario', () => {
  for (const route of ['--inf-route', '--inf-route-first']) {
    for (const arg of ['--inf-match', '--inf-enroll', '--inf-route', '--inf-route-first', '--inf-play', '--mixed', '--probe']) {
      const result = spawnSync(process.execPath, ['social.js', route, arg], { cwd: __dirname, encoding: 'utf8', timeout: 5000 })
      assert.equal(result.status, 2)
      assert(result.stderr.includes(`Use ${route} alone`))
      assert.equal(result.stdout, '')
    }
  }
})

test('the idle teammate must stay in the bay even if the last frame looks correct', () => {
  const code = String.raw`from pathlib import Path
from tempfile import TemporaryDirectory
from types import SimpleNamespace
from original_route import check_stationary
with TemporaryDirectory() as d:
    run = Path(d)
    (run / 'game').mkdir()
    log = run / 'game' / 'console.log'
    b = SimpleNamespace(run=run, name='Bravo87654321')
    row = 'ROUTE Bravo87654321 15.50 65.00 96.50 -180.0\n'
    bad = row.replace('-180.0', '151.2')
    start = (15.5, 96.5)
    log.write_text(bad + row + 'HEADING A turn 151.2000 0.0000\nHEADING B move 180.0000 0.0000\n')
    check_stationary(b, start, len(bad))
    for segment in [bad + row * 600, 'HEADING B turn 151.2000 0.0000\n' + row,
                    row.replace('15.50', '15.51') + row, row.replace('65.00', '64.74'),
                    row.replace('-180.0', '-179.79'), row.replace('Bravo87654321','Alpha12345678'), row[:-1]]:
        log.write_text(row + segment)
        try:
            check_stationary(b, start, len(row))
        except RuntimeError:
            continue
        raise AssertionError('Invalid interval passed')`
  const result = spawnSync(python, ['-B', '-c', code], { cwd: __dirname, encoding: 'utf8', timeout: 5000 })
  assert.equal(result.status, 0, result.stderr)
})

test('the first bay copy preserves the complete first group, other maps and terrain', () => {
  const code = String.raw`from pathlib import Path
from tempfile import TemporaryDirectory
from original_route import first_bay
with TemporaryDirectory() as d:
    root = Path(d)
    source, target = root / 'source', root / 'copy'
    (source / 'maps').mkdir(parents=True)
    (source / 'templates').mkdir()
    terrain = Path('templates/fixture.mca')
    other = Path('maps/other.yml')
    point = Path('maps/proving.yml')
    (source / terrain).write_bytes(b'unchanged terrain')
    (source / other).write_text('id: other')
    (source / point).write_text('id: proving')
    try:
        first_bay(source, target)
    except RuntimeError:
        assert not target.exists()
    else:
        raise AssertionError('Unverified input accepted')
    export = Path('../../../build/world-content') / point
    if export.exists():
        full = export.read_bytes()
        (source / point).write_bytes(full)
        first_bay(source, target)
        reduced = (target / point).read_bytes()
        assert (source / point).read_bytes() == full
        expected = full.rpartition(b'  group: 1\n')[0] + b'  group: 1\n'
        assert reduced == expected + b'extracts:\n' + full.partition(b'extracts:\n')[2]
        assert reduced.count(b'  group: 1\n') == 3
        for f in [terrain, other]:
            assert (source / f).read_bytes() == (target / f).read_bytes()`
  const result = spawnSync(python, ['-B', '-c', code], { cwd: __dirname, encoding: 'utf8', timeout: 5000 })
  assert.equal(result.status, 0, result.stderr)
})

test('ignore an incomplete observation and never mix clients or spawn bays', () => {
  const code = String.raw`from pathlib import Path
from tempfile import TemporaryDirectory
from types import SimpleNamespace
from original_route import latest, check_bays
with TemporaryDirectory() as d:
    run = Path(d)
    (run / 'game').mkdir()
    log = run / 'game' / 'console.log'
    a = SimpleNamespace(run=run, name='Alpha12345678')
    b = SimpleNamespace(run=run, name='Bravo87654321')
    for index in range(4):
        old = f'ROUTE {a.name} {13.5+30*index} 65.00 95.50 -180.0\n'
        new = f'ROUTE {b.name} {15.5+30*index} 65.00 96.50 180.0\r\n'
        log.write_text('x'*18000+'\n'+old+new+f'ROUTE {a.name} 102.1 65.')
        left, right = check_bays(a, b)
        assert left == (13.5+30*index, 95.5) and right == (15.5+30*index, 96.5)
    offset = log.stat().st_size
    with log.open('a') as output:
        output.write('\n'+new)
    try:
        check_bays(a, b, offset)
    except RuntimeError:
        pass
    else:
        raise AssertionError('Accepted a position from before the disconnect')
    with log.open('a') as output:
        output.write(old)
    check_bays(a, b, offset)
    for pair in [old.replace(a.name, b.name)+new.replace(b.name, a.name),old+new.replace('105.5', '45.5'),old+old.replace(a.name, b.name),
                 old+new.replace('180.0','90.0'),old+new.replace('65.00','67.00'),old]:
        log.write_text(pair)
        try:
            check_bays(a, b)
        except RuntimeError:
            continue
        raise AssertionError(pair)`
  const result = spawnSync(python, ['-B', '-c', code], { cwd: __dirname, encoding: 'utf8', timeout: 5000 })
  assert.equal(result.status, 0, result.stderr)
})

test('release movement on a lost observation and fail instead of skipping the leg', () => {
  const code = String.raw`from types import SimpleNamespace
from unittest.mock import patch, Mock
import original_route
session = Mock()
client = SimpleNamespace(session=session, check_owner=lambda: None)
with patch('original_route.latest', side_effect=[(13.5,95.5), RuntimeError('missing')]):
    try:
        original_route.walk(client)
    except RuntimeError as error:
        assert str(error) == 'missing'
    else:
        raise AssertionError('Missing telemetry was ignored')
session.down.assert_called_once_with('w')
session.up.assert_called_once_with('w')`
  const result = spawnSync(python, ['-B', '-c', code], { cwd: __dirname, encoding: 'utf8', timeout: 5000 })
  assert.equal(result.status, 0, result.stderr)
})
