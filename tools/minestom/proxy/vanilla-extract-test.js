const { test } = require('node:test')
const assert = require('node:assert/strict')
const { spawnSync } = require('node:child_process')

test('original-map extraction requires exactly one known vanilla version', () => {
  for (const args of [['--auth-extract'], ['--auth-extract='], ['--auth-extract=26.5'], ['--auth-extract=26.4=26.4'],
    ...['--auth-solo=26.4', '--auth-extract=26.4', '--inf-route', '--inf-match', '--mixed', '--proxy44', '--probe']
      .map(arg => ['--auth-extract=1.21.11', arg])]) {
    const run = spawnSync(process.execPath, ['social.js', ...args], { cwd: __dirname, timeout: 5000, encoding: 'utf8' })
    assert.equal(run.status, 2)
    assert.match(run.stderr, /Use --auth-extract=VERSION alone/)
    assert.equal(run.stdout, '')
  }
})

test('a successful solo exit cannot be a duplicate, abandoned or unfinished raid', () => {
  const program = String.raw`from auth_play import check_extraction, check_settlement
report = {'map': '试验场', 'outcome': '撤离成功 · 常驻撤离点'}
profile = {'uuid': 'one', 'reports': [report], 'stats': {'extracts': 1, 'raids': 1}}
check_extraction(profile, 'one')
for patch in [{'reports': []}, {'reports': [report, report]}, {'uuid': 'someone-else'},
              {'reports': [dict(report, outcome='已放弃')]}, {'reports': [dict(report, outcome='撤离成功 · 付费撤离点')]}, {'reports': [dict(report, map='other')]},
              {'activeRaid': 1}, {'deployment': {'raid': 1}}, {'stats': {'raids': 1}},
              {'stats': {'raids': 2, 'extracts': 1}}, {'stats': {'raids': 1, 'extracts': 2}}]:
    try:
        check_extraction(dict(profile, **patch), 'one')
    except RuntimeError:
        continue
    raise AssertionError(patch)
try:
    check_settlement(profile, 'one')
except RuntimeError:
    pass
else:
    raise AssertionError('Expected ordinary abandonment check to stay independent')`
  const run = spawnSync(process.env.SHOTS_PYTHON || 'python3', ['-B', '-c', program], { cwd: __dirname, timeout: 5000, encoding: 'utf8' })
  assert.equal(run.status, 0, run.stderr)
})
