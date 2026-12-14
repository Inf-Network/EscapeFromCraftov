#!/usr/bin/env python3
"""Exercise the diagnostic CLI with a local client build and cached game libraries only."""
import argparse
import hashlib
import json
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import zipfile

TOOLS = Path(__file__).resolve().parent
BUILD = TOOLS.parent / 'build'


def snapshot(root):
    result = {}
    for file in [root, *root.rglob('*')]:
        st = file.stat()
        contents = hashlib.sha256(file.read_bytes()).hexdigest() if file.is_file() else None
        result[file.relative_to(root)] = st.st_ino, st.st_mode, st.st_mtime_ns, contents
    return result


def run(game, *args, code=0, message):
    before = snapshot(game.parent)
    command = [sys.executable, '-I', '-B', str(TOOLS / 'inf_check.py'), '--instance', str(game), *map(str, args)]
    result = subprocess.run(command, capture_output=True, text=True, cwd=game.parent, timeout=30)
    if result.returncode != code or message not in result.stdout or result.stderr:
        raise AssertionError((result.returncode, result.stdout, result.stderr))
    if snapshot(game.parent) != before:
        raise AssertionError('Diagnostic changed the fixture')
    print('PASS', message, '· exit', code, '· fixture unchanged')


def main():
    parser = argparse.ArgumentParser(description='仅使用本地 Gradle 缓存和 client 构建产物创建一次性实例。')
    parser.add_argument('--cache', type=Path, required=True, help='本地 Gradle caches 目录')
    cache = parser.parse_args().cache
    props = dict(line.split('=', 1) for line in (TOOLS.parent / 'gradle.properties').read_text().splitlines()
                 if '=' in line and not line.startswith('#'))
    mc, loader, api = (props[key + '_version'] for key in ('minecraft', 'loader', 'fabric'))
    libs = cache / 'modules-2/files-2.1'
    loader_jar, = (libs / 'net.fabricmc/fabric-loader' / loader).glob(f'*/fabric-loader-{loader}.jar')
    api_jar, = (libs / 'net.fabricmc.fabric-api/fabric-api' / api).glob(f'*/fabric-api-{api}.jar')
    game_jar = cache / 'fabric-loom' / mc / 'minecraft-client.jar'
    with zipfile.ZipFile(game_jar) as z:
        game_meta = json.loads(z.read('version.json'))
    with zipfile.ZipFile(loader_jar) as z:
        loader_meta = json.loads(z.read('fabric.mod.json'))
        installer = json.loads(z.read('fabric-installer.json'))
    if game_meta['id'] != mc or loader_meta['version'] != loader or loader_meta['id'] != 'fabricloader':
        raise ValueError('缓存版本不匹配')
    inf, = (BUILD / 'libs').glob(f'inf-client-{mc}-*.jar')
    pack = BUILD / 'distributions' / inf.with_suffix('.mrpack').name
    with tempfile.TemporaryDirectory(dir=BUILD, prefix='inf-launch-check-') as dirname:
        root = Path(dirname)
        game, dist = root / 'game', root / 'release'
        mods = game / 'mods'
        mods.mkdir(parents=True)
        dist.mkdir()
        for source in (inf, pack):
            shutil.copyfile(source, dist / source.name)
        (dist / 'SHA256SUMS').write_text(''.join(
            f'{hashlib.sha256(path.read_bytes()).hexdigest()}  {path.name}\n' for path in (inf, pack)))
        # Use the installed library layout and a minimal, account-free Fabric version descriptor.
        vanilla = game / 'versions' / mc
        vanilla.mkdir(parents=True)
        shutil.copyfile(game_jar, vanilla / (mc + '.jar'))
        shutil.copyfile(game_jar.parent / 'mojang_minecraft_info.json', vanilla / (mc + '.json'))
        loader_dir = game / 'libraries/net/fabricmc/fabric-loader' / loader
        loader_dir.mkdir(parents=True)
        shutil.copyfile(loader_jar, loader_dir / loader_jar.name)
        key = f'fabric-loader-{loader}-{mc}'
        profile = game / 'versions' / key / (key + '.json')
        profile.parent.mkdir()
        loader_coord = 'net.fabricmc:fabric-loader:' + loader

        def select_loader(library):
            profile.write_text(json.dumps(dict(id=key, inheritsFrom=mc, mainClass=installer['mainClass']['client'],
                                               libraries=[library, dict(name='net.fabricmc:intermediary:' + mc)])))

        select_loader(dict(name=loader_coord))
        shutil.copyfile(api_jar, mods / api_jar.name)
        with zipfile.ZipFile(pack) as z:
            (mods / inf.name).write_bytes(z.read('overrides/mods/' + inf.name))
        base = ['--version-id', key, '--java', str(game_meta['java_version'])]
        print(inf.name, 'SHA-256', hashlib.sha256(inf.read_bytes()).hexdigest())
        print('Minecraft', mc, 'Fabric Loader', loader, 'Fabric API', api)
        run(game, *base, '--release', dist, message='SHA256SUMS')
        run(game, *base, '--mrpack', pack, message='SHA-512')
        run(game, *base, '--jar', inf, message='只读检查通过')
        select_loader(dict(name=loader_coord + ':sources'))
        run(game, *base, code=1, message='缺少或重复声明 Fabric Loader')
        select_loader(dict(name=loader_coord, rules=[{'action': 'disallow'}]))
        run(game, *base, code=1, message='缺少或重复声明 Fabric Loader')
        select_loader(dict(name=loader_coord, rules=[{'action': 'allow', 'features': {'custom': True}}]))
        run(game, *base, code=3, message='适用规则')
        select_loader(dict(name=loader_coord))
        run(game, '--version-id', mc, '--java', '21', code=1, message='缺少或重复声明 Fabric Loader')
        run(game, *base, '--minecraft', '1.21.10', code=1, message='游戏版本不符')
        run(game, '--minecraft', mc, '--loader', '0.19.0', '--java', '17', code=1, message='Loader 版本过低')
        copy = mods / 'another.jar'
        shutil.copyfile(inf, copy)
        run(game, *base, code=1, message='重复安装 INF')
        copy.write_bytes(b'broken')
        run(game, *base, code=1, message='损坏')
        copy.unlink()
        run(game, code=3, message='待确认')
    print('PASS temporary fixture removed')


if __name__ == '__main__':
    main()
