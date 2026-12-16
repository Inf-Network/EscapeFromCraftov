#!/usr/bin/env python3
"""Assemble or verify a local release from a clean commit build and local map and resource exports."""
import argparse
from contextlib import contextmanager
import hashlib
import io
import json
import os
from pathlib import Path
import re
import stat
import subprocess
import tempfile
import zipfile
import zlib

import yaml

import pack
import release_chunks

ROOT = Path(__file__).resolve().parents[2]
MC = '1.21.11'
INF = '1.9.8'
CLIENT = f'inf-client-{MC}-{INF}'
BRIDGE = 'craftov-velocity.jar'
PAPER = 'craftov-paper-bridge.jar'
MAPS = ('proving', 'chiyuan', 'rustport', 'training')
INSTALL = 'platform/minestom/build/install/craftov'
ASSETS = 'build/minestom/pack/craftov.zip'
PRIVATE = re.compile(r'(^|/)(minestom-data|players|playerdata|profiles|plugins|logs|level\.dat|profile\.json|inf-event|'
                     r'roster|credentials|secrets?|forwarding|password|tokens?\.(?:yml|json|txt)|server\.properties|velocity\.toml)([./]|$)'
                     r'|\.(infkey|secret|key|pem|p12|jks|pfx|keystore|sqlite3?|db|log|lock|unsaved|env)$', re.I)


def require(ok, message):
    if not ok:
        raise ValueError(message)


def local(name):
    path = ROOT
    for part in Path(name).parts:
        require(part not in ('..', '/') and not os.path.isabs(part), f'非法来源 {name}')
        path /= part
        require(not path.is_symlink(), f'拒绝符号链接 {path}')
    return path


def read(name):
    path = local(name)
    require(path.is_file() and path.stat().st_size, f'文件缺失或为空 {path}')
    return path.read_bytes()


def tree(name):
    """Inventory first, before reading any unexpected user files."""
    root = local(name)
    files = set()

    def visit(directory):
        children = list(directory.iterdir())
        require(children, f'空目录 {directory}')
        for path in children:
            require(not path.is_symlink(), f'拒绝符号链接 {path}')
            if path.is_dir():
                visit(path)
            else:
                require(path.is_file(), f'不是普通文件 {path}')
                files.add(path.relative_to(root).as_posix())

    visit(root)
    return files


def exact(actual, expected, label):
    diff = set(actual) ^ set(expected)
    require(not diff, f'{label} 文件缺失或多余 {sorted(diff)[:5]}')


@contextmanager
def archive(data, label):
    with zipfile.ZipFile(io.BytesIO(data)) as z:
        seen, files = set(), set()
        for entry in z.infolist():
            name = entry.filename.removesuffix('/')
            require(name and name.casefold() not in seen and not PRIVATE.search(name)
                    and not any(c in name for c in ('\\', ':', '\r', '\n'))
                    and all(part and not part.startswith('.') for part in name.split('/'))
                    and stat.S_IFMT(entry.external_attr >> 16) in (0, stat.S_IFREG, stat.S_IFDIR),
                    f'{label} 包含异常路径、重复条目或私有数据 {name}')
            seen.add(name.casefold())
            if not entry.is_dir():
                files.add(name)
        require(files and z.testzip() is None, f'{label} 为空或损坏')
        yield z, files


def clients(build):
    jar, modpack = CLIENT + '.jar', CLIENT + '.mrpack'
    result = {jar: read(build / 'client/build/libs' / jar), modpack: read(build / 'client/build/distributions' / modpack),
              BRIDGE: read(build / 'platform/velocity/build/libs' / BRIDGE),
              PAPER: read(build / 'platform/paper-bridge/build/libs' / PAPER)}
    with archive(result[jar], jar) as (z, files):
        meta = json.loads(z.read('fabric.mod.json'))
        require(meta['id'] == 'inf_client' and meta['version'] == INF and meta['depends']['minecraft'] == MC
                and 'net/infnetwork/snowball/craftov/client/InfClient.class' in files, 'INF 模组版本或入口不匹配')
        items = yaml.safe_load(read(build / 'src/main/resources/items.yml'))['items']
        loot = [key for key, item in items.items() if item['category'] in ('VALUABLE', 'COLLECTIBLE')]
        require(len(loot) == 43, '请核对物资清单和本地模型协议版本')
        icons = ['ui/search_active', 'ui/search_hidden', 'ui/info_take_all', *loot]
        assets = {f'assets/craftov_enhancement/{directory}/{key}.{ext}' for key in icons
                  for directory, ext in (('items', 'json'), ('models/item', 'json'), ('textures/item', 'png'))}
        assets.update(f'assets/craftov_enhancement/{directory}/gui/{key}.{ext}'
                      for key in loot
                      for directory, ext in (('models/item', 'json'), ('textures/item', 'png')))
        assets.add('assets/craftov_enhancement/textures/item/ui/search_active.png.mcmeta')
        for path in assets:
            require(z.read(path) == read(build / 'client/src/main/resources' / path), f'增强物品与源文件不一致 {path}')
        exact((n for n in files if not n.endswith('.class')),
              assets | {'META-INF/MANIFEST.MF', 'LICENSE', 'fabric.mod.json', 'inf-client.mixins.json',
               'assets/inf_client/lang/zh_cn.json', 'assets/inf_client/lang/en_us.json'}, jar)
        for lang in ('zh_cn', 'en_us'):
            mapping = f'assets/inf_client/lang/{lang}.json'
            require(z.read(mapping) == read(build / 'client/src/main/resources' / mapping), '客户端按键名称不一致')
    with archive(result[modpack], modpack) as (z, files):
        embedded = 'overrides/mods/' + jar
        exact(files, {'modrinth.index.json', embedded}, modpack)
        index = json.loads(z.read('modrinth.index.json'))
        require(index['game'] == 'minecraft' and index['versionId'] == INF and index['dependencies']['minecraft'] == MC
                and index['dependencies']['fabric-loader'] and z.read(embedded) == result[jar], 'mrpack 和独立 JAR 不一致')
        # Compare the whole launcher index, including the pinned Fabric API download and hashes.
        source = read(build / 'client/src/pack/modrinth.index.json').decode()
        for line in read(build / 'client/gradle.properties').decode().splitlines():
            key, _, value = line.partition('=')
            source = source.replace('${' + key.removesuffix('_version') + '}', value)
        require(index == json.loads(source.replace('${version}', INF)), 'mrpack 索引与本次发行配置不一致')
    with archive(result[PAPER], PAPER) as (z, files):
        exact((n for n in files if not n.endswith('.class')), {'META-INF/MANIFEST.MF', 'plugin.yml'}, PAPER)
        meta = yaml.safe_load(z.read('plugin.yml'))
        require(meta['name'] == 'CraftovPaperBridge' and meta['main'].replace('.', '/') + '.class' in files
                and 'net/infnetwork/snowball/craftov/core/network/PublicCounts.class' in files
                and 'net/infnetwork/snowball/craftov/core/network/PublicQueues.class' in files, 'Paper 扩展入口错误')
    with archive(result[BRIDGE], BRIDGE) as (z, files):
        exact((n for n in files if not n.endswith('.class')), {'META-INF/MANIFEST.MF', 'velocity-plugin.json'}, BRIDGE)
        meta = json.loads(z.read('velocity-plugin.json'))
        require(meta['id'] == 'craftov-bridge' and meta['main'].replace('.', '/') + '.class' in files,
                'Velocity 适配器入口错误')
    return result


def backend(build):
    # Use the classpath emitted by Gradle to reject extra jars and incomplete installations.
    files = tree(build / INSTALL)
    scripts = {'bin/craftov', 'bin/craftov.bat'}
    result = {name: read(build / f'{INSTALL}/{name}') for name in scripts}
    for script, data in result.items():
        require(data == read(build / 'platform/minestom/build/scripts' / Path(script).name)
                and b'-Djava.awt.headless=true' in data, f'启动脚本已改动或缺少 headless {script}')
    line = next((s for s in result['bin/craftov'].decode().splitlines() if s.startswith('CLASSPATH=')), '')
    jars = {s.removeprefix('$APP_HOME/') for s in line.removeprefix('CLASSPATH=').split(':')}
    require(all(re.fullmatch(r'lib/[\w.+-]+\.jar', n) for n in jars), '无法读取 Gradle 运行时依赖')
    exact(files, jars | scripts, 'installDist')
    result.update({n: read(build / f'{INSTALL}/{n}') for n in jars})
    for project in ('core', 'storage', 'platform/minestom'):
        name = Path(project).name + '.jar'
        require(result['lib/' + name] == read(build / f'{project}/build/libs/{name}'), f'安装目录内的 {name} 已过期')
    for name in jars:
        with archive(result[name], name) as (z, entries):
            for entry in entries:
                if entry.endswith('.class') or entry.startswith('META-INF/'):
                    continue
                if name == 'lib/minestom.jar' and entry == 'hud/atlas.json':
                    require(z.read(entry) == read(build / 'platform/minestom/src/main/resources' / entry),
                            'HUD 图集与当前服务端不一致')
                elif name == 'lib/minestom.jar' and entry.startswith('content/'):
                    source = entry.removeprefix('content/')
                    require((source in ('config.yml', 'items.yml', 'loot.yml', 'skins.yml')
                             or re.fullmatch(r'ui/[\w-]+\.json', source))
                            and z.read(entry) == read(build / 'src/main/resources' / source), f'服务端资源异常 {entry}')
                elif name.startswith('lib/data-') and entry.endswith('.json'):
                    continue
                else:
                    require(name.startswith('lib/minestom-') and entry == 'yggdrasil_session_pubkey.der',
                            f'未知运行时资源 {name}/{entry}')
            if name == 'lib/minestom.jar':
                require('net/infnetwork/snowball/craftov/minestom/Server.class' in entries, '缺少服务端入口')
                require('hud/atlas.json' in entries, '服务端缺少 HUD 图集')
                require('content/ui/reward-panels.json' in entries, '服务端缺少奖励面板清单')
    return result


def worlds():
    base = 'build/world-content'
    names = tree(base)
    expected = {f'maps/{key}.yml' for key in MAPS}
    result, maps = {}, []
    for key in MAPS:
        name = f'maps/{key}.yml'
        raw = read(f'{base}/{name}')
        result['content/' + name] = raw
        data = yaml.safe_load(raw)
        require(isinstance(data, dict) and not re.search(
            rb'(?im)^\s*(?:[\w-]*[.\-_])?(?:password|token|secret|credentials|forwarding[-_]file|private[-_]key)\s*:',
            raw), f'地图含额外配置或凭据字段 {key}')
        require(data['id'] == key and data['template'] == 'craftov_tpl_' + key and data.get('enabled', True)
                and data['spawns'] and data['extracts'], f'地图配置无效 {key}')
        maps.append(data)
    for world in ['craftov_lobby'] + ['craftov_tpl_' + key for key in MAPS]:
        prefix = f'templates/{world}/region/'
        regions = {n for n in names if re.fullmatch(prefix + r'r\.-?\d+\.-?\d+\.mca', n)}
        require(regions, f'缺少地图区域 {world}')
        expected.update(regions)
    exact(names, expected, 'world-content')
    for name in names:
        if name.endswith('.mca'):
            data = read(f'{base}/{name}')
            require(len(data) >= 8192 and not len(data) % 4096 and any(data[:4096]), f'无效的区域文件 {name}')
            result['content/' + name] = data
    release_chunks.validate(result, maps)
    return result


def resources():
    data = read(ASSETS)
    require(hashlib.sha1(data).hexdigest() == read(ASSETS + '.sha1').decode().strip().lower(), '资源包 SHA-1 不符')
    with archive(data, ASSETS) as (z, files):
        pack.validate(z)
        require(pack.has_reward_panels(z), '资源包不匹配当前奖励面板')
        require('assets/minecraft/shaders/core/rendertype_lines.fsh' not in files, '请先用 pack.py 导出版本兼容包')
        overlays = {e['directory'] for e in json.loads(z.read('pack.mcmeta'))['overlays']['entries']}
        for name in files - {'pack.mcmeta', 'pack.png'}:
            base, _, rest = name.partition('/')
            require((base == 'assets' or base in overlays and rest.startswith('assets/'))
                    and (name.endswith(('.json', '.png', '.ogg', '.mcmeta', '.fsh', '.vsh', '.ttf', '.glsl'))
                         or name == 'assets/craftov/font/text.license.txt'), f'非资源文件 {name}')
    return data


def server_files(build, revision, content):
    files = backend(build)
    files.update(content)
    files['REVISION'] = (revision + '\n').encode('ascii')
    files['LICENSE'] = read(build / 'LICENSE')
    for name in ('local.sh', 'local.bat', '本地试运行.txt'):
        data = read(build / 'tools/minestom/release' / name)
        data = data.replace(b'\r\n', b'\n')
        if name.endswith('.bat'):
            data = data.replace(b'\n', b'\r\n')
        files[name] = data
    return {'craftov/' + name: data for name, data in files.items()}


def server_zip(files):
    output = io.BytesIO()
    with zipfile.ZipFile(output, 'w') as z:
        for name, data in sorted(files.items()):
            info = zipfile.ZipInfo(name)
            info.create_system = 3
            mode = 0o755 if name in ('craftov/local.sh', 'craftov/bin/craftov') else 0o644
            info.external_attr = (stat.S_IFREG | mode) << 16
            z.writestr(info, data, compress_type=zipfile.ZIP_DEFLATED, compresslevel=4)
    return output.getvalue()


def sums(files):
    return ''.join(f'{hashlib.sha256(data).hexdigest()}  {name}\n' for name, data in sorted(files.items())).encode()


def verify(out, artifacts, server, contents):
    exact(tree(out), {*artifacts, server, 'SHA256SUMS'}, '发行目录')
    files = {name: read(out / name) for name in (*artifacts, server)}
    require(read(out / 'SHA256SUMS') == sums(files), 'SHA256SUMS 校验失败')
    for name, data in artifacts.items():
        require(files[name] == data, f'发行文件不匹配 {name}')
    with archive(files[server], server) as (z, names):
        exact(names, contents, server)
        for name, data in contents.items():
            require(z.read(name) == data, f'服务端压缩内容不匹配 {name}')


def publish(out, artifacts, server, contents):
    target = local(out)
    require(not target.exists(), f'拒绝覆盖已有目录 {out}')
    target.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=target.parent) as tmp:
        stage = Path(tmp)
        files = {**artifacts, server: server_zip(contents)}
        for name, data in files.items():
            (stage / name).write_bytes(data)
        (stage / 'SHA256SUMS').write_bytes(sums(files))
        verify(stage.relative_to(ROOT), artifacts, server, contents)
        # Reserve the final directory exclusively. Never merge into an existing release.
        target.mkdir()
        published = []
        try:
            for name in (*files, 'SHA256SUMS'):
                os.link(stage / name, target / name)
                published.append(name)
        except OSError:
            for name in published:
                (target / name).unlink()
            target.rmdir()
            raise


def git(*args):
    return subprocess.check_output(['git', *args], cwd=ROOT, text=True).strip()


def clean_revision():
    require(not git('status', '--porcelain', '--untracked-files=normal'), '工作树有未提交改动，拒绝发行')
    return git('rev-parse', 'HEAD')


@contextmanager
def fresh_build(revision):
    # Neither Gradle invocation can see an installation or class files from an earlier checkout.
    with tempfile.TemporaryDirectory(prefix='release-', dir=local('build')) as directory:
        source = Path(directory) / 'source'
        snapshot = Path(directory) / 'source.zip'
        git('archive', '--format=zip', '--output=' + str(snapshot), revision, '--',
            'gradle', 'gradlew', 'gradle.properties', 'settings.gradle.kts', 'build.gradle.kts',
            'core', 'storage', 'platform', 'client', 'LICENSE', 'tools/minestom/release',
            'src/main/resources/ui', 'src/main/resources/*.yml')
        with zipfile.ZipFile(snapshot) as archive_file:
            archive_file.extractall(source)
        for tasks in [(':platform:minestom:installDist', ':platform:velocity:jar', ':platform:paper-bridge:jar'),
                      ('-p', 'client', 'assemble')]:
            subprocess.run(['sh', 'gradlew', '--no-build-cache', *tasks], cwd=source, check=True)
        yield source.relative_to(ROOT)


def release(check):
    revision = clean_revision()
    short = git('rev-parse', '--short=9', revision)
    out = Path('build/distributions') / f'craftov-{short}'
    server = f'Craftov-server-{MC}-{short}.zip'
    if check:
        require(local(out).is_dir(), f'发行目录不存在 {out}')
    else:
        require(not local(out).exists(), f'拒绝覆盖已有目录 {out}')
    content = worlds()
    content['craftov.zip'] = resources()
    with fresh_build(revision) as build:
        atlas = json.loads(read(build / 'platform/minestom/src/main/resources/hud/atlas.json'))
        require(atlas.get('sha1') == hashlib.sha1(content['craftov.zip']).hexdigest(),
                'HUD 图集与发行资源包不匹配，请运行 tools/minestom/hud_atlas.py 后重新构建')
        artifacts = clients(build)
        contents = server_files(build, revision, content)
    require(clean_revision() == revision, '构建期间提交已变更，请重新执行')
    (verify if check else publish)(out, artifacts, server, contents)
    print('发行校验通过', ROOT / out)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--check', action='store_true', help='独立重建并核对当前提交的发行目录，不修改发行文件')
    args = parser.parse_args()
    try:
        release(args.check)
    except (OSError, ValueError, KeyError, TypeError, yaml.YAMLError, zipfile.BadZipFile,
            subprocess.CalledProcessError, zlib.error) as exc:
        parser.error(str(exc))


if __name__ == '__main__':
    main()
