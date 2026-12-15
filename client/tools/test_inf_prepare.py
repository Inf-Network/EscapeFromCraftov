"""Synthetic release, launcher layout and failure tests. No player installations."""
import contextlib
import hashlib
import io
import json
import os
from pathlib import Path
import re
import socket
import tempfile
import unittest
from unittest.mock import patch
import zipfile

import inf_prepare as prepare
from test_inf_check import API, CURRENT, LOADER, MC, api, archive, client, digest, fingerprint


class PrepareTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory(dir=Path(__file__).resolve().parent, prefix='.prepare-test-')
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.release = self.root / '发行'
        self.release.mkdir()
        self.jar = self.release / f'inf-client-{MC}-{CURRENT}.jar'
        self.jar.write_bytes(client(version=CURRENT))
        self.pack = self.jar.with_suffix('.mrpack')
        self.sums = self.release / 'SHA256SUMS'
        self.api = self.root / 'renamed API.jar'
        self.api.write_bytes(api(nested={'id': 'example', 'version': '1.0.0'}))
        self.out = self.root / '新实例 A'
        self.publish()

    def publish(self, embedded=None, **index):
        data = self.api.read_bytes()
        pin = dict(path=f'mods/fabric-api-{API}.jar', fileSize=len(data), env=dict(client='required'),
                   downloads=['https://example.invalid/api.jar'],
                   hashes=dict(sha1=hashlib.sha1(data).hexdigest(), sha512=hashlib.sha512(data).hexdigest()))
        self.index = dict(game='minecraft', versionId=CURRENT, formatVersion=1, files=[pin],
                          dependencies={'minecraft': MC, 'fabric-loader': LOADER})
        self.index.update(index)
        self.pack.write_bytes(archive({'modrinth.index.json': json.dumps(self.index),
                                       'overrides/mods/' + self.jar.name: embedded or self.jar.read_bytes()}))
        self.sums.write_text(''.join(f'{digest(f.read_bytes())}  {f.name}\n' for f in (self.jar, self.pack)))

    def invoke(self, *args, code=0, target=None, release=None, fabric=None, retained=False):
        output = io.StringIO()
        argv = ['--release', release or self.release, '--fabric-api', fabric or self.api,
                '--target', target or self.out, *args]
        with contextlib.redirect_stdout(output), contextlib.redirect_stderr(output), \
                patch.object(socket, 'socket', side_effect=AssertionError('network')), \
                patch.object(socket, 'getaddrinfo', side_effect=AssertionError('DNS')):
            result = prepare.main(list(map(str, argv)))
        self.assertEqual(result, code, output.getvalue())
        stages = list(self.root.rglob('.inf-prepare-' + '?' * 32))
        if retained:
            self.assertIn('已保留临时现场', output.getvalue())
            self.assertEqual(len(stages), 1)
            self.assertIn(stages[0].name, output.getvalue())
            self.assertEqual(stages[0].stat().st_mode & 0o077, 0)
        else:
            self.assertEqual(stages, [])
        return output.getvalue()

    def preview(self):
        before = fingerprint(self.root)
        output = self.invoke('--sha256', digest(self.jar.read_bytes()))
        self.assertEqual(before, fingerprint(self.root))
        self.assertIn('仅预览', output)
        return re.search(r'--apply ([0-9a-f]{16})', output)[1]

    def reject(self, *args, **kwargs):
        before = fingerprint(self.root)
        output = self.invoke(*args, code=1, **kwargs)
        self.assertEqual(before, fingerprint(self.root))
        return output

    def check_created(self):
        before = fingerprint(self.out)
        with contextlib.redirect_stdout(io.StringIO()) as out:
            code = prepare.check.main(['--instance', str(self.out), '--release', str(self.release), '--java', '21'])
        self.assertEqual(code, 0, out.getvalue())
        self.assertEqual(before, fingerprint(self.out))
        self.assertIn('[实例描述] Fabric Loader ' + LOADER, out.getvalue())
        self.assertIn('[实例描述] Minecraft ' + MC, out.getvalue())

    def test_preview_and_two_launcher_layouts(self):
        release = fingerprint(self.release)
        original = self.api.read_bytes()
        token = self.preview()
        self.assertEqual(token, self.preview())
        self.invoke('--apply', token)
        self.check_created()
        self.assertEqual(fingerprint(self.release), release)
        self.assertEqual(self.api.read_bytes(), original)
        pack, = self.out.glob('*.mrpack')
        self.assertEqual(pack.name, f'INF-Network-{CURRENT}-local.mrpack')
        self.assertEqual({p.name for p in self.out.iterdir()},
                         {'.minecraft', 'instance.cfg', 'mmc-pack.json', pack.name})
        self.assertIn('InstanceType=OneSix', (self.out / 'instance.cfg').read_text())
        profile = json.loads((self.out / 'mmc-pack.json').read_text())
        self.assertEqual(profile['formatVersion'], 1)
        self.assertEqual([(c['uid'], c['version']) for c in profile['components']],
                         [('net.minecraft', MC), ('net.fabricmc.intermediary', MC),
                          ('net.fabricmc.fabric-loader', LOADER)])
        expected = {self.jar.name: self.jar.read_bytes(), f'fabric-api-{API}.jar': original}
        self.assertEqual({p.name: p.read_bytes() for p in (self.out / '.minecraft/mods').iterdir()}, expected)
        with zipfile.ZipFile(pack) as z:
            self.assertEqual(set(z.namelist()), {'modrinth.index.json'} | {'overrides/mods/' + f for f in expected})
            meta = json.loads(z.read('modrinth.index.json'))
            self.assertEqual(meta['dependencies'], self.index['dependencies'])
            self.assertEqual(meta['versionId'], CURRENT)
            self.assertEqual(meta['name'], f'INF Network {CURRENT} - MC {MC}')
            self.assertEqual(meta['files'], [])
            for name, data in expected.items():
                self.assertEqual(z.read('overrides/mods/' + name), data)
        self.reject('--apply', token)

    def test_preview_bound_to_target_parent_identity_and_bytes(self):
        token = self.preview()
        self.reject('--apply', token, target=self.root / 'B')
        self.jar.write_bytes(client(version=CURRENT, marker=b'another build'))
        self.publish()
        self.assertIn('预览码', self.reject('--apply', token))
        self.assertNotEqual(self.preview(), token)
        folder = self.root / 'folder'
        folder.mkdir()
        self.out = folder / 'A'
        token = self.preview()
        folder.rename(self.root / 'moved')
        folder.mkdir()
        self.reject('--apply', token)

    def test_release_digests_and_required_original_pack(self):
        self.reject('--sha256', 'f' * 64)
        self.pack.write_bytes(b'changed')
        self.reject()
        self.pack.unlink()
        self.reject()
        self.sums.write_text(self.sums.read_text().splitlines()[0] + '\n')
        self.assertIn('原版 .mrpack', self.reject())
        self.publish(embedded=client(version=CURRENT, marker=b'alt'))
        self.reject()
        self.publish(formatVersion=True)
        self.reject()
        self.publish(dependencies={**self.index['dependencies'], 'forge': '1'})
        self.reject()
        self.jar.write_bytes(client(version=CURRENT, omit='GameRendererMixin'))
        self.publish()
        self.reject()

    def test_api_must_match_both_hashes_size_and_exact_version(self):
        for field, invalid in [('sha1', 'd' * 40), ('sha512', 'd' * 128), ('fileSize', 5)]:
            with self.subTest(field=field):
                self.publish()
                pin, = self.index['files']
                (pin if field == 'fileSize' else pin['hashes'])[field] = invalid
                self.publish(files=[pin])
                self.reject()
        self.publish()
        self.api.write_bytes(api(version='0.141.8+1.21.11'))
        self.reject()
        self.publish()
        self.assertIn('发行指定', self.reject())

    def test_pinned_but_incompatible_mods(self):
        for data in [api(provides=['inf_client']), api(nested={'id': 'inf_client'}),
                     api(nested={'id': 'nested', 'depends': {'fabricloader': '>=1.0.0'}}),
                     api(depends={'java': '>=22'}), api(depends={'minecraft': '1.21.10'}),
                     api(depends={'java': '>=17 || >=21'}), b'broken']:
            with self.subTest(body=digest(data)):
                self.api.write_bytes(data)
                self.publish()
                self.reject()

    def publish_modules(self, *modules, **root):
        # Recompute the synthetic checksums so a refusal must come from the dependency checks.
        files = {f'META-INF/jars/{i}.jar': archive({'fabric.mod.json': json.dumps(module)})
                 for i, module in enumerate(modules)}
        meta = dict(id='fabric-api', version=API, jars=[dict(file=name) for name in files], **root)
        self.api.write_bytes(archive({'fabric.mod.json': json.dumps(meta), **files}))
        self.publish()

    def test_missing_required_mod_on_api_or_embedded_module(self):
        token = self.preview()
        for nested in (True, False):
            with self.subTest(nested=nested):
                required = {'absent-mod': '*'}
                module = dict(id='child', version='1.0.0', depends=required if nested else {})
                self.publish_modules(module, depends={} if nested else required)
                for args in [(), ('--apply', token)]:
                    self.assertIn("缺少必需模组 'absent-mod'", self.reject(*args))

    def test_forward_client_providers_aliases_and_inf_satisfy_requirements(self):
        first = dict(id='first', version='1.0.0', depends={'alias': '>=2.0.0', 'inf_client': CURRENT,
                                                        'fabric-api': '>=' + API, 'fabric': '*'},
                     suggests={'not-required': '*'})
        other = dict(id='other', version='2.1.0+abc', provides=['alias'], environment='client')
        server = dict(id='server-only', version='1.0.0', environment='server', depends={'missing': '*'})
        self.publish_modules(first, server, other, provides=['fabric'], depends={'first': '*', 'other': '<3.0.0'})
        self.invoke('--apply', self.preview())
        self.check_created()

    def test_refuse_server_only_or_ambiguous_providers(self):
        first = dict(id='first', version='1.0.0', depends={'required': '*'})
        for provider, reason in [(dict(environment='server'), '缺少必需模组'),
                                 (dict(provides=['first']), '别名重复'),
                                 (dict(provides=['fabricloader']), '别名重复'),
                                 (dict(provides='alias'), '别名无效'),
                                 (dict(version=None), '无法确认模组')]:
            with self.subTest(provider=provider):
                other = dict(id='required', version='2.1.0')
                other.update(provider)
                self.publish_modules(first, other)
                self.assertIn(reason, self.reject())

    def test_required_mod_version_too_low_or_unknown(self):
        for key, rule in [('other', '>=3.0.0'), ('other', '2.1.0+wrong'), ('alias', '~2.1.0'),
                          ('inf_client', '>' + CURRENT), ('fabric-api', ['*']), ('alias', '>=2.0.0 <3.0.0')]:
            with self.subTest(mod=key, rule=rule):
                self.publish_modules(dict(id='first', version='1.0.0', depends={key: rule}),
                                     dict(id='other', version='2.1.0+abc', provides=['alias']))
                self.assertIn('无法确认兼容', self.reject())

    def test_no_existing_target_even_empty_or_dangling(self):
        token = self.preview()
        self.out.mkdir()
        self.reject('--apply', token)
        self.out.rmdir()
        self.out.write_bytes(b'original')
        self.reject('--apply', token)
        self.out.unlink()
        self.out.symlink_to('nowhere')
        self.reject('--apply', token)

    def test_no_follow_inputs_or_parent(self):
        alias = self.root / 'alias'
        alias.symlink_to(self.root)
        self.reject(target=alias / 'new')
        self.reject(release=alias / self.release.name)
        self.reject(fabric=alias / self.api.name)
        self.reject(target=self.root / 'absent' / 'new')
        self.reject(target=self.release / 'nested')
        self.reject(target=self.release / '..' / 'other')
        self.reject(fabric=self.root / 'accounts.json')
        hard = self.root / 'hard.jar'
        os.link(self.api, hard)
        self.reject(fabric=hard)
        hard.unlink()
        hard.symlink_to(self.api)
        self.reject(fabric=hard)
        self.pack.unlink()
        self.pack.symlink_to(self.jar)
        self.reject()

    def test_release_alias_cannot_contain_new_instance(self):
        folder = self.root / 'Release-A'
        self.release.rename(folder)
        alias = self.root / 'release-a'
        if not alias.exists():
            alias.symlink_to(folder)
        self.reject(release=folder, target=alias / 'new')
        child = folder / 'child'
        child.mkdir()
        self.reject(release=alias, target=child / 'new')

    def test_only_explicit_inputs_opened(self):
        for name in ['accounts.json', 'saves/test/level.dat', 'options.txt', 'inf-event/key.infkey']:
            file = self.release / name
            file.parent.mkdir(exist_ok=True, parents=True)
            file.write_bytes(b'private')
        with self.sums.open('a') as f:
            f.write('a' * 64 + '  accounts.json\n')
        allowed = {self.jar.name, self.pack.name, self.sums.name, self.api.name}
        read = prepare.inf.read

        def guard(fd, name, *args):
            self.assertIn(name, allowed)
            return read(fd, name, *args)

        with patch.object(prepare.inf, 'read', guard):
            self.preview()
        with patch.object(prepare.inf, 'read', side_effect=AssertionError('private input')):
            for path in ['.minecraft', 'mods', 'inf-event', 'accounts', 'saves']:
                self.reject(target=self.root / path / 'new')
                self.reject(fabric=self.root / path / 'api.jar')

    def test_interrupted_writes_and_verification_preserve_private_staging(self):
        token = self.preview()
        other = self.root / '.inf-prepare-not-ours'
        other.write_bytes(b'keep')
        for index in range(8):
            with self.subTest(sync=index), patch.object(os, 'fsync', side_effect=[None] * index + [OSError('disk')]):
                self.invoke('--apply', token, code=1, retained=True)
                self.assertFalse(self.out.exists())
                self.keep_stage()
        for fault in [KeyboardInterrupt(), ValueError('corrupt')]:
            with patch.object(prepare, 'verify', side_effect=fault):
                self.invoke('--apply', token, code=1, retained=True)
                self.assertFalse(self.out.exists())
                self.keep_stage()
        self.assertEqual(other.read_bytes(), b'keep')

    def keep_stage(self):
        stage, = self.root.glob('.inf-prepare-' + '?' * 32)
        stage.rename(self.root / ('kept-' + stage.name))

    def test_no_path_deletion_when_another_file_replaces_a_staged_file(self):
        token = self.preview()
        incoming = self.root / 'third-party'
        incoming.write_bytes(b'keep this file')
        identity = incoming.stat()

        def replace_then_fail(fd, files):
            original = self.root / 'our-original'
            os.rename('instance.cfg', original, src_dir_fd=fd)
            os.rename(incoming, 'instance.cfg', dst_dir_fd=fd)
            raise OSError('write failure')

        with patch.object(prepare, 'verify', replace_then_fail), \
                patch.object(os, 'unlink', side_effect=AssertionError('unsafe unlink')), \
                patch.object(os, 'rmdir', side_effect=AssertionError('unsafe rmdir')):
            self.invoke('--apply', token, code=1, retained=True)
        stage, = self.root.glob('.inf-prepare-*')
        replacement = stage / 'instance.cfg'
        self.assertTrue(os.path.samestat(identity, replacement.stat()))
        self.assertEqual(replacement.read_bytes(), b'keep this file')
        self.assertFalse(self.out.exists())

    def test_exclusive_publish_wins_against_empty_target_race(self):
        token = self.preview()
        rename = prepare.inf.atomic_rename
        raced = []

        def conflict(*args, **kwargs):
            self.out.mkdir()
            raced.append(fingerprint(self.out))
            rename(*args, **kwargs)

        with patch.object(prepare.inf, 'atomic_rename', conflict):
            self.invoke('--apply', token, code=1, retained=True)
        self.assertEqual([fingerprint(self.out)], raced)

    def test_replaced_parent_before_publish_preserves_both_directories(self):
        parent = self.root / 'parent'
        parent.mkdir()
        self.out = parent / 'new'
        token = self.preview()
        moved = self.root / 'moved'
        verify = prepare.verify

        def replace(fd, files):
            verify(fd, files)
            if 'instance.cfg' in files:
                parent.rename(moved)
                parent.mkdir()
                self.out.write_bytes(b'keep')

        with patch.object(prepare, 'verify', replace):
            self.invoke('--apply', token, code=1, retained=True)
        stage, = moved.iterdir()
        self.assertTrue((stage / 'instance.cfg').is_file())
        self.assertEqual(self.out.read_bytes(), b'keep')

    def test_unsupported_publish_stops_before_staging_but_rename_errors_preserve_it(self):
        token = self.preview()
        for op in ('rename_api', 'atomic_rename'):
            with patch.object(prepare.inf, op, side_effect=OSError('unsupported')):
                self.invoke('--apply', token, code=1, retained=(op == 'atomic_rename'))
                self.assertFalse(self.out.exists())

    def test_changed_source_never_copied_after_validation(self):
        token = self.preview()
        populate = prepare.populate
        expected = self.api.read_bytes()

        def mutate(*args):
            self.api.write_bytes(b'changed')
            populate(*args)

        with patch.object(prepare, 'populate', mutate):
            self.invoke('--apply', token)
        self.assertEqual((self.out / '.minecraft/mods' / f'fabric-api-{API}.jar').read_bytes(), expected)
        self.check_created()

    def test_parent_sync_failure_reports_published_and_keeps_files(self):
        token = self.preview()
        with patch.object(os, 'fsync', side_effect=[None] * 8 + [OSError('disk')]):
            self.assertIn('已发布', self.invoke('--apply', token, code=3))
        self.check_created()
        self.reject('--apply', token)

    def test_interrupt_at_parent_sync_finds_committed_target(self):
        token = self.preview()
        sync = os.fsync

        def interrupt(fd):
            if os.path.samestat(os.fstat(fd), self.root.stat()):
                self.assertTrue(self.out.is_dir())
                raise KeyboardInterrupt()
            sync(fd)

        with patch.object(os, 'fsync', interrupt):
            self.assertIn('已发布，状态待确认', self.invoke('--apply', token, code=3))
        self.check_created()
        self.reject('--apply', token)

    def test_readback_after_rename_does_not_delete_the_result(self):
        token = self.preview()
        verify = prepare.verify

        def readback(fd, files):
            if self.out.exists():
                raise OSError('read failure')
            verify(fd, files)

        with patch.object(prepare, 'verify', readback):
            self.assertIn('状态待确认', self.invoke('--apply', token, code=3))
        self.check_created()

    def test_interrupt_after_rename_keeps_complete_instance(self):
        token = self.preview()
        rename = prepare.inf.atomic_rename

        def interrupt(*args, **kwargs):
            rename(*args, **kwargs)
            raise KeyboardInterrupt()

        with patch.object(prepare.inf, 'atomic_rename', interrupt):
            self.assertIn('待确认', self.invoke('--apply', token, code=3))
        self.check_created()


if __name__ == '__main__':
    unittest.main()
