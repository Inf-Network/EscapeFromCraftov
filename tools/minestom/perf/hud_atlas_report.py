"""Recompute each renderer measurement per JVM first, then compare paired runs."""
import csv
import math
from collections import defaultdict
from pathlib import Path
from statistics import median
import sys


SCENES = ('FULL', 'LEGACY_HAND', 'NATIVE_LAYERS')
STAGES = ('RENDER', 'RENDER_ADD', 'RENDER_UPDATE')
METRICS = ('bytes_per_frame', 'cpu_ns_per_frame', 'ns_per_frame')
RUNS = {'round': 3, 'batch': 6, 'steady': 6}


def report(path):
    samples = defaultdict(dict)
    with path.open(encoding='utf-8', newline='') as stream:
        for row in csv.DictReader(stream):
            run, scene, stage = row['run'], row['scene'], row['stage']
            mode, index = run[:-1], int(run[-1])
            revision, version, sample = row['revision'], row['version'], int(row['sample'])
            if not (mode in RUNS and 1 <= index <= RUNS[mode] and scene in SCENES and stage in STAGES
                    and version in ('before', 'after') and revision in ('candidate', 'baseline')
                    and (revision == 'baseline') == ((version == 'before') == (index % 2 == 1))
                    and 1 <= sample <= 7 and int(row['frames']) == 3072):
                raise ValueError(f'Unexpected sample {row}')
            series = samples[run, scene, stage, revision]
            values = tuple(float(row[k]) for k in METRICS)
            if sample in series or not all(math.isfinite(v) and v > 0 for v in values):
                raise ValueError(f'Invalid or duplicate sample {row}')
            series[sample] = values
    for mode, count in RUNS.items():
        for scene in SCENES:
            for stage in STAGES:
                for metric, name in enumerate(METRICS):
                    def value(index, revision):
                        series = samples[mode + str(index), scene, stage, revision]
                        if len(series) != 7:
                            raise ValueError(f'Incomplete sample {mode}{index} {scene} {stage} {revision}')
                        return median(row[metric] for row in series.values())
                    old, new = ([value(i, revision) for i in range(1, count + 1)]
                                for revision in ('baseline', 'candidate'))
                    wins = sum(b < a for a, b in zip(old, new))
                    a, b = median(old), median(new)
                    print(f'{mode} {scene} {stage} {name} {a:.2f} -> {b:.2f} ({(b/a-1)*100:+.2f}%, lower {wins}/{count})')


if __name__ == '__main__':
    report(Path(sys.argv[1]))
