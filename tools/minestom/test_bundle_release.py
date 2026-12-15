"""Check local packaging without depending on a populated Gradle or Paper directory."""
import io
from pathlib import Path
import stat
import tempfile
import unittest
from unittest.mock import patch
import zipfile
import zlib

import nbtlib as nbt
import release_chunks

import bundle_release as bundle


def region_bytes(x, z, block='stone', status='full'):
    palette = nbt.List[nbt.Compound]([nbt.Compound(Name=nbt.String('minecraft:' + block))])
    section = nbt.Compound(Y=nbt.Byte(4), block_states=nbt.Compound(palette=palette))
    chunk = nbt.File({'xPos': nbt.Int(x), 'zPos': nbt.Int(z), 'Status': nbt.String('minecraft:' + status),
                      'sections': nbt.List[nbt.Compound]([section])})
    buf = io.BytesIO()
    chunk.write(buf)
    payload = b'\x02' + zlib.compress(buf.getvalue())
    data = bytearray(3 * 4096)
    index = 4 * ((x & 31) + (z & 31) * 32)
    data[index:index + 4] = bytes([0, 0, 2, 1])
    data[8192:8196] = len(payload).to_bytes(4, 'big')
    data[8196:8196 + len(payload)] = payload
    return data


class BundleTest(unittest.TestCase):
    def test_client_build_matches_packaging_version(self):
        build = (Path(__file__).resolve().parents[2] / 'client/build.gradle').read_text(encoding='utf-8')
        self.assertIn(f"version = '{bundle.INF}'", build.splitlines())

    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name).resolve()
        change = patch.object(bundle, 'ROOT', self.root)
        change.start()
        self.addCleanup(change.stop)
        self.args = (Path('dist/release'), {'client.jar': b'client'}, 'server.zip', {'craftov/local.sh': b'run'})

    def test_publish_verifies_and_never_replaces_a_release(self):
        bundle.publish(*self.args)
        bundle.verify(*self.args)
        target = self.root / self.args[0]
        with zipfile.ZipFile(target / 'server.zip') as z:
            self.assertTrue(z.getinfo('craftov/local.sh').external_attr >> 16 & stat.S_IXUSR)
        (target / 'client.jar').write_bytes(b'changed')
        with self.assertRaisesRegex(ValueError, 'SHA256SUMS'):
            bundle.verify(*self.args)
        with self.assertRaisesRegex(ValueError, '覆盖'):
            bundle.publish(*self.args)
        self.assertEqual(b'changed', (target / 'client.jar').read_bytes())

    def test_checks_against_sources_even_if_sums_are_regenerated(self):
        bundle.publish(*self.args)
        target = self.root / self.args[0]
        files = {'client.jar': b'client', 'server.zip': bundle.server_zip({'craftov/local.sh': b'different'})}
        (target / 'server.zip').write_bytes(files['server.zip'])
        (target / 'SHA256SUMS').write_bytes(bundle.sums(files))
        with self.assertRaisesRegex(ValueError, '不匹配'):
            bundle.verify(*self.args)

    def test_fresh_build_ignores_checkout_outputs_and_builds_all_downloads(self):
        (self.root / 'build').mkdir()
        old = self.root / bundle.INSTALL / 'lib/minestom.jar'
        old.parent.mkdir(parents=True)
        old.write_bytes(b'stale')

        def snapshot(*args):
            self.assertIn('commit-id', args)
            with zipfile.ZipFile(args[2].removeprefix('--output='), 'w') as z:
                z.writestr('gradlew', 'fixture')

        with patch.object(bundle, 'git', side_effect=snapshot), patch.object(bundle.subprocess, 'run') as runner:
            with bundle.fresh_build('commit-id') as build:
                self.assertFalse((self.root / build / bundle.INSTALL).exists())
                self.assertEqual(2, runner.call_count)
                first, second = runner.call_args_list
                for invocation in (first, second):
                    self.assertEqual(self.root / build, invocation.kwargs['cwd'])
                    self.assertTrue(invocation.kwargs['check'])
                    self.assertIn('--no-build-cache', invocation.args[0])
                for task in (':platform:minestom:installDist', ':platform:velocity:jar', ':platform:paper-bridge:jar'):
                    self.assertIn(task, first.args[0])
                self.assertEqual(['-p', 'client', 'assemble'], second.args[0][-3:])
        self.assertFalse((self.root / build).exists())
        self.assertEqual(b'stale', old.read_bytes())

    def test_recomputed_sums_cannot_relabel_old_dependencies_plugins_or_client(self):
        artifacts = {name: b'current' for name in (bundle.BRIDGE, bundle.PAPER, bundle.CLIENT + '.jar',
                                                  bundle.CLIENT + '.mrpack')}
        contents = {'craftov/lib/minestom.jar': b'backend', 'craftov/lib/dependency.jar': b'dependency',
                    'craftov/REVISION': b'current'}
        for index, name in enumerate([*artifacts, *contents]):
            out = Path('dist') / str(index)
            with self.subTest(name=name):
                old_artifacts, old_contents = artifacts.copy(), contents.copy()
                (old_artifacts if name in artifacts else old_contents)[name] = b'old'
                bundle.publish(out, old_artifacts, 'server.zip', old_contents)
                with self.assertRaisesRegex(ValueError, '不匹配'):
                    bundle.verify(out, artifacts, 'server.zip', contents)

    def test_rejects_sensitive_archive_entries_and_unsafe_paths(self):
        for name in ['minestom-data/players/id.json', 'server.properties', 'plugins/test.jar',
                     'overrides/inf-event/device.infkey', 'forwarding.secret', 'config/roster.txt',
                     'bridge.key', 'db.sqlite', 'private.pem', 'dir/.env', 'a/../b', '/absolute', 'x\\y']:
            with self.subTest(name=name), self.assertRaises(ValueError):
                with bundle.archive(bundle.server_zip({name: b'x'}), 'test'):
                    self.fail(name)
        with self.assertRaises(ValueError):
            with bundle.archive(bundle.server_zip({'a': b'1', 'A': b'2'}), 'test'):
                self.fail('case collision')

    def test_rejects_zip_links_and_filesystem_links(self):
        stream = io.BytesIO()
        with zipfile.ZipFile(stream, 'w') as z:
            link = zipfile.ZipInfo('link')
            link.external_attr = stat.S_IFLNK << 16
            z.writestr(link, '../private')
        with self.assertRaises(ValueError):
            with bundle.archive(stream.getvalue(), 'test'):
                self.fail('zip link')
        (self.root / 'dist').symlink_to(self.root, target_is_directory=True)
        with self.assertRaises(ValueError):
            bundle.publish(*self.args)
        self.assertFalse((self.root / 'release').exists())

    def test_rejects_unexpected_runtime_and_map_files(self):
        runtime = self.root / bundle.INSTALL
        for name in ('craftov', 'craftov.bat'):
            for parent in [runtime / 'bin', self.root / 'platform/minestom/build/scripts']:
                parent.mkdir(parents=True, exist_ok=True)
                (parent / name).write_text('CLASSPATH=$APP_HOME/lib/minestom.jar\n-Djava.awt.headless=true')
        (runtime / 'lib').mkdir()
        for name in ('minestom.jar', 'stray.jar'):
            (runtime / 'lib' / name).touch()
        with self.assertRaisesRegex(ValueError, 'stray.jar'):
            bundle.backend(Path())
        content = self.root / 'build/world-content'
        (content / 'maps').mkdir(parents=True)
        for key in bundle.MAPS:
            (content / 'maps' / f'{key}.yml').write_text(
                f'id: {key}\ntemplate: craftov_tpl_{key}\nspawns: [{{x: 0, z: 0}}]\nextracts: [{{x: 1.5, z: 3}}]\n')
        for world in ['craftov_lobby'] + ['craftov_tpl_' + k for k in bundle.MAPS]:
            region = content / 'templates' / world / 'region'
            region.mkdir(parents=True)
            (region / 'r.0.0.mca').write_bytes(region_bytes(0, int(world == 'craftov_lobby')))
        self.assertEqual(len(bundle.worlds()), 9)
        (content / 'server.properties').touch()
        with self.assertRaisesRegex(ValueError, 'server.properties'):
            bundle.worlds()
        (content / 'server.properties').unlink()
        (region / 'r.0.0.mca').unlink()
        with self.assertRaises(ValueError):
            bundle.worlds()

    def test_missing_lobby_and_non_primary_exit_even_with_other_regions_present(self):
        lobby = 'content/templates/craftov_lobby/region/r.0.0.mca'
        first = 'content/templates/test/region/r.0.0.mca'
        second = 'content/templates/test/region/r.-1.1.mca'
        files = {lobby: region_bytes(0, 1), first: region_bytes(0, 0), second: region_bytes(-1, 32)}
        maps = [dict(template='test', id='test', spawns=[dict(x=0, z=0)],
                     extracts=[dict(x=1, z=1), dict(x=-0.5, z=512)])]
        self.assertEqual(3, release_chunks.validate(files, maps))
        for key, message in [(lobby, '大厅'), (first, 'spawns'), (second, 'extracts')]:
            with self.subTest(key=key), self.assertRaisesRegex(ValueError, message):
                release_chunks.validate({k: v for k, v in files.items() if k != key}, maps)
            with self.subTest(key=key), self.assertRaisesRegex(ValueError, message):
                release_chunks.validate({**files, key: region_bytes(3, 4)}, maps)

    def test_bad_lobby_sectors_payload_coordinates_and_empty_terrain(self):
        path = 'content/templates/craftov_lobby/region/r.0.0.mca'
        for offset, data in [(128, b'\x00\x00\x03\x01'), (8192, b'\xff' * 4),
                             (8196, b'\x04'), (8197, b'\xff')]:
            region = region_bytes(0, 1)
            region[offset:offset + len(data)] = data
            with self.subTest(offset=offset), self.assertRaisesRegex(ValueError, '大厅'):
                release_chunks.validate({path: region}, [])
        for region in (region_bytes(32, 1), region_bytes(0, 1, status='empty'), region_bytes(0, 1, 'air')):
            with self.assertRaisesRegex(ValueError, '大厅'):
                release_chunks.validate({path: region}, [])

    def test_failed_verification_leaves_no_release(self):
        with self.assertRaises(ValueError):
            bundle.publish(*self.args[:3], {'craftov/minestom-data/players/id.json': b'test'})
        self.assertFalse((self.root / self.args[0]).exists())


if __name__ == '__main__':
    unittest.main()
