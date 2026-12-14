const { test } = require('node:test')
const assert = require('node:assert/strict')
const { spawnSync } = require('node:child_process')
const python = process.env.SHOTS_PYTHON || 'python3'

test('the full competition route cannot share another account, map or proxy scenario', () => {
  for (const arg of ['--inf-match', '--inf-enroll', '--inf-route', '--inf-play', '--mixed', '--probe']) {
    const result = spawnSync(process.execPath, ['social.js', '--inf-route', arg], { cwd: __dirname, encoding: 'utf8', timeout: 5000 })
    assert.equal(result.status, 2)
    assert.match(result.stderr, /Use --inf-route alone/)
    assert.equal(result.stdout, '')
  }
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
