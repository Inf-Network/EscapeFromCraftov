"""Exercise the parity check's failure paths using copies, without touching the export or installDist."""
import os
import shutil
import subprocess
import tempfile
from pathlib import Path
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[3]
LIB = ROOT / 'platform/minestom/build/install/craftov/lib'
BASELINE = ROOT / 'build/baseline-lib/minestom.jar'
EVIDENCE = Path('docs/benchmarks/raid-321-evidence.json')
BUILT = Path('platform/minestom/build/libs/minestom.jar')
CHECKER = 'net.infnetwork.snowball.craftov.minestom.world.TerrainCheck'


def reject(work, candidate, reason):
    # The first jar supplies Terrain.class. Dependencies and the compiled checker stay unchanged.
    cp = os.pathsep.join(map(str, (candidate, LIB / '*', ROOT / 'build/check-terrain')))
    result = subprocess.run(['java', '-Djava.awt.headless=true', '-cp', cp, CHECKER, 'world-content'],
                            cwd=work, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, timeout=30)
    if not result.returncode or reason not in result.stdout or 'Identical chunk packets:' in result.stdout:
        raise AssertionError(f'Expected rejection for {reason}\n{result.stdout}')
    print('PASS', reason)


def exercise(work):
    for file in (EVIDENCE, BUILT):
        (work / file).parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(ROOT / file, work / file)
    content = work / 'world-content'
    shutil.copytree(ROOT / 'build/world-content', content)
    reject(work, BASELINE, 'Candidate is the baseline jar')
    stale = work / 'old.jar'
    shutil.copyfile(BASELINE, stale)
    with ZipFile(stale, 'a') as jar:
        jar.writestr('old-build.txt', 'Repacked baseline')
    reject(work, stale, 'Stale candidate jar')
    shutil.copyfile(stale, work / BUILT)
    reject(work, stale, 'Candidate contains the baseline Terrain.class')
    shutil.copyfile(ROOT / BUILT, work / BUILT)

    candidate = LIB / 'minestom.jar'
    template = content / 'templates/craftov_tpl_rustport'
    template.rename(work / 'missing-template')
    reject(work, candidate, 'Template set mismatch')
    (work / 'missing-template').rename(template)
    region = template / 'region/r.0.0.mca'
    region.rename(work / 'missing-region')
    reject(work, candidate, 'Input file count mismatch')
    # Preserve the file count, but substitute another region under the expected name.
    shutil.copyfile(region.with_name('r.-1.0.mca'), region)
    reject(work, candidate, 'Input digest mismatch')
    shutil.copyfile(work / 'missing-region', region)
    with (content / 'maps/rustport.yml').open('ab') as manifest:
        manifest.write(b'\n# changed input\n')
    reject(work, candidate, 'Input digest mismatch')


if __name__ == '__main__':
    if not BASELINE.is_file():
        raise SystemExit('Prepare build/baseline-lib as described in docs/benchmarks/raid-321.md')
    subprocess.run(['bash', 'tools/minestom/perf/check-terrain.sh'], cwd=ROOT, check=True)
    with tempfile.TemporaryDirectory(dir=ROOT / 'build', prefix='terrain-negative-') as folder:
        exercise(Path(folder))
