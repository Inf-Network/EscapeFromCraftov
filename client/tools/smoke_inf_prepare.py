#!/usr/bin/env python3
"""Offline smoke test using a built release and disposable copies of cached artifacts."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import socket
import subprocess
import sys
import tempfile
from unittest.mock import patch
import zipfile

sys.dont_write_bytecode = True
sys.path.insert(0, str(Path(__file__).resolve().parent))
from smoke_inf_check import BUILD, TOOLS, run as diagnose, snapshot


def require(ok, detail):
    if not ok:
        raise AssertionError(detail)


def prepare(root, args, *extra, code=0, message):
    before = snapshot(root)
    result = subprocess.run([sys.executable, '-I', '-B', str(TOOLS / 'inf_prepare.py'), *map(str, args), *extra],
                            cwd=root, capture_output=True, text=True, timeout=30)
    text = result.stdout + result.stderr
    require(result.returncode == code and message in text, (result.returncode, text))
    if code or not extra:
        require(before == snapshot(root), 'Preview or rejection mutated the fixture')
    print('PASS', message, '· exit', code)
    return text


def consume(root, source, release, mc, loader, version, originals):
    # Use the same importer as event_client, with no downloads or real launcher profile.
    def offline(*args, **kwargs):
        raise AssertionError('Unexpected network or dependency request')

    imported = root / '导入副本'
    imported.mkdir()
    copy = root / source.name
    shutil.copyfile(source, copy)
    with patch.dict(os.environ, {'HOME': str(root)}), patch.object(socket, 'getaddrinfo', offline), \
            patch.object(socket.socket, 'connect', offline), patch.object(socket.socket, 'connect_ex', offline):
        import minecraft_launcher_lib as launcher
        mrpack = launcher.mrpack
        info = mrpack.get_mrpack_information(copy)
        require(info['versionId'] == version and info['minecraftVersion'] == mc and not info['optionalFiles'], info)
        expected = launcher.mod_loader.get_mod_loader('fabric').get_installed_version(mc, loader)
        selected = mrpack.get_mrpack_launch_version(copy)
        require(selected == expected == f'fabric-loader-{loader}-{mc}', selected)
        with patch.object(mrpack, 'download_file', offline), patch.object(mrpack, 'install_minecraft_version', offline):
            mrpack.install_mrpack(copy, root / 'empty-runtime', imported,
                                  mrpack_install_options={'skipDependenciesInstall': True})
    got = {f.relative_to(imported).as_posix(): f.read_bytes() for f in imported.rglob('*') if f.is_file()}
    require(got == originals, 'Importer did not install the exact local mods')
    print('PASS minecraft-launcher-lib import ·', selected, '· two original JARs')
    diagnose(imported, '--release', release, '--minecraft', mc, '--loader', loader, '--java', '21', message='SHA-512')


def main():
    parser = argparse.ArgumentParser(description='本树客户端产物和本地 Gradle 缓存的隔离回归。')
    parser.add_argument('--cache', required=True, type=Path, help='Gradle caches 目录')
    parser.add_argument('--launcher', action='store_true', help='使用已安装的 minecraft-launcher-lib 实际导入副本')
    args = parser.parse_args()
    props = dict(line.split('=', 1) for line in (TOOLS.parent / 'gradle.properties').read_text().splitlines()
                 if '=' in line and not line.startswith('#'))
    mc, loader, api = (props[key + '_version'] for key in ('minecraft', 'loader', 'fabric'))
    jar, = (BUILD / 'libs').glob(f'inf-client-{mc}-*.jar')
    pack = BUILD / 'distributions' / jar.with_suffix('.mrpack').name
    with zipfile.ZipFile(pack) as z:
        version = json.loads(z.read('modrinth.index.json'))['versionId']
    libs = args.cache / 'modules-2/files-2.1'
    fabric, = (libs / 'net.fabricmc.fabric-api/fabric-api' / api).glob(f'*/fabric-api-{api}.jar')
    with tempfile.TemporaryDirectory(dir=BUILD, prefix='inf-prepare-') as tmp:
        root = Path(tmp)
        release, instance = root / '发行副本', root / 'INF A'
        release.mkdir()
        for file in (jar, pack):
            shutil.copyfile(file, release / file.name)
        (release / 'SHA256SUMS').write_text(''.join(
            f'{hashlib.sha256(f.read_bytes()).hexdigest()}  {f.name}\n' for f in (jar, pack)))
        local = root / 'API.jar'
        shutil.copyfile(fabric, local)
        originals = {'mods/' + f.name: f.read_bytes() for f in (jar, fabric)}
        command = ['--release', release, '--fabric-api', local, '--target', instance]
        text = prepare(root, command, message='仅预览')
        token = re.search(r'--apply ([0-9a-f]{16})', text)[1]
        prepare(root, command, '--apply', 'wrong', code=1, message='预览码')
        local.write_bytes(local.read_bytes()[:-1])
        prepare(root, command, '--apply', token, code=1, message='SHA-512')
        shutil.copyfile(fabric, local)
        before = snapshot(release), snapshot(local)
        prepare(root, command, '--apply', token, message='新实例已创建')
        prepare(root, command, '--apply', token, code=1, message='拒绝覆盖')
        diagnose(instance, '--release', release, '--java', '21', message='[实例描述] Fabric Loader ' + loader)
        diagnose(instance, '--release', release, '--java', '17', code=1, message='Java 版本过低')
        generated, = instance.glob('*-local.mrpack')
        with zipfile.ZipFile(generated) as pack:
            index = json.loads(pack.read('modrinth.index.json'))
            require(index['dependencies'] == {'minecraft': mc, 'fabric-loader': loader} and index['files'] == [], index)
            for path, data in originals.items():
                require((instance / '.minecraft' / path).read_bytes() == data == pack.read('overrides/' + path), path)
        print('PASS', 'INF', version, 'Minecraft', mc, 'Fabric Loader', loader, 'Fabric API', api)
        if args.launcher:
            consume(root, generated, release, mc, loader, version, originals)
        require((snapshot(release), snapshot(local)) == before, 'Input changed')
    print('PASS sources unchanged · temporary fixtures removed')


if __name__ == '__main__':
    main()
