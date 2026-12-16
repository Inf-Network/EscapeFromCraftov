"""Offline diagnostics against synthetic files, including negative and privacy cases."""
import contextlib
import hashlib
import io
import json
import os
from pathlib import Path
import socket
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch
import zipfile

import inf_check as check
from test_inf_update import archive, digest, mod

TOOLS = Path(__file__).resolve().parent
MC = '1.21.11'
CURRENT = '1.9.7'
LOADER = '0.20.1'
API = '0.141.7+1.21.11'
MANUAL = ['--minecraft', MC, '--loader', LOADER, '--java', '21']


# The proxy's historical import fixture still calls client() with a 1.5.0 filename.
def client(version='1.5.0', omit=None, missing_reveal=None, missing_motion=None, missing_condition=None, missing_hand=None,
           missing_notice=None, **kwargs):
    with zipfile.ZipFile(io.BytesIO(mod(version=version, **kwargs))) as jar:
        files = {n: jar.read(n) for n in jar.namelist()}
    descriptor = (TOOLS.parent / 'src/main/resources/inf-client.mixins.json').read_bytes()
    if omit:
        config = json.loads(descriptor)
        config['client'].remove(omit)
        descriptor = json.dumps(config).encode()
    files['inf-client.mixins.json'] = descriptor
    for name in json.loads(descriptor)['client']:
        files['net/infnetwork/snowball/craftov/client/mixin/' + name + '.class'] = b'\xca\xfe\xba\xbe'
    for suffix in ('', '$Window', '$Mark', '$Fill'):
        if suffix != missing_reveal:
            files[f'net/infnetwork/snowball/craftov/client/CrateReveal{suffix}.class'] = b'\xca\xfe\xba\xbe'
    for name in ('FocusMotion', 'HandPresentation', 'InfPayloads$FocusOffer', 'InfPayloads$FocusEnd'):
        if name != missing_motion:
            files[f'net/infnetwork/snowball/craftov/client/{name}.class'] = b'\xca\xfe\xba\xbe'
    for name in ('client/InfPayloads$ConditionCaps', 'core/hud/HudFrame$Condition'):
        if name != missing_condition:
            files[f'net/infnetwork/snowball/craftov/{name}.class'] = b'\xca\xfe\xba\xbe'
    for name in ('client/InfPayloads$HandCaps', 'client/InfPayloads$HandDisplay', 'core/hud/HandFrame'):
        if name != missing_hand:
            files[f'net/infnetwork/snowball/craftov/{name}.class'] = b'\xca\xfe\xba\xbe'
    for name in ('client/HudNotices', 'client/HudNotices$Row', 'client/InfPayloads$NoticeCaps',
                 'client/InfPayloads$NoticeDisplay', 'core/hud/NoticeFrame'):
        if name != missing_notice:
            files[f'net/infnetwork/snowball/craftov/{name}.class'] = b'\xca\xfe\xba\xbe'
    return archive(files)


def api(version=API, nested=None, **kwargs):
    kwargs.setdefault('jars', [{'file': 'META-INF/jars/example.jar'}])
    return archive({'fabric.mod.json': json.dumps(dict(id='fabric-api', version=version, **kwargs)),
                    'META-INF/jars/example.jar': archive({'fabric.mod.json': json.dumps(nested or {'id': 'example'})})})


def fingerprint(root):
    result = {}
    for f in [root, *root.rglob('*')]:
        st = f.lstat()
        content = digest(f.read_bytes()) if f.is_file() and not f.is_symlink() else None
        result[f.relative_to(root)] = st.st_ino, st.st_mode, st.st_mtime_ns, content
    return result


class CheckTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory(dir=TOOLS, prefix='.check-test-')
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.game = self.root / '实例 A'
        self.mods = self.game / 'mods'
        self.mods.mkdir(parents=True)
        self.active = self.mods / '改名后的 INF.jar'
        self.active.write_bytes(client(version=CURRENT))
        self.fabric = self.mods / 'api.jar'
        self.fabric.write_bytes(api())
        self.dist = self.root / 'release'
        self.dist.mkdir()
        self.jar = self.dist / f'inf-client-{MC}-{CURRENT}.jar'
        self.jar.write_bytes(client(version=CURRENT))
        self.pack = self.jar.with_suffix('.mrpack')
        self.index = {'game': 'minecraft', 'formatVersion': 1, 'versionId': CURRENT,
                      'dependencies': {'minecraft': MC, 'fabric-loader': LOADER},
                      'files': [{'path': 'mods/fabric-api-' + API + '.jar', 'fileSize': len(api()),
                                 'env': {'client': 'required'}, 'downloads': ['https://example.invalid/api.jar'],
                                 'hashes': {'sha1': hashlib.sha1(api()).hexdigest(),
                                            'sha512': hashlib.sha512(api()).hexdigest()}}]}
        self.publish()

    def publish(self):
        self.pack.write_bytes(archive({'modrinth.index.json': json.dumps(self.index),
                                       'overrides/mods/' + self.jar.name: self.jar.read_bytes()}))
        (self.dist / 'SHA256SUMS').write_text(''.join(f'{digest(f.read_bytes())}  {f.name}\n'
                                                     for f in [self.jar, self.pack]))

    def run_check(self, *args, code=0, game=True):
        before = fingerprint(self.root)
        argv = ['--instance', str(self.game)] if game else []
        output = io.StringIO()
        with contextlib.redirect_stdout(output), contextlib.redirect_stderr(output):
            result = check.main(argv + list(map(str, args)))
        self.assertEqual(result, code, output.getvalue())
        self.assertEqual(fingerprint(self.root), before)
        return output.getvalue()

    def prism(self, mc=MC, loader=LOADER):
        parts = [{'uid': 'net.minecraft', 'version': mc}, {'uid': 'net.fabricmc.fabric-loader', 'version': loader}]
        (self.game / 'mmc-pack.json').write_text(json.dumps({'components': parts}))

    def profile(self, **kwargs):
        folder = self.game / 'versions' / 'client'
        folder.mkdir(parents=True, exist_ok=True)
        descriptor = dict(id='client', inheritsFrom=MC, mainClass='net.fabricmc.loader.impl.launch.knot.KnotClient',
                          libraries=[{'name': 'net.fabricmc:fabric-loader:' + LOADER},
                                     {'name': 'net.fabricmc:intermediary:' + MC}])
        descriptor.update(kwargs)
        (folder / 'client.json').write_text(json.dumps(descriptor))

    def test_renamed_mod_release_and_api_pins(self):
        output = self.run_check(*MANUAL, '--release', self.dist)
        self.assertIn(self.active.name, output)
        self.assertIn('SHA-512', output)
        self.assertIn('SHA256SUMS', output)

    def test_jar_and_pack_independent_of_launcher(self):
        for flag, path in [('--jar', self.jar), ('--mrpack', self.pack)]:
            self.assertIn(CURRENT, self.run_check(flag, path, '--sha256', digest(client(version=CURRENT)), game=False))
            self.run_check(flag, path, '--sha256', 'a' * 64, game=False, code=1)

    def test_prism_component_and_game_directory(self):
        self.prism()
        self.run_check('--java', '21')
        target = self.game / '.minecraft'
        target.mkdir()
        self.mods.rename(target / 'mods')
        self.run_check('--java', '25', '--mrpack', self.pack)
        target.rename(self.game / 'minecraft')
        self.run_check('--java', '25')
        self.mods.mkdir()
        self.run_check('--java', '25', code=1)

    def test_no_unverified_success_or_inference_from_package(self):
        output = self.run_check('--mrpack', self.pack, code=3)
        for flag in ['--minecraft', '--loader', '--java']:
            self.assertIn(flag, output)
        self.assertNotIn('只读检查通过', output)

    def test_prism_conflict_and_numeric_comparison(self):
        self.prism('1.21.10', '0.9.10')
        output = self.run_check('--minecraft', MC, '--java', '17', code=1)
        for reason in ('版本冲突', '游戏版本不符', 'Java 版本过低', 'Loader 版本过低'):
            self.assertIn(reason, output)
        self.prism(loader='0.100.0')
        self.run_check('--java', '21')

    def test_selected_version_only_and_vanilla_rejected(self):
        self.profile()
        self.run_check('--version-id', 'client', '--java', '21')
        self.profile(inheritsFrom='1.21.9')
        self.assertIn('版本冲突', self.run_check('--version-id', 'client', '--java', '21', code=1))
        self.profile(libraries=[], mainClass='net.minecraft.client.main.Main')
        self.assertIn('缺少或重复声明', self.run_check('--version-id', 'client', *MANUAL, code=1))

    def test_only_runtime_loader_counts_in_selected_profile(self):
        name = 'net.fabricmc:fabric-loader:' + LOADER
        for classifier in ('sources', 'javadoc'):
            with self.subTest(classifier=classifier):
                excluded = {'name': name + ':' + classifier}
                self.profile(libraries=[excluded])
                self.run_check('--version-id', 'client', '--java', 21, code=1)
                self.profile(libraries=[excluded, {'name': name}])
                self.run_check('--version-id', 'client', '--java', 21)
        self.profile(libraries=[{'name': name + ':custom'}])
        self.run_check('--version-id', 'client', '--java', 21, code=3)

    def test_loader_rule_order_and_conditional_applicability(self):
        allow, deny = {'action': 'allow'}, {'action': 'disallow'}
        here = 'osx' if sys.platform == 'darwin' else 'linux'
        conditional = dict(deny, features={'unknown': True})
        for rules, code in [([deny], 1), ([allow, deny], 1), ([deny, allow], 0),
                            ([dict(allow, os={'name': here})], 0), ([dict(allow, os={'name': 'windows'})], 1),
                            ([allow, conditional], 3), ([conditional, allow], 0),
                            ([dict(allow, os={'arch': 'x86_64'})], 3), ([{'action': 'other'}], 3)]:
            with self.subTest(rules=rules):
                self.profile(libraries=[{'name': 'net.fabricmc:fabric-loader:' + LOADER, 'rules': rules}])
                self.run_check('--version-id', 'client', *MANUAL, code=code)

    def test_inactive_libraries_do_not_override_runtime_versions(self):
        self.profile(libraries=[{'name': 'net.fabricmc:fabric-loader:0.19.0', 'rules': [{'action': 'disallow'}]},
                                {'name': 'net.fabricmc:intermediary:1.21.9:sources'},
                                {'name': 'net.fabricmc:fabric-loader:' + LOADER}])
        self.run_check('--version-id', 'client', '--java', '21')

    def test_api_providing_inf_is_a_conflict_even_when_real_inf_exists(self):
        self.fabric.write_bytes(api(provides=['inf_client']))
        result = self.run_check(*MANUAL, code=1)
        self.assertIn('声明提供 inf_client', result)
        self.assertIn(self.fabric.name, result)

    def test_nested_api_requirements_match_real_and_incompatible_versions(self):
        for field, rule, code in [('minecraft', '1.21.10', 1), ('minecraft', '>=1.21.12', 1),
                                  ('minecraft', '>=1.21.5-beta.1', 0), ('minecraft', '>1.19-alpha.22.11.a', 0),
                                  ('minecraft', '>=1.16-rc.3', 0), ('minecraft', '>=1.21.11-beta.1', 0),
                                  ('minecraft', '<1.21.11-', 1), ('minecraft', ['1.21.10', '1.21.11'], 3),
                                  ('java', '>=22', 1), ('java', '>=21', 0), ('java', '>=21 <25', 3),
                                  ('fabricloader', '>=0.20.2', 1), ('fabricloader', '>=0.17.3', 0),
                                  ('fabricloader', '~0.20', 3)]:
            with self.subTest(field=field, rule=rule):
                self.fabric.write_bytes(api(nested={'id': 'example', 'depends': {field: rule}}))
                result = self.run_check(*MANUAL, code=code)
                if code:
                    self.assertIn('内嵌模块', result)

    def test_nested_environment_and_alias_are_checked_in_client_scope(self):
        self.fabric.write_bytes(api(nested={'id': 'example', 'environment': 'server', 'depends': {'java': '>=22'}}))
        self.run_check(*MANUAL)
        self.fabric.write_bytes(api(nested={'id': 'example', 'environment': 'client', 'provides': ['inf_client']}))
        self.assertIn('声明提供 inf_client', self.run_check(*MANUAL, code=1))
        self.fabric.write_bytes(api(nested={'id': 'example', 'jars': [{'file': 'more.jar'}]}))
        self.run_check(*MANUAL, code=3)

    def test_reveal_helpers_are_required_from_190(self):
        for suffix in ('', '$Window', '$Mark', '$Fill'):
            with self.subTest(suffix=suffix):
                self.active.write_bytes(client(version=CURRENT, missing_reveal=suffix))
                self.assertIn('INF 包损坏', self.run_check(*MANUAL, code=1))
        self.active.write_bytes(client(version='1.8.2', missing_reveal='$Window'))
        self.run_check(*MANUAL)

    def test_notice_classes_required_from_197(self):
        for name in ('client/HudNotices', 'client/HudNotices$Row', 'client/InfPayloads$NoticeCaps',
                     'client/InfPayloads$NoticeDisplay', 'core/hud/NoticeFrame'):
            self.active.write_bytes(client(version=CURRENT, missing_notice=name))
            self.run_check(*MANUAL, code=1)
            self.active.write_bytes(client(version='1.9.6', missing_notice=name))
            self.run_check(*MANUAL)

    def test_hand_classes_required_from_196(self):
        for name in ('client/InfPayloads$HandCaps', 'client/InfPayloads$HandDisplay', 'core/hud/HandFrame'):
            self.active.write_bytes(client(version=CURRENT, missing_hand=name))
            self.run_check(*MANUAL, code=1)
            self.active.write_bytes(client(version='1.9.5', missing_hand=name))
            self.run_check(*MANUAL)

    def test_condition_classes_required_from_195(self):
        for name in ('client/InfPayloads$ConditionCaps', 'core/hud/HudFrame$Condition'):
            self.active.write_bytes(client(version=CURRENT, missing_condition=name))
            self.run_check(*MANUAL, code=1)
            self.active.write_bytes(client(version='1.9.4', missing_condition=name))
            self.run_check(*MANUAL)

    def test_first_person_support_classes_required_from_194(self):
        for name in ('FocusMotion', 'HandPresentation', 'InfPayloads$FocusOffer', 'InfPayloads$FocusEnd'):
            self.active.write_bytes(client(version=CURRENT, missing_motion=name))
            self.run_check(*MANUAL, code=1)
            self.active.write_bytes(client(version='1.9.3', missing_motion=name))
            self.run_check(*MANUAL)

    def test_required_mixin_cannot_disappear_with_its_declaration(self):
        for name in ('GameRendererMixin', 'ConnectionMixin', 'ChatComponentAccessor',
                     'CratePacketsMixin', 'CrateScreenMixin', 'HandRendererMixin', 'HandLayers', 'HandTransform'):
            with self.subTest(name=name):
                self.active.write_bytes(client(version=CURRENT, omit=name))
                self.run_check(*MANUAL, code=1)
                self.jar.write_bytes(self.active.read_bytes())
                self.publish()
                self.run_check('--jar', self.jar, game=False, code=1)
                self.run_check('--mrpack', self.pack, game=False, code=1)
                self.run_check('--release', self.dist, game=False, code=1)
        self.active.write_bytes(client(version='1.0.0', omit='ConnectionMixin'))
        self.run_check(*MANUAL)

    def test_chat_layout_is_required_starting_with_152(self):
        self.active.write_bytes(client(version='1.5.1', omit='ChatComponentAccessor'))
        self.run_check(*MANUAL)
        self.active.write_bytes(client(version='1.5.2'))
        self.run_check(*MANUAL)
        self.active.write_bytes(client(version='1.5.2', omit='ChatComponentAccessor'))
        self.assertIn('INF 包损坏', self.run_check(*MANUAL, code=1))

    def test_pack_version_must_be_integer_and_links_must_be_complete(self):
        for invalid in (True, 1.0, '1'):
            with self.subTest(version=invalid):
                self.index['formatVersion'] = invalid
                self.publish()
                self.run_check('--mrpack', self.pack, game=False, code=1)
        self.index['formatVersion'] = 1
        for url in ('https://', 'https:///api.jar', 'http://example.invalid/api.jar', 'https://bad host/api.jar',
                    'https://example.invalid', 'https://example.invalid:99999/api.jar', 'https://name@host/api.jar',
                    'https://example.invalid/\napi.jar', 'https://example.invalid/api%ZZ.jar'):
            with self.subTest(url=url):
                self.index['files'][0]['downloads'] = ['https://example.invalid/ok.jar', url]
                self.publish()
                self.run_check('--release', self.dist, game=False, code=1)

    def test_missing_and_misplaced_modpack(self):
        self.active.unlink()
        self.fabric.unlink()
        (self.mods / 'wrong.mrpack').write_bytes(self.pack.read_bytes())
        output = self.run_check(*MANUAL, code=1)
        for text in ['缺少 INF', '缺少 Fabric API', '用启动器导入']:
            self.assertIn(text, output)

    def test_duplicates_and_disabled_mods(self):
        for name in ['.hidden.jar', 'duplicate.jar.disabled', 'notes.txt']:
            (self.mods / name).write_bytes(client(version=CURRENT))
        self.run_check(*MANUAL)
        (self.mods / 'dup.JAR').write_bytes(client(version=CURRENT))
        (self.mods / 'dedupe.jar').write_bytes(api())
        output = self.run_check(*MANUAL, code=1)
        for text in ['重复安装 INF', '重复安装 Fabric API', 'dup.JAR', self.active.name, 'dedupe.jar']:
            self.assertIn(text, output)

    def test_wrong_api_old_and_newer_versions(self):
        for value in ('0.141.6+1.21.11', '0.141.8+1.21.10', '0.9.12+1.21.11'):
            self.fabric.write_bytes(api(value))
            self.assertIn('Fabric API 版本过低或游戏版本不符', self.run_check(*MANUAL, code=1))
        self.fabric.write_bytes(api('0.141.10+1.21.11'))
        self.run_check(*MANUAL)
        self.fabric.write_bytes(api('0.141.7'))
        self.run_check(*MANUAL, code=3)

    def test_fake_api_same_version_and_incomplete_jar(self):
        self.fabric.write_bytes(api(extra='different'))
        self.assertIn('摘要或大小不符', self.run_check(*MANUAL, '--mrpack', self.pack, code=1))
        self.fabric.write_bytes(api(jars=[{'file': 'gone.jar'}]))
        self.assertIn('Fabric API 损坏', self.run_check(*MANUAL, code=1))

    def test_broken_inner_module_with_valid_outer_crc(self):
        with zipfile.ZipFile(io.BytesIO(api())) as original:
            meta = original.read('fabric.mod.json')
        self.fabric.write_bytes(archive({'fabric.mod.json': meta, 'META-INF/jars/example.jar': b'broken'}))
        self.assertIn('Fabric API 损坏', self.run_check(*MANUAL, code=1))

    def test_api_may_require_newer_loader_and_java_than_inf(self):
        self.fabric.write_bytes(api(depends={'minecraft': '1.21.10', 'java': '>=22', 'fabricloader': '>=0.20.2'}))
        result = self.run_check(*MANUAL, code=1)
        for reason in ('内部声明的游戏版本不符', '要求 Java >=22', '要求 Fabric Loader >=0.20.2'):
            self.assertIn(reason, result)
        self.fabric.write_bytes(api(depends={'minecraft': ['1.21.11', '1.21.12']}))
        self.run_check(*MANUAL, code=3)

    def test_corrupt_and_conflicting_installed_files(self):
        for data in (b'not a zip', client(mc='1.21.10'), client(entry=False), mod(), client(marker=b'different')):
            self.active.write_bytes(data)
            self.run_check(*MANUAL, '--jar', self.jar, code=1)
        self.active.write_bytes(client(version=CURRENT))
        (self.mods / 'alias.jar').write_bytes(archive({'fabric.mod.json': '{"id":"other","provides":["inf_client"]}'}))
        self.assertIn('声明提供', self.run_check(*MANUAL, code=1))

    def test_corrupt_reference_pack_and_manifest(self):
        self.index['files'][0]['path'] = '../fabric-api.jar'
        self.publish()
        self.run_check('--release', self.dist, game=False, code=1)
        self.pack.write_bytes(b'not a zip')
        self.run_check('--mrpack', self.pack, game=False, code=1)
        self.pack.unlink()
        self.run_check('--release', self.dist, game=False, code=1)
        self.jar.write_bytes(archive({'../escape': b'file'}))
        self.run_check('--jar', self.jar, game=False, code=1)

    def test_links_and_interrupted_updates(self):
        (self.mods / 'linked.jar').symlink_to(self.active)
        self.assertIn('链接', self.run_check(*MANUAL, code=1))
        (self.mods / 'linked.jar').unlink()
        pending = self.mods / ('.inf-update-' + 'f' * 32 + '.swap')
        pending.write_bytes(b'unknown')
        self.assertIn('交换文件', self.run_check(*MANUAL, code=1))
        pending.unlink()
        self.mods.rename(self.game / 'real')
        self.mods.symlink_to('real', target_is_directory=True)
        self.run_check(*MANUAL, code=1)

    def test_no_sensitive_reads_network_or_writes(self):
        self.profile()
        secret = 'UNRELATED-ACCOUNT-DATA'
        for path in ['launcher_accounts.json', 'launcher_profiles.json', 'accounts.json', 'options.txt',
                     'servers.dat', 'logs/latest.log', 'inf-event/player.infkey', 'config/test.json', 'saves/level.dat']:
            f = self.game / path
            f.parent.mkdir(exist_ok=True)
            f.write_text(secret)
        before = fingerprint(self.game)
        opened = []
        original = os.open
        original_io = io.open

        def fd_only(fd, mode, *args, **kwargs):
            self.assertIsInstance(fd, int)
            self.assertEqual(mode, 'rb')
            return original_io(fd, mode, *args, **kwargs)

        def guard(path, flags, *args, **kwargs):
            self.assertFalse(flags & (os.O_WRONLY | os.O_RDWR | os.O_CREAT | os.O_TRUNC))
            if not flags & os.O_DIRECTORY:
                opened.append(str(path))
            return original(path, flags, *args, **kwargs)

        with patch.object(os, 'open', side_effect=guard), patch.object(socket, 'socket', side_effect=AssertionError), \
                patch.object(subprocess, 'Popen', side_effect=AssertionError), patch('builtins.open', side_effect=AssertionError), \
                patch('io.open', side_effect=fd_only):
            output = io.StringIO()
            with contextlib.redirect_stdout(output):
                result = check.main(['--instance', str(self.game), '--version-id', 'client', '--java', '21'])
        self.assertEqual(result, 0, output.getvalue())
        self.assertEqual(set(opened), {'client.json', self.active.name, self.fabric.name})
        self.assertNotIn(secret, output.getvalue())
        self.assertEqual(fingerprint(self.game), before)

    def test_command_refuses_apply_and_path_traversal(self):
        for extra in (['--version-id', '../accounts'], ['--apply'], ['--instance', '']):
            with contextlib.redirect_stderr(io.StringIO()), self.assertRaises(SystemExit) as error:
                check.main(['--instance', str(self.game)] + extra)
            self.assertEqual(error.exception.code, 2)


if __name__ == '__main__':
    unittest.main()
