"""Exercise release staging with real rsync and a local temporary receiver, without a server."""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest


class StageTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name).resolve()
        self.tools = self.root / 'tools/minestom'
        self.tools.mkdir(parents=True)
        self.script = self.tools / 'stage-test.sh'
        shutil.copy(Path(__file__).with_name(self.script.name), self.script)
        self.remote = self.root / 'receiver'
        self.remote.mkdir()
        self.base = self.remote / 'minecraft/craftov-test'
        self.release = self.base / 'releases/0123456789ab'
        self.current = self.base / 'current'
        self.jar = self.root / 'platform/minestom/build/install/craftov/lib/minestom.jar'
        self.pack = self.root / 'build/minestom/pack/craftov.zip'
        self.content = self.root / 'build/world-content'
        self.write(self.jar, b'updated')
        self.write(self.jar.parents[1] / 'bin/craftov', b'start', True)
        self.write(self.content / 'maps/proving.yml', b'map')
        self.write(self.pack, os.urandom(256 * 1024))
        self.write(self.root / 'distribution/minestom/start.sh', b'start', True)
        self.write(self.root / 'distribution/minestom/server.properties', b'config')
        self.write(self.root / 'gradlew', b'#!/bin/sh\nexit 0', True)
        self.stub('git', 'case "$1" in rev-parse) echo 0123456789ab;; status) exit 0;; *) exit 1;; esac')
        # Replace both the explicit ssh calls and the rsync transport. Nothing can reach a host.
        self.stub('ssh', '''test "$1" = inf
shift
cd "$RECEIVER"
case "$*" in *sha256sum*)
    if test -n "${CORRUPT:-}"; then echo damaged > minecraft/craftov-test/releases/0123456789ab/lib/minestom.jar; fi;;
esac
exec /bin/sh -c "$*"''')
        self.stub('rsync', 'exec "$REAL_RSYNC" -e "$LOCAL_SSH" "$@"')
        # macOS ships the BSD checksum utility, but the receiver runs GNU coreutils.
        self.stub('sha256sum', 'exec shasum -a 256 "$@"')

    def write(self, path, data, executable=False):
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(data)
        if executable:
            path.chmod(0o755)

    def stub(self, name, code):
        self.write(self.tools / name, ('#!/bin/sh\nset -eu\n' + code + '\n').encode(), True)

    def stage(self, *args, success=True, **env):
        command = ['bash', str(self.script), *args]
        run = subprocess.run(command, cwd=self.root, text=True, capture_output=True, timeout=30,
                             env=dict(os.environ, PATH=str(self.tools) + ':' + os.environ['PATH'],
                                      REAL_RSYNC=shutil.which('rsync'), LOCAL_SSH=str(self.tools / 'ssh'),
                                      RECEIVER=str(self.remote), LC_ALL='C', **env))
        self.assertEqual(success, run.returncode == 0, run.stdout + run.stderr)
        return run.stdout

    def test_first_stage_and_never_overwrite(self):
        self.stage('--check-only')
        self.assertFalse(self.base.exists())
        self.stage()
        self.assertEqual(self.pack.read_bytes(), (self.release / 'craftov.zip').read_bytes())
        self.pack.write_bytes(b'new')
        self.stage(success=False)
        self.assertNotEqual(b'new', (self.release / 'craftov.zip').read_bytes())
        self.assertFalse(self.current.is_symlink())

    def test_copy_only_identical_files_and_keep_rollback_independent(self):
        previous = self.base / 'releases/abcdef012345'
        self.write(previous / 'old.jar', b'stale')
        self.write(previous / 'lib/minestom.jar', b'earlier')
        shutil.copystat(self.jar, previous / 'lib/minestom.jar')
        self.write(previous / 'craftov.zip', self.pack.read_bytes())
        os.utime(previous / 'craftov.zip', (100, 100))
        self.current.symlink_to('releases/' + previous.name)
        output = self.stage()
        self.assertRegex(output, r'Total transferred file size: [0-9]{1,3} ')
        self.assertFalse((self.release / 'old.jar').exists())
        self.assertEqual(b'updated', (self.release / 'lib/minestom.jar').read_bytes())
        self.assertEqual(b'earlier', (self.current / 'lib/minestom.jar').read_bytes())
        self.assertFalse((self.release / 'craftov.zip').samefile(previous / 'craftov.zip'))
        self.assertEqual(self.pack.read_bytes(), (self.release / 'craftov.zip').read_bytes())
        self.assertEqual(100, (previous / 'craftov.zip').stat().st_mtime)
        self.assertEqual(previous, self.current.resolve())

    def test_corruption_after_transfer_is_rejected(self):
        self.stage(success=False, CORRUPT='yes')
        self.assertEqual(b'damaged\n', (self.release / 'lib/minestom.jar').read_bytes())
        self.assertFalse(self.current.is_symlink())

    def test_snapshot_is_checked_again_after_the_build(self):
        for target in ('build/world-content/maps/proving.yml', 'build/minestom/pack/craftov.zip',
                       'build/world-content/maps/training.yml'):
            with self.subTest(target=target):
                self.write(self.root / 'gradlew', f'#!/bin/sh\n: > {target}\n'.encode(), True)
                self.stage(success=False)
                self.assertFalse(self.base.exists())
                self.write(self.root / target, b'restored')

    def test_invalid_content_stays_local(self):
        (self.content / 'link').symlink_to(self.pack)
        self.stage(success=False)
        self.assertFalse(self.base.exists())
        self.write(self.content / 'maps/training.yml', b'course')
        self.stage('--check-only', success=False)


if __name__ == '__main__':
    unittest.main()
