"""Offline fixtures only. Never inspect a launcher, user directory or existing game."""
import contextlib
import hashlib
import io
import json
import os
from pathlib import Path
import stat
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch
import zipfile

import inf_update as cli

TOOLS = Path(__file__).resolve().parent
CLIENT = TOOLS.parent


def archive(entries):
    data = io.BytesIO()
    with zipfile.ZipFile(data, 'w', zipfile.ZIP_DEFLATED) as z:
        for name, value in entries.items():
            z.writestr(zipfile.ZipInfo(name), value)
    return data.getvalue()


def digest(data):
    return hashlib.sha256(data).hexdigest()


def mod(version='1.4.1', mc='1.21.11', identifier='inf_client', entry=True, marker=b'fixture'):
    # Exercise the repository's actual Fabric descriptor without using any built mods.
    desc = (CLIENT / 'src/main/resources/fabric.mod.json').read_text()
    for key, value in {'version': version, 'minecraft': mc, 'loader': '0.20.1', 'fabric': '0.141.7+1.21.11'}.items():
        desc = desc.replace('${' + key + '}', value)
    meta = dict(json.loads(desc), id=identifier)
    entries = {'fabric.mod.json': json.dumps(meta)}
    if entry:
        entries['net/infnetwork/snowball/craftov/client/InfClient.class'] = b'\xca\xfe\xba\xbe' + marker
    return archive(entries)


class UpdateTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory(dir=TOOLS, prefix='.inf-test-')
        self.addCleanup(temp.cleanup)
        self.base = Path(temp.name)
        self.release = self.base / '本地发行 1'
        self.release.mkdir()
        self.game = self.base / '合成游戏'
        self.mods = self.game / 'mods'
        self.mods.mkdir(parents=True)
        self.active = self.mods / 'inf-client.jar'
        self.jar = self.release / 'inf-client-1.21.11-1.4.1.jar'
        self.sums = self.release / 'SHA256SUMS'
        self.old = mod('1.3.9')
        self.new = mod()
        self.publish(self.new)
        self.sentinels = {
            'mods/other.jar': archive({'fabric.mod.json': '{"id":"different","version":"2"}'}),
            'mods/fabric-api.jar': archive({'fabric.mod.json': '{"id":"fabric-api","version":"0.141.7+1.21.11"}'}),
            'mods/legacy.jar.disabled': self.old,
            'mods/.hidden.jar': self.old,
            'options.txt': b'local-settings', 'inf-event/test.infkey': b'fake-secret',
            'config/other/settings.json': b'{"option": 1}',
            'saves/offline/level.dat': b'fake-world', 'servers.dat': b'fake-servers'
        }
        for name, data in self.sentinels.items():
            (self.game / name).parent.mkdir(parents=True, exist_ok=True)
            (self.game / name).write_bytes(data)
        self.original = self.snapshot()

    def tearDown(self):
        now = self.snapshot()
        for name in self.sentinels:
            self.assertEqual(now[name], self.original[name], name)
        self.assertFalse(list(self.mods.glob('.inf-update-*.tmp')))

    def snapshot(self):
        return {str(p.relative_to(self.game)): (p.stat().st_ino, p.stat().st_mtime_ns, p.read_bytes())
                for p in self.game.rglob('*') if not p.is_symlink() and p.is_file()}

    def publish(self, data):
        self.jar.write_bytes(data)
        self.sums.write_text(f'{digest(data)}  {self.jar.name}\n' + 'e' * 64 + '  craftov-velocity.jar\n')

    def add_pack(self, embedded):
        index = dict(game='minecraft', versionId='1.4.1', dependencies={'minecraft': '1.21.11', 'fabric-loader': '0.20.1'})
        data = archive({'modrinth.index.json': json.dumps(index), 'overrides/mods/' + self.jar.name: embedded})
        pack = self.jar.with_suffix('.mrpack')
        pack.write_bytes(data)
        self.sums.write_text(self.sums.read_text() + f'{digest(data)}  {pack.name}\n')
        return pack

    def call(self, action='install', *options, ok=True, instance=None, expected_code=None):
        args = [action]
        if action != 'rollback':
            args += ['--release', str(self.release)]
        if action != 'verify':
            args += ['--instance', str(self.game if instance is None else instance)]
        stream = io.StringIO()
        with contextlib.redirect_stdout(stream), contextlib.redirect_stderr(stream):
            code = cli.main(args + list(options))
        self.assertEqual(code, (0 if ok else 1) if expected_code is None else expected_code, stream.getvalue())
        self.assertNotIn('fake-secret', stream.getvalue())
        return stream.getvalue()

    def test_cli_fresh_install_is_explicit_and_idempotent(self):
        args = [sys.executable, '-I', '-B', str(TOOLS / 'inf_update.py'), 'install', '--instance', str(self.game),
                '--release', str(self.release), '--sha256', digest(self.new)]
        run = subprocess.run(args, capture_output=True, text=True, check=True, cwd=self.base)
        self.assertIn('预览', run.stdout)
        self.assertEqual(self.snapshot(), self.original)
        subprocess.run(args + ['--apply'], capture_output=True, check=True, cwd=self.base)
        self.assertEqual(self.active.read_bytes(), self.new)
        self.assertEqual(self.active.stat().st_mode & 0o777, 0o600)
        state = self.snapshot()
        self.assertIn('相同', self.call('install', '--apply'))
        self.call('rollback', '--apply', ok=False)
        self.assertEqual(state, self.snapshot())

    def test_upgrade_and_rollback_retain_renamed_file_and_original_bytes(self):
        path = self.mods / '旧客户端 1.jar'
        path.write_bytes(self.old)
        state = self.snapshot()
        self.assertIn('升级', self.call())
        self.assertEqual(self.snapshot(), state)
        self.call('install', '--apply')
        self.assertEqual(path.read_bytes(), self.new)
        self.assertFalse(self.active.exists())
        backup, = self.mods.glob('*.bak')
        self.assertEqual(backup.read_bytes(), self.old)
        loaded = self.snapshot()
        self.assertIn('回滚', self.call('rollback'))
        self.assertEqual(self.snapshot(), loaded)
        self.call('rollback', '--apply')
        self.assertEqual(path.read_bytes(), self.old)
        self.call('rollback', '--apply', ok=False)
        self.call('install', '--apply')
        self.assertEqual(list(self.mods.glob('*.bak')), [backup])
        self.assertEqual(path.read_bytes(), self.new)

    def test_release_and_embedded_bytes_must_agree(self):
        self.assertIn('校验通过', self.call('verify'))
        pack = self.add_pack(self.new)
        self.assertIn('内嵌', self.call('verify'))
        pack.write_bytes(b'broken')
        self.call('install', '--apply', ok=False)
        self.publish(self.new)
        self.add_pack(self.old)
        self.assertIn('内嵌', self.call('install', '--apply', ok=False))
        self.assertEqual(self.snapshot(), self.original)

    def test_manifest_and_directory_must_agree_on_optional_pack(self):
        jar_only = self.sums.read_bytes()
        pack = self.add_pack(self.new)
        full = self.sums.read_bytes()
        self.sums.write_bytes(jar_only)
        self.call('verify', ok=False)
        pack.unlink()
        self.sums.write_bytes(full)
        self.assertIn('整合包', self.call('verify', ok=False))
        self.call('install', '--apply', ok=False)
        self.assertEqual(self.snapshot(), self.original)
        self.sums.write_bytes(jar_only)
        self.call('verify')
        self.call('install', '--apply')
        self.assertEqual(self.active.read_bytes(), self.new)

    def test_bad_checksums_or_ambiguous_inputs_make_no_changes(self):
        valid = self.sums.read_text()
        self.call('install', '--apply', '--sha256', 'f' * 64, ok=False)
        for manifest in ('', 'bad data', valid + valid, valid.replace(self.jar.name, '../' + self.jar.name),
                         valid.replace(self.jar.name, self.jar.name.upper()), valid.replace(digest(self.new), '0' * 64),
                         valid + '0' * 64 + '  inf-client-1.21.11-1.2.3.jar\n'):
            self.sums.write_text(manifest)
            self.call('install', '--apply', ok=False)
        self.sums.unlink()
        self.call('install', '--apply', ok=False)
        self.publish(self.new)
        (self.release / 'inf-client-old.jar').write_bytes(self.old)
        self.call('install', '--apply', ok=False)
        self.assertEqual(self.snapshot(), self.original)

    def test_wrong_metadata_and_unsafe_archives_rejected_even_with_matching_hash(self):
        for data in (mod('1.4.2'), mod(mc='1.21.10'), mod(identifier='other'), mod(entry=False), b'bad archive',
                     archive({'fabric.mod.json': '{"id":"inf_client","id":"inf_client"}'}),
                     archive({'fabric.mod.json': '{}', 'FABRIC.MOD.JSON': '{}'}), archive({'../outside': 'no'})):
            self.publish(data)
            self.call('install', '--apply', ok=False)
        self.assertEqual(self.snapshot(), self.original)
        self.assertFalse((self.base / 'outside').exists())

    def test_duplicate_renamed_inf_mods_warn_and_refuse_all_changes(self):
        for name in ('first.jar', 'second.JAR'):
            (self.mods / name).write_bytes(self.old)
        state = self.snapshot()
        for action in ('install', 'rollback'):
            result = self.call(action, '--apply', ok=False)
            self.assertIn('重复 INF', result)
            self.assertIn('first.jar', result)
            self.assertIn('second.JAR', result)
        self.assertEqual(self.snapshot(), state)

    def test_foreign_file_is_not_ours_even_if_named_like_inf(self):
        for data in (self.sentinels['mods/other.jar'], archive({'LICENSE': 'foreign'}), b'opaque'):
            self.active.write_bytes(data)
            self.call('install', '--apply', ok=False)
            self.assertEqual(self.active.read_bytes(), data)

    def test_other_mod_providing_inf_is_reported_and_not_replaced(self):
        foreign = self.mods / 'modpack.jar'
        foreign.write_bytes(archive({'fabric.mod.json': '{"id":"foreign","provides":["inf_client"]}'}))
        state = self.snapshot()
        self.assertIn('modpack.jar', self.call('install', '--apply', ok=False))
        self.assertEqual(self.snapshot(), state)

    def test_no_read_of_private_files_or_unrelated_manifest_entries(self):
        private = self.game / 'inf-event/test.infkey'
        (self.release / 'craftov-velocity.jar').symlink_to(private)
        opened = []
        real_open = os.open

        def observe(path, flags, *args, **kwargs):
            opened.append(str(path))
            return real_open(path, flags, *args, **kwargs)

        with patch.object(cli.os, 'open', side_effect=observe):
            self.call('install', '--apply')
        for component in ('options.txt', 'saves', 'inf-event', 'test.infkey', 'config', 'servers.dat', 'craftov-velocity.jar'):
            self.assertNotIn(component, opened)
        self.assertEqual(self.active.read_bytes(), self.new)

    def test_same_version_conflict_and_numeric_downgrade_are_blocked(self):
        for data in (mod(marker=b'another'), mod('1.10.0')):
            self.active.write_bytes(data)
            self.call('install', '--apply', ok=False)
            self.assertEqual(self.active.read_bytes(), data)
        self.assertFalse(list(self.mods.glob('*.bak')))

    def test_tampered_backup_or_changed_active_file_blocks_restore(self):
        self.active.write_bytes(self.old)
        self.call('install', '--apply')
        backup, = self.mods.glob('*.bak')
        backup.write_bytes(mod('1.3.8'))
        self.call('rollback', '--apply', ok=False)
        self.assertEqual(self.active.read_bytes(), self.new)
        backup.write_bytes(self.old)
        modified = mod(marker=b'changed')
        self.active.write_bytes(modified)
        self.call('rollback', '--apply', ok=False)
        self.assertEqual(self.active.read_bytes(), modified)

    def test_multiple_backups_require_explicit_digest(self):
        for data in (self.old, mod('1.3.8')):
            self.active.write_bytes(data)
            self.call('install', '--apply')
        self.call('rollback', '--apply', ok=False)
        self.call('rollback', '--apply', '--backup', '../secret', ok=False)
        self.call('rollback', '--apply', '--backup', digest(self.old))
        self.assertEqual(self.active.read_bytes(), self.old)

    def test_missing_paths_symlinks_and_hardlinks_are_never_followed(self):
        for path in (self.base / 'missing', '', self.game / '..' / self.game.name):
            self.call('install', '--apply', instance=path, ok=False)
        alias = self.base / 'alias'
        alias.symlink_to(self.game, target_is_directory=True)
        self.call('install', '--apply', instance=alias, ok=False)
        (self.base / 'mods').symlink_to(self.mods, target_is_directory=True)
        self.call('install', '--apply', instance=self.base, ok=False)
        target = self.base / 'not-a-mod'
        target.write_bytes(self.old)
        self.active.symlink_to(target)
        self.call('install', '--apply', ok=False)
        self.active.unlink()
        os.link(target, self.active)
        self.call('install', '--apply', ok=False)
        self.active.unlink()
        self.jar.unlink()
        self.jar.symlink_to(target)
        self.call('install', '--apply', ok=False)
        self.assertEqual(target.read_bytes(), self.old)
        self.assertEqual(self.snapshot(), self.original)

    def test_failure_before_exchange_preserves_active_and_allows_retry(self):
        self.active.write_bytes(self.old)
        rename = cli.atomic_rename

        def fail_swap(fd, source, target, *, exchange):
            if exchange:
                raise OSError('simulated storage error')
            rename(fd, source, target, exchange=False)

        with patch.object(cli, 'atomic_rename', side_effect=fail_swap):
            self.call('install', '--apply', ok=False)
        self.assertEqual(self.active.read_bytes(), self.old)
        self.assertFalse(list(self.mods.glob('*.swap')))
        backup, = self.mods.glob('*.bak')
        self.assertEqual(backup.read_bytes(), self.old)
        self.call('install', '--apply')
        with patch.object(cli, 'atomic_rename', side_effect=fail_swap):
            self.call('rollback', '--apply', ok=False)
        self.assertEqual(self.active.read_bytes(), self.new)
        self.assertFalse(list(self.mods.glob('*.swap')))
        self.call('rollback', '--apply')
        self.assertEqual(self.active.read_bytes(), self.old)

    def test_update_detects_external_change_during_staging(self):
        self.active.write_bytes(self.old)
        foreign = self.sentinels['mods/other.jar']
        original = cli.installed
        scans = 0

        def change_after_scan(fd):
            nonlocal scans
            result = original(fd)
            scans += 1
            if scans == 2:
                self.active.write_bytes(foreign)
            return result

        with patch.object(cli, 'installed', side_effect=change_after_scan):
            self.call('install', '--apply', ok=False)
        self.assertEqual(scans, 2)
        self.assertEqual(self.active.read_bytes(), foreign)
        self.assertEqual(next(self.mods.glob('*.bak')).read_bytes(), self.old)

    def test_no_clobber_if_another_file_arrives_during_first_install(self):
        rename = cli.atomic_rename

        def occupied(fd, source, name, *, exchange):
            self.assertFalse(exchange)
            self.active.write_bytes(b'new occupant')
            rename(fd, source, name, exchange=exchange)

        with patch.object(cli, 'atomic_rename', side_effect=occupied):
            self.call('install', '--apply', ok=False)
        self.assertEqual(self.active.read_bytes(), b'new occupant')

    def test_backup_race_uses_no_replace_and_does_not_exchange(self):
        self.active.write_bytes(self.old)
        rename = cli.atomic_rename

        def occupied(fd, source, name, *, exchange):
            self.assertFalse(exchange)
            self.assertTrue(name.endswith('.bak'))
            (self.mods / name).write_bytes(b'not our backup')
            rename(fd, source, name, exchange=exchange)

        with patch.object(cli, 'atomic_rename', side_effect=occupied):
            self.call('install', '--apply', ok=False)
        self.assertEqual(self.active.read_bytes(), self.old)
        self.assertEqual(next(self.mods.glob('*.bak')).read_bytes(), b'not our backup')

    def test_last_instant_replacement_preserves_foreign_inode_and_content(self):
        self.active.write_bytes(self.old)
        incoming = self.base / 'foreign'
        foreign = self.sentinels['mods/other.jar']
        incoming.write_bytes(foreign)
        identity = incoming.stat()
        rename = cli.atomic_rename

        def race(fd, source, name, *, exchange):
            if exchange:
                # A separate writer ignores the updater lock after all preflight checks.
                subprocess.run([sys.executable, '-I', '-B', '-c', 'import os,sys;os.replace(*sys.argv[1:])',
                                str(incoming), str(self.active)], check=True, cwd=self.base)
            rename(fd, source, name, exchange=exchange)

        with patch.object(cli, 'atomic_rename', side_effect=race):
            report = self.call('install', '--apply', expected_code=3)
        displaced, = self.mods.glob('*.swap')
        self.assertIn('身份', report)
        self.assertIn(displaced.name, report)
        self.assertIn('移回原名', report)
        self.assertTrue(os.path.samestat(identity, displaced.stat()))
        self.assertEqual(displaced.read_bytes(), foreign)
        self.assertEqual(next(self.mods.glob('*.bak')).read_bytes(), self.old)
        self.assertEqual(self.active.read_bytes(), self.new)
        self.assertIn('待确认', self.call('rollback', '--apply', ok=False))
        self.assertEqual(displaced.read_bytes(), foreign)

    def test_rollback_rejects_same_bytes_in_another_inode(self):
        self.active.write_bytes(self.old)
        self.call('install', '--apply')
        replacement = self.base / 'same bytes'
        replacement.write_bytes(self.new)
        identity = replacement.stat()
        rename = cli.atomic_rename

        def race(fd, source, name, *, exchange):
            replacement.replace(self.active)
            rename(fd, source, name, exchange=exchange)

        with patch.object(cli, 'atomic_rename', side_effect=race):
            report = self.call('rollback', '--apply', expected_code=3)
        displaced, = self.mods.glob('*.swap')
        self.assertTrue(os.path.samestat(identity, displaced.stat()))
        self.assertIn('文件身份', report)

    def test_last_instant_in_place_edit_keeps_displaced_bytes(self):
        self.active.write_bytes(self.old)
        identity = self.active.stat()
        rename = cli.atomic_rename

        def race(fd, source, name, *, exchange):
            if exchange:
                self.active.write_bytes(b'changed in place')
            rename(fd, source, name, exchange=exchange)

        with patch.object(cli, 'atomic_rename', side_effect=race):
            report = self.call('install', '--apply', expected_code=3)
        self.assertIn('文件内容已变化', report)
        displaced, = self.mods.glob('*.swap')
        self.assertTrue(os.path.samestat(identity, displaced.stat()))
        self.assertEqual(displaced.read_bytes(), b'changed in place')

    def test_unsupported_platform_and_missing_symbol_do_not_stage_files(self):
        self.active.write_bytes(self.old)
        original = self.snapshot()
        with patch.object(cli.sys, 'platform', 'unknown'):
            self.call('install')
            self.assertIn('拒绝写入', self.call('install', '--apply', ok=False))
        with patch('ctypes.CDLL', return_value=object()):
            self.assertIn('拒绝写入', self.call('install', '--apply', ok=False))
        self.assertEqual(self.snapshot(), original)

    def interrupt_after_rename(self, stage):
        # Terminate this isolated child before any finally block or directory sync runs.
        program = '''
import os, sys
sys.path.insert(0, sys.argv[1])
import inf_update as cli
rename = cli.atomic_rename
def interrupt(fd, source, name, *, exchange):
    rename(fd, source, name, exchange=exchange)
    phase = 'swap' if exchange else ('backup' if name.endswith('.bak') else 'install')
    if phase == sys.argv[2]:
        os._exit(73)
cli.atomic_rename = interrupt
sys.exit(cli.main(sys.argv[3:]))
'''
        args = [sys.executable, '-I', '-B', '-c', program, str(TOOLS), stage, 'install',
                '--release', str(self.release), '--instance', str(self.game), '--apply']
        result = subprocess.run(args, cwd=self.base, capture_output=True)
        self.assertEqual(result.returncode, 73, result.stderr)

    def test_interrupted_install_is_single_link_and_already_installed(self):
        self.interrupt_after_rename('install')
        self.assertEqual(self.active.stat().st_nlink, 1)
        self.assertEqual(self.active.read_bytes(), self.new)
        self.assertIn('相同', self.call('install', '--apply'))

    def test_interrupted_backup_is_single_link_and_reusable(self):
        self.active.write_bytes(self.old)
        self.interrupt_after_rename('backup')
        backup, = self.mods.glob('*.bak')
        self.assertEqual(backup.stat().st_nlink, 1)
        self.assertEqual(backup.read_bytes(), self.old)
        self.assertEqual(self.active.read_bytes(), self.old)
        self.call('install', '--apply')
        self.assertEqual(self.active.read_bytes(), self.new)
        self.call('rollback', '--apply')
        self.assertEqual(self.active.read_bytes(), self.old)

    def test_interrupted_exchange_blocks_apply_but_allows_preview(self):
        self.active.write_bytes(self.old)
        self.interrupt_after_rename('swap')
        retained, = self.mods.glob('*.swap')
        self.assertEqual(retained.read_bytes(), self.old)
        self.assertEqual(self.active.read_bytes(), self.new)
        state = self.snapshot()
        self.assertIn(retained.name, self.call('rollback'))
        self.assertIn(retained.name, self.call('rollback', '--apply', ok=False))
        self.assertEqual(self.snapshot(), state)

    def make_chain(self):
        self.active.write_bytes(mod('1.1.0'))
        self.jar.unlink()
        self.jar = self.jar.with_name('inf-client-1.21.11-1.3.9.jar')
        self.publish(self.old)
        self.call('install', '--apply')
        self.jar.unlink()
        self.jar = self.jar.with_name('inf-client-1.21.11-1.4.1.jar')
        self.publish(self.new)
        self.call('install', '--apply')

    def check_ambiguous_rollback(self, report):
        self.assertIn('回滚已提交，状态待确认', report)
        self.assertIn('不要重复执行', report)
        self.assertNotIn('重试', report)
        self.assertEqual(self.active.read_bytes(), self.old)
        retained, = self.mods.glob('*.swap')
        self.assertIn(retained.name, report)
        self.assertEqual(retained.read_bytes(), self.new)
        self.assertIn('待确认', self.call('rollback', '--apply', ok=False))
        self.assertEqual(self.active.read_bytes(), self.old)

    def test_directory_sync_failure_after_rollback_is_not_retryable(self):
        self.make_chain()
        sync = os.fsync

        def fail_on_directory(fd):
            if stat.S_ISDIR(os.fstat(fd).st_mode):
                raise OSError('injected directory sync failure')
            sync(fd)

        with patch.object(cli.os, 'fsync', side_effect=fail_on_directory):
            report = self.call('rollback', '--apply', expected_code=3)
        self.check_ambiguous_rollback(report)

    def test_read_failure_after_rollback_is_not_retryable(self):
        self.make_chain()
        read = cli.read

        def fail_on_new_active(fd, name, *args):
            if name == self.active.name and self.active.read_bytes() == self.old:
                raise OSError('injected read failure')
            return read(fd, name, *args)

        with patch.object(cli, 'read', side_effect=fail_on_new_active):
            report = self.call('rollback', '--apply', expected_code=3)
        self.check_ambiguous_rollback(report)

    def test_backup_change_during_exchange_keeps_original(self):
        self.active.write_bytes(self.old)
        original = self.active.stat()
        rename = cli.atomic_rename

        def race(fd, source, name, *, exchange):
            rename(fd, source, name, exchange=exchange)
            if exchange:
                next(self.mods.glob('*.bak')).write_bytes(b'changed backup')

        with patch.object(cli, 'atomic_rename', side_effect=race):
            report = self.call('install', '--apply', expected_code=3)
        self.assertIn('备份已变化', report)
        retained, = self.mods.glob('*.swap')
        self.assertTrue(os.path.samestat(original, retained.stat()))
        self.assertEqual(retained.read_bytes(), self.old)

    def test_displaced_file_replaced_after_read_is_not_deleted(self):
        self.active.write_bytes(self.old)
        read = cli.read
        foreign = self.base / 'unexpected'
        foreign.write_bytes(self.sentinels['mods/other.jar'])
        identity = foreign.stat()

        def race(fd, name, *args):
            data = read(fd, name, *args)
            if name.endswith('.swap') and data == self.old:
                foreign.replace(self.mods / name)
            return data

        with patch.object(cli, 'read', side_effect=race):
            report = self.call('install', '--apply', expected_code=3)
        self.assertIn('文件身份', report)
        retained, = self.mods.glob('*.swap')
        self.assertTrue(os.path.samestat(identity, retained.stat()))
        self.assertEqual(retained.read_bytes(), self.sentinels['mods/other.jar'])

    def test_linked_manifest_and_backup_are_rejected_without_touching_targets(self):
        manifest = self.base / 'manifest'
        self.sums.rename(manifest)
        self.sums.symlink_to(manifest)
        self.call('install', '--apply', ok=False)
        self.assertEqual(self.snapshot(), self.original)
        self.sums.unlink()
        manifest.rename(self.sums)
        self.active.write_bytes(self.old)
        self.call('install', '--apply')
        backup, = self.mods.glob('*.bak')
        target = self.base / 'other'
        backup.rename(target)
        backup.symlink_to(target)
        self.call('rollback', '--apply', ok=False)
        self.assertEqual(self.active.read_bytes(), self.new)
        self.active.write_bytes(self.old)
        self.call('install', '--apply', ok=False)
        self.assertEqual(self.active.read_bytes(), self.old)
        self.assertTrue(backup.is_symlink())
        self.assertEqual(target.read_bytes(), self.old)

    def test_rollback_chain_works_offline_without_release_files(self):
        self.active.write_bytes(mod('1.1.0'))
        self.call('install', '--apply')
        self.jar.unlink()
        self.jar = self.jar.with_name('inf-client-1.21.11-1.10.0.jar')
        self.publish(mod('1.10.0'))
        self.call('install', '--apply')
        self.release.rename(self.base / 'detached')
        self.call('rollback', '--apply')
        self.assertEqual(self.active.read_bytes(), self.new)
        self.call('rollback', '--apply')
        self.assertEqual(self.active.read_bytes(), mod('1.1.0'))

    def test_concurrent_update_refused_before_writing(self):
        import fcntl
        with cli.directory(self.mods) as fd:
            fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
            self.call('install', '--apply', ok=False)
        self.assertEqual(self.snapshot(), self.original)


if __name__ == '__main__':
    unittest.main()
