#!/usr/bin/env python3
"""Prepare a new, local INF instance. Never discover or update a launcher's profiles."""
import argparse
from contextlib import ExitStack
import hashlib
import io
import json
import os
from pathlib import Path
import re
import secrets
import sys
import zipfile

if __name__ == '__main__':
    sys.dont_write_bytecode = True
    sys.path.insert(0, str(Path(__file__).resolve().parent))
import inf_check as check
import inf_update as inf

MOD_VERSION = re.compile(inf.VERSION + r'(?:\+[0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*)?')


def local_path(value):
    path = Path(value).absolute()
    inf.require(value.strip() and '..' not in path.parts and path.anchor == '/',
                '请指定本地路径，不能使用 .. 或网络路径')
    inf.require(not {'.minecraft', 'mods', 'saves', 'inf-event', 'accounts'}.intersection(
        part.casefold() for part in path.parts), '请在游戏、账号和存档目录之外准备独立副本')
    return path


def check_mod_dependencies(mod, api, meta):
    # check_api has already bounded and verified these exact bytes and checked the runtime
    # constraints. Collect all client providers before resolving forward references.
    runtime = {'minecraft', 'fabricloader', 'java'}
    modules = [meta]
    with zipfile.ZipFile(io.BytesIO(api)) as z:
        for entry in meta['jars']:
            with zipfile.ZipFile(io.BytesIO(z.read(entry['file']))) as jar:
                nested = inf.metadata(jar, 'fabric.mod.json')
                if nested.get('environment') != 'server':
                    modules.append(nested)

    providers = {inf.MOD: mod.version}
    for module in modules:
        aliases = module.get('provides', [])
        version = module.get('version')
        inf.require(isinstance(aliases, list), 'Fabric API 提供的模组别名无效')
        inf.require(isinstance(version, str) and MOD_VERSION.fullmatch(version),
                    f'无法确认模组 {module.get("id")!r} 的版本')
        for key in [module.get('id'), *aliases]:
            inf.require(isinstance(key, str) and re.fullmatch('[a-z][a-z0-9_-]{1,63}', key), '模组 ID 或别名无效')
            inf.require(key not in runtime and key not in providers, f'模组 ID 或别名重复 {key!r}')
            providers[key] = version

    for module in modules:
        for key, rule in module.get('depends', {}).items():
            if key in runtime:
                continue
            source = module['id']
            inf.require(key in providers, f'{source} 缺少必需模组 {key!r}，请核对发行原件')
            actual = providers[key]
            # An explicit build suffix must match. Never guess at ranges, lists or other syntax.
            bound = rule
            if isinstance(rule, str) and '+' in rule:
                number, _, build = rule.partition('+')
                bound = number if build and build == actual.partition('+')[2] and number != '*' else None
            inf.require(check.satisfies(actual.partition('+')[0], bound, key) is True,
                        f'{source} 要求模组 {key} {rule!r}，现有 {actual}，无法确认兼容')


def inputs(release, api_path, expected, target):
    # Keep the inspected bytes. Never reopen an input to copy it after verification.
    with inf.directory(release) as fd:
        # macOS may resolve different spelling, case and Unicode forms to the same directory.
        if len(target.parts) > len(release.parts):
            ancestor = Path(*target.parts[:len(release.parts)])
            with inf.directory(ancestor) as candidate:
                inf.require(not os.path.samestat(os.fstat(candidate), os.fstat(fd)), '请将实例放在发行目录之外')
        mod, jar, index = inf.inspect_release(fd, expected)
    inf.require(index is not None, '需要同时提供列入 SHA256SUMS 的 INF JAR 和原版 .mrpack')
    check.check_client(mod, jar)
    pin = check.check_index(mod, index)
    inf.require(set(index['dependencies']) == {'minecraft', 'fabric-loader'}, '发行包含不支持的额外依赖')
    with zipfile.ZipFile(io.BytesIO(jar)) as z:
        meta = inf.metadata(z, 'fabric.mod.json')
        inf.require(not meta.get('jars') and not meta.get('provides')
                    and set(meta['depends']) == {'minecraft', 'java', 'fabricloader', 'fabric-api'},
                    'INF 含额外模组或依赖，请核对发行原件')
    with inf.directory(api_path.parent) as fd:
        api = inf.read(fd, api_path.name)
    inf.require(len(api) == pin['fileSize'] and hashlib.sha512(api).hexdigest() == pin['hashes']['sha512'],
                'Fabric API 大小或 SHA-512 不符，请使用原版整合包指定的本地文件')
    with zipfile.ZipFile(io.BytesIO(api)) as z:
        meta = inf.metadata(z, 'fabric.mod.json')
        inf.require(meta and meta.get('version') == mod.api[2:], f'请提供发行指定的 Fabric API {mod.api[2:]} 原件')
        inf.require(inf.MOD not in (meta.get('provides') or []), 'Fabric API 也声明提供 INF，请核对原件')
    # The read-only checker also verifies SHA-1, nested modules and Java/Loader requirements.
    report = check.Report()
    check.check_api(api, mod.api[2:], pin, [mod.loader[2:]], 21, report)
    inf.require(not report.errors and not report.unknowns, '无法确认 Fabric API 原件及其依赖，请核对上方提示')
    check_mod_dependencies(mod, api, meta)
    return mod, jar, api


def encode(data):
    return (json.dumps(data, ensure_ascii=False, indent=2) + '\n').encode()


def instance_files(mod, jar, api):
    # Derive every file name and version from the validated mod, never from user text or ZIP paths.
    mc, loader, fabric = inf.MC, mod.loader[2:], mod.api[2:]
    name = f'INF Network {mod.version} - MC {mc}'
    mods = {mod.name: jar, f'fabric-api-{fabric}.jar': api}
    components = [dict(uid='net.minecraft', version=mc, important=True),
                  dict(uid='net.fabricmc.intermediary', version=mc, dependencyOnly=True),
                  dict(uid='net.fabricmc.fabric-loader', version=loader, important=True)]
    index = dict(formatVersion=1, game='minecraft', versionId=mod.version, name=name,
                 summary=f'INF Network 增强整合包 / Fabric API {fabric} / Java 21+', files=[],
                 dependencies={'minecraft': mc, 'fabric-loader': loader})
    # Both mods are already local. No download directives or arbitrary release extras are forwarded.
    data = io.BytesIO()
    with zipfile.ZipFile(data, 'w') as pack:
        pack.writestr(zipfile.ZipInfo('modrinth.index.json'), encode(index))
        for filename, content in mods.items():
            pack.writestr(zipfile.ZipInfo('overrides/mods/' + filename), content)
    return {'instance.cfg': f'[General]\nInstanceType=OneSix\nname={name}\n'.encode(),
            'mmc-pack.json': encode(dict(formatVersion=1, components=components)),
            f'INF-Network-{mod.version}-local.mrpack': data.getvalue(),
            '.minecraft': {'mods': mods}}


def preview(parent, target, files):
    st = os.fstat(parent)
    print(f'新实例目录 {str(target)!r}')
    plan = [str(target), st.st_dev, st.st_ino]

    def describe(tree, prefix=''):
        for name, body in tree.items():
            path = prefix + name
            if isinstance(body, dict):
                describe(body, path + '/')
            else:
                plan.append((path, inf.sha(body)))
                print(f'  {path}  {len(body)} 字节  SHA-256 {plan[-1][1]}')

    describe(files)
    print('只准备实例和本地导入包。请在启动器选择 Java 21 或更高版本，首次启动可能需要下载游戏和加载器。')
    return inf.sha(encode(plan))[:16]


def same(parent, name, own):
    actual = inf.info(parent, name)
    return actual is not None and os.path.samestat(own, actual)


def open_directory(parent, name, handles):
    own = inf.info(parent, name)
    inf.require(own is not None, '临时目录已被移走')
    fd = os.open(name, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW, dir_fd=parent)
    handles.callback(os.close, fd)
    inf.require(os.path.samestat(own, os.fstat(fd)), '临时目录已变化')
    return fd


def populate(fd, files, handles):
    for name, body in files.items():
        if isinstance(body, dict):
            os.mkdir(name, 0o700, dir_fd=fd)
            child = open_directory(fd, name, handles)
            populate(child, body, handles)
        else:
            flags = os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW
            with os.fdopen(os.open(name, flags, 0o600, dir_fd=fd), 'wb') as stream:
                stream.write(body)
                stream.flush()
                os.fsync(stream.fileno())
    os.fsync(fd)


def verify(fd, files):
    inf.require(set(os.listdir(fd)) == set(files), '临时目录内容有变')
    for name, body in files.items():
        if isinstance(body, dict):
            child = os.open(name, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW, dir_fd=fd)
            try:
                verify(child, body)
            finally:
                os.close(child)
        else:
            inf.require(inf.read(fd, name, len(body)) == body, f'文件回读失败 {name!r}')


def publish(parent, target, files):
    inf.rename_api()
    tmp = '.inf-prepare-' + secrets.token_hex(16)
    staged_path = str(target.parent / tmp)
    renaming = committed = False
    os.mkdir(tmp, 0o700, dir_fd=parent)
    try:
        with ExitStack() as handles:
            root = open_directory(parent, tmp, handles)
            own = os.fstat(root)
            populate(root, files, handles)
            verify(root, files)
            with inf.directory(target.parent) as current:
                inf.require(os.path.samestat(os.fstat(current), os.fstat(parent)) and same(parent, tmp, own),
                            '目标父目录或临时目录已变化，请重新预览')
            renaming = True
            inf.atomic_rename(parent, tmp, target.name, exchange=False)
            committed = True
            os.fsync(parent)
            with inf.directory(target) as published:
                inf.require(os.path.samestat(own, os.fstat(published)), '目标身份变化')
                verify(published, files)
    except (KeyboardInterrupt, *check.BAD_INPUT) as exc:
        if renaming:
            # A signal can arrive after the rename but before Python records its return.
            try:
                at_target = same(parent, target.name, own)
                staged = same(parent, tmp, own)
            except (KeyboardInterrupt, *check.BAD_INPUT):
                at_target = staged = False
            if at_target or committed or not staged:
                state = '已发布' if at_target else '发布结果无法核实'
                raise inf.CommittedError(f'{state}，状态待确认。保留目标，勿重复执行。请用只读检查器核对。'
                                         f'原临时路径 {staged_path!r}。') from exc
        # There is no conditional unlink by inode. Even a private directory can be changed
        # by a process with the same user ID between a final stat and a path-based deletion.
        print(f'已保留临时现场，原路径 {staged_path!r}。请先核对目录和文件归属，勿直接导入或删除。',
              file=sys.stderr)
        raise


def main(argv=None):
    parser = argparse.ArgumentParser(description='离线预览并新建独立的 INF 实例和本地导入包。', allow_abbrev=False)
    parser.add_argument('--release', required=True, help='完整本地发行目录，含 SHA256SUMS、INF JAR 和 .mrpack')
    parser.add_argument('--fabric-api', required=True, help='与原版整合包完全一致的本地 Fabric API JAR')
    parser.add_argument('--target', required=True, help='尚不存在的新目录，父目录应已存在且独立于游戏和发行目录')
    parser.add_argument('--sha256', help='独立可信来源给出的 INF JAR SHA-256')
    parser.add_argument('--apply', metavar='预览码', help='核对预览后填写本次预览码，才会创建实例')
    args = parser.parse_args(argv)
    if args.sha256 is not None and not re.fullmatch(inf.DIGEST, args.sha256.lower()):
        parser.error('请提供 64 位 INF JAR SHA-256。')
    try:
        release, api_path, target = map(local_path, (args.release, args.fabric_api, args.target))
        inf.require(api_path.suffix.lower() == '.jar', '请指定本地 Fabric API JAR')
        inf.require(target.name and not target.name.startswith('.') and target.name.isprintable(), '请指定新的可见目录名')
        with inf.directory(target.parent) as parent:
            inf.require(inf.info(parent, target.name) is None, '目标已存在，拒绝覆盖。请选择新的目录名')
            mod, jar, api = inputs(release, api_path, args.sha256, target)
            print(f'INF {mod.version} · Minecraft {inf.MC} · Fabric Loader {mod.loader[2:]} · Fabric API {mod.api[2:]}')
            files = instance_files(mod, jar, api)
            token = preview(parent, target, files)
            if args.apply is None:
                print(f'仅预览，未写入。核对后在原命令末尾添加 --apply {token}')
                return 0
            inf.require(args.apply == token, '预览码与当前内容或目标不符，请重新预览')
            publish(parent, target, files)
        print('新实例已创建。可在启动器中将目录里的 -local.mrpack 导入为新实例。')
        return 0
    except KeyboardInterrupt:
        print('已中断，请先核对目标是否已发布。', file=sys.stderr)
        return 1
    except inf.CommittedError as exc:
        print(exc, file=sys.stderr)
        return 3
    except check.BAD_INPUT as exc:
        print(f'准备中止。请检查本地原件、路径和权限。{exc}', file=sys.stderr)
        return 1


if __name__ == '__main__':
    sys.exit(main())
