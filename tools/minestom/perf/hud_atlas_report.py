"""Recompute each renderer measurement per JVM first, then compare paired runs."""
import argparse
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


def collect(folder):
    fields = ['version', 'scene', 'stage', 'sample', 'frames', 'bytes_per_frame', 'ns_per_frame', 'cpu_ns_per_frame']
    rows = []
    for mode, count in RUNS.items():
        for i in range(1, count + 1):
            run = mode + str(i)
            with (folder / (run + '.csv')).open(encoding='utf-8', newline='') as stream:
                reader = csv.DictReader(stream)
                if reader.fieldnames != fields:
                    raise ValueError(f'Invalid benchmark columns in {run}')
                for row in reader:
                    baseline = (row['version'] == 'before') == (i % 2 == 1)
                    rows.append(dict(run=run, revision='baseline' if baseline else 'candidate', **row))
    validate(rows)
    writer = csv.DictWriter(sys.stdout, fieldnames=['run', 'revision', *fields], lineterminator='\n')
    writer.writeheader()
    writer.writerows(rows)


def validate(rows):
    samples = defaultdict(dict)
    for row in rows:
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
    if len(samples) != sum(RUNS.values()) * len(SCENES) * len(STAGES) * 2 or any(
            len(series) != 7 for series in samples.values()):
        raise ValueError('Incomplete sample set')
    return samples


def report(path):
    with path.open(encoding='utf-8', newline='') as stream:
        samples = validate(csv.DictReader(stream))
    for mode, count in RUNS.items():
        for scene in SCENES:
            for stage in STAGES:
                for metric, name in enumerate(METRICS):
                    def value(index, revision):
                        series = samples[mode + str(index), scene, stage, revision]
                        return median(row[metric] for row in series.values())
                    old, new = ([value(i, revision) for i in range(1, count + 1)]
                                for revision in ('baseline', 'candidate'))
                    wins = sum(b < a for a, b in zip(old, new))
                    a, b = median(old), median(new)
                    print(f'{mode} {scene} {stage} {name} {a:.2f} -> {b:.2f} ({(b/a-1)*100:+.2f}%, lower {wins}/{count})')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--collect', action='store_true', help='Combine 15 alternating benchmark CSV files on stdout')
    parser.add_argument('source', type=Path)
    args = parser.parse_args()
    (collect if args.collect else report)(args.source)
