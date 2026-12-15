"""Compare matched rotation series. Export only aggregates and input/evidence fingerprints."""
import argparse
import json
from pathlib import Path
from statistics import median

from rotation_report import input_digest, MAPS

ROOT = Path(__file__).resolve().parents[3]


def project(trial):
    if 'rejected' in trial:
        return trial
    assert trial['settlements'] == [8, 8, 8] and trial['retainedWarmTicks'] >= 100
    fields = ('mode', 'jar', 'inputs', 'logSha256', 'totalAllocatedMiB', 'recoveryMs', 'workP99ms',
              'workMaxMs', 'intervalP99', 'processCpuSec', 'retainedWarmTicks', 'slowTicks', 'tps')
    result = {key: trial[key] for key in fields}
    phases = trial['phases']
    assert [p['raids'] for p in phases] == [0, 1, 4, 4, 0] and phases[0]['chunks'] == phases[4]['chunks']
    result['chunkCounts'] = [p['chunks'] for p in phases]
    result.update(releasedRssMiB=phases[-1]['rssMiB'], releasedAllocatedMiB=phases[-1]['allocatedMiB'],
                  warmChunks=phases[0]['chunks'], activeChunks=phases[3]['chunks'])
    if trial['mode'] == 'diagnostic':
        assert len(trial['captures']) == 5
        result['live'] = [{k: c[k] for k in ('name', 'liveBytes', 'instances')} for c in trial['captures']]
    if trial['mode'] == 'rotation':
        data = trial['rotation']
        result['window'] = data['cycleWindow']
        result['traceSha256'] = data['traceSha256']
        result['maps'] = {key: {field: m[field] for field in ('warm', 'copied', 'unloaded', 'warmMs')} |
                          {'payloadBytes': m['phases']['replacement']['payloadBytes']} for key, m in data['maps'].items()}
        assert set(result['maps']) == set(MAPS)
        if 'allocationSamples' in data:
            result['allocationSamples'] = data['allocationSamples']
    return result


def matched(reports, arm, warm):
    # Match the complete phase vector. A larger lobby may increase RSS without changing the
    # raid delta. Keep every such attempt visible, and never silently pick the fastest three.
    cohort = [r for r in reports if r['arm'] == arm and 'rejected' not in r and r['warmChunks'] == warm]
    assert len({tuple(r['chunkCounts']) for r in cohort}) == 1, 'Different active chunk counts'
    regular = [r for r in cohort if r['mode'] == 'rotation' and 'allocationSamples' not in r]
    assert len(regular) == 3, f'Need exactly three complete {arm} rotations at {warm} warm chunks'
    assert sum('allocationSamples' in r for r in cohort) == 1, 'Need one matching profiled rotation'
    assert sum(r['mode'] == 'diagnostic' for r in cohort) == 1, 'Need a matching diagnostic'
    return regular


def compare(series, warm):
    # The dependency directories must differ only in the server JAR. Inspect the same content again.
    control, candidate = ROOT / 'build/control-lib', ROOT / 'platform/minestom/build/install/craftov/lib'
    files = {p.name for p in control.iterdir()}
    assert files == {p.name for p in candidate.iterdir()} and 'minestom.jar' in files
    assert all((control / file).read_bytes() == (candidate / file).read_bytes() for file in files - {'minestom.jar'})
    hashes = {key: input_digest(folder, ROOT / 'build/world-content') for key, folder in
              [('control', control), ('candidate', candidate)]}
    assert hashes['control'] != hashes['candidate']
    reports, inputs, logs, sizes = [], set(), set(), set()
    for path in series:
        trials = json.loads(path.read_text())
        assert trials and 'rejected' not in trials[-1]
        arm = 'control' if trials[-1].get('rotationControl') else 'candidate'
        for trial in trials:
            result = project(trial)
            fingerprint = result.get('serverSha256') or result['logSha256']['server']
            assert fingerprint not in logs, 'Duplicate sample'
            logs.add(fingerprint)
            if 'rejected' not in trial:
                assert hashes[arm] == trial['inputs']
                inputs.add(tuple(trial[k] for k in ('java', 'node', 'os', 'spawnSeed')))
                if result['warmChunks'] == warm:
                    sizes.add(tuple(result['chunkCounts']))
                else:
                    result['excluded'] = 'different warm chunk count'
                for stats in result.get('maps', {}).values():
                    assert stats['copied'] == (stats['warm'] if arm == 'candidate' else 0)
            reports.append(dict(arm=arm, **result))
    assert len(inputs) == len(sizes) == 1, 'Need identical inputs and phase counts within the selected group'
    metrics = {}
    for arm in hashes:
        regular = matched(reports, arm, warm)
        metrics[arm] = {field: median(r[field] for r in regular) for field in (
            'totalAllocatedMiB', 'releasedRssMiB', 'releasedAllocatedMiB', 'recoveryMs', 'workP99ms',
            'intervalP99', 'processCpuSec')}
        metrics[arm]['windowBytes'] = median(r['window']['allocatedBytes'] for r in regular)
    return dict(warmChunks=warm, environment=dict(zip(('java', 'node', 'os', 'spawnSeed'), inputs.pop())),
                unprofiledRotationMedians=metrics, trials=reports)


if __name__ == '__main__':
    if not __debug__:
        raise RuntimeError('Run without -O to preserve all consistency checks')
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('series', type=Path, nargs='+', help='Ordered memory.json summaries from memory_report.py')
    parser.add_argument('--warm', type=int, required=True, help='Expected lobby chunk count fixed before comparison')
    args = parser.parse_args()
    print(json.dumps(compare(args.series, args.warm), indent=2))
