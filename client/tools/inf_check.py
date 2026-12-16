#!/usr/bin/env python3
"""Read-only checks of a named Fabric game directory and/or local INF release."""
import argparse
import hashlib
import io
import json
import os
from pathlib import Path
import re
import sys
from urllib.parse import urlsplit
import zipfile
import zlib

# Support `python3 -I -B` without importing code from the inspected instance.
if __name__ == '__main__':
    sys.dont_write_bytecode = True
    sys.path.insert(0, str(Path(__file__).resolve().parent))
import inf_update as inf


BAD_INPUT = (OSError, ValueError, RuntimeError, TypeError, EOFError, zipfile.BadZipFile, zlib.error)
MC = inf.MC
API = 'fabric-api'
API_VERSION = re.compile(r'(' + inf.VERSION + r')\+([0-9]+(?:\.[0-9]+){1,2})')


class Report:
    def __init__(self):
        self.errors = self.unknowns = 0

    def error(self, message):
        self.errors += 1
        print('[需处理]', message)

    def unknown(self, message):
        self.unknowns += 1
        print('[待确认]', message)

    def finish(self):
        if self.errors or self.unknowns:
            print(f'只读检查结束，{self.errors} 项需处理，{self.unknowns} 项待确认。未更改文件。')
            return 1 if self.errors else 3
        print('所选项目的只读检查通过。未启动游戏或更改文件。')
        return 0


def numbers(version):
    return tuple(map(int, version.split('.')))


def check_client(mod, data):
    # An intact entry point alone does not guarantee that a repacked mod contains its mixins.
    with zipfile.ZipFile(io.BytesIO(data)) as z:
        meta = inf.metadata(z, 'fabric.mod.json')
        config = inf.metadata(z, 'inf-client.mixins.json')
        inf.require(type(meta.get('schemaVersion')) is int and meta.get('mixins') == ['inf-client.mixins.json'] and config
                    and config.get('package') == 'net.infnetwork.snowball.craftov.client.mixin'
                    and config.get('required') is True and isinstance(config.get('client'), list),
                    'INF 缺少有效的客户端 Mixin 配置')
        # The first INF release predates the connection mixin added in 1.1.0.
        required = {'GameRendererMixin'}
        if inf.version(mod) >= (1, 1, 0):
            required.add('ConnectionMixin')
        if inf.version(mod) >= (1, 5, 2):
            required.add('ChatComponentAccessor')
        if inf.version(mod) >= (1, 9, 0):
            required.update(('CratePacketsMixin', 'CrateScreenMixin'))
            for suffix in ('', '$Window', '$Mark', '$Fill'):
                path = f'net/infnetwork/snowball/craftov/client/CrateReveal{suffix}.class'
                inf.require(path in z.namelist() and z.read(path).startswith(b'\xca\xfe\xba\xbe'),
                            'INF 缺少有效的搜箱高亮组件')
        if inf.version(mod) >= (1, 9, 4):
            required.update(('HandRendererMixin', 'HandLayers', 'HandTransform'))
            for name in ('FocusMotion', 'HandPresentation', 'InfPayloads$FocusOffer', 'InfPayloads$FocusEnd'):
                source = f'net/infnetwork/snowball/craftov/client/{name}.class'
                inf.require(source in z.namelist() and z.read(source).startswith(b'\xca\xfe\xba\xbe'),
                            'INF 缺少有效的第一人称显示组件')
        if inf.version(mod) >= (1, 9, 5):
            for name in ('client/InfPayloads$ConditionCaps', 'core/hud/HudFrame$Condition'):
                source = f'net/infnetwork/snowball/craftov/{name}.class'
                inf.require(source in z.namelist() and z.read(source).startswith(b'\xca\xfe\xba\xbe'),
                            'INF 缺少有效的护具与伤势显示组件')
        if inf.version(mod) >= (1, 9, 6):
            for name in ('client/InfPayloads$HandCaps', 'client/InfPayloads$HandDisplay', 'core/hud/HandFrame'):
                source = f'net/infnetwork/snowball/craftov/{name}.class'
                inf.require(source in z.namelist() and z.read(source).startswith(b'\xca\xfe\xba\xbe'),
                            'INF 缺少有效的手持状态显示组件')
        if inf.version(mod) >= (1, 9, 7):
            for name in ('client/HudNotices', 'client/HudNotices$Row', 'client/InfPayloads$NoticeCaps',
                         'client/InfPayloads$NoticeDisplay', 'core/hud/NoticeFrame'):
                source = f'net/infnetwork/snowball/craftov/{name}.class'
                inf.require(source in z.namelist() and z.read(source).startswith(b'\xca\xfe\xba\xbe'),
                            'INF 缺少有效的动态消息组件')
        entries = config['client']
        inf.require(all(isinstance(e, str) and re.fullmatch('[A-Za-z0-9_$]+', e) for e in entries)
                    and len(set(entries)) == len(entries) and required.issubset(entries),
                    'INF 客户端 Mixin 声明有缺失、重复或无效条目')
        for entry in entries:
            path = config['package'].replace('.', '/') + '/' + entry + '.class'
            inf.require(path in z.namelist() and z.read(path).startswith(b'\xca\xfe\xba\xbe'), 'INF 缺少 Mixin 类')
    return mod


def download_url(url):
    # Validate the structure locally. Never resolve the host or open the URL.
    if (not isinstance(url, str) or not url.isascii() or not url.isprintable()
            or re.search(r'[\s\\]|%(?![a-fA-F0-9]{2})', url)):
        return False
    try:
        link = urlsplit(url)
        if (link.scheme != 'https' or not link.hostname or link.username is not None
                or link.netloc.endswith(':') or link.port == 0 or not link.path.strip('/')):
            return False
        return all(re.fullmatch(r'[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?', label)
                   for label in link.hostname.split('.'))
    except ValueError:
        return False


def check_index(mod, index):
    entries = index.get('files')
    inf.require(type(index.get('formatVersion')) is int and index['formatVersion'] == 1, '整合包格式版本必须为整数 1')
    inf.require(isinstance(entries, list) and len(entries) == 1
                and isinstance(entries[0], dict), '整合包应声明一个 Fabric API 文件')
    api = entries[0]
    hashes = api.get('hashes')
    inf.require(api.get('path') == f'mods/fabric-api-{mod.api[2:]}.jar'
                and isinstance(hashes, dict) and isinstance(hashes.get('sha1'), str)
                and isinstance(hashes.get('sha512'), str) and re.fullmatch('[0-9a-f]{40}', hashes['sha1'])
                and re.fullmatch('[0-9a-f]{128}', hashes['sha512'])
                and type(api.get('fileSize')) is int and 0 < api['fileSize'] <= inf.JAR_LIMIT,
                '整合包声明的 Fabric API 版本、大小或摘要无效')
    links = api.get('downloads')
    inf.require(isinstance(links, list) and links and all(download_url(url) for url in links)
                and isinstance(api.get('env'), dict) and api['env'].get('client') == 'required',
                '整合包缺少 Fabric API 客户端依赖声明或下载地址')
    return api


def reference(args):
    if args.release is not None:
        with inf.directory(args.release) as fd:
            mod, data, index = inf.inspect_release(fd, args.sha256)
    else:
        path = Path(args.jar if args.jar is not None else args.mrpack)
        inf.require(path.suffix.lower() == ('.jar' if args.jar is not None else '.mrpack'), '请指定对应的本地文件')
        with inf.directory(path.parent) as fd:
            data = inf.read(fd, path.name)
        if args.jar is not None:
            mod, index = inf.inspect_inf(path.name, data), None
        else:
            mod, data, index = inf.inspect_pack(data)
        if args.sha256:
            inf.require(mod.digest == args.sha256.lower(), 'INF JAR 与指定的可信摘要不符')
    check_client(mod, data)
    api = check_index(mod, index) if index is not None else None
    inf.describe(mod)
    if args.release is not None:
        print('[通过] 发行目录的 INF 文件与 SHA256SUMS 一致。')
    elif not args.sha256:
        print('[提示] 单文件仅检查结构和内容。可另用 --sha256 指定可信的 INF JAR 摘要。')
    if api:
        print('[通过] 整合包索引、内嵌 INF 和 Fabric API 声明一致。')
    return mod, api


def read_json(fd, name):
    # No recursive launcher discovery. In particular never use account or profile databases.
    value = json.loads(inf.read(fd, name, inf.META_LIMIT).decode('utf-8-sig'), object_pairs_hook=inf.unique)
    inf.require(isinstance(value, dict), '版本描述格式错误')
    return value


def library_applies(lib):
    """Last matching launcher rule wins. An unresolved condition can leave either outcome."""
    if 'rules' not in lib:
        return True
    rules = lib['rules']
    if not isinstance(rules, list) or not rules:
        return None
    host = {'darwin': 'osx', 'linux': 'linux', 'win32': 'windows'}.get(sys.platform)
    active = False
    for rule in rules:
        if not isinstance(rule, dict) or rule.get('action') not in ('allow', 'disallow'):
            return None
        # Do not evaluate arbitrary version/arch regexes or assume launcher feature flags.
        platform = rule.get('os', {})
        if not isinstance(platform, dict):
            return None
        if 'name' in platform:
            if host is None or platform['name'] not in ('windows', 'osx', 'linux'):
                return None
            if platform['name'] != host:
                continue
        allow = rule['action'] == 'allow'
        if rule.keys() - {'action', 'os'} or platform.keys() - {'name'}:
            if active != allow:
                active = None
        else:
            active = allow
    return active


def runtime_libraries(libs, record, report):
    loaders = 0
    possible_loader = False
    for lib in libs:
        coord = lib.get('name') if isinstance(lib, dict) else None
        if not isinstance(coord, str):
            continue
        fields = coord.split(':')
        if len(fields) < 2 or fields[0] != 'net.fabricmc' or fields[1] not in ('intermediary', 'fabric-loader'):
            continue
        is_loader = fields[1] == 'fabric-loader'
        if len(fields) == 4 and fields[3] in ('sources', 'javadoc'):
            continue
        applies = library_applies(lib)
        if applies is False:
            continue
        if applies is None or len(fields) != 3 or not re.fullmatch(inf.VERSION, fields[2]):
            label = 'Fabric Loader' if is_loader else 'Minecraft intermediary'
            report.unknown(f'无法确定 {label} 的运行库分类、版本或适用规则，请核对启动器实际加载的库。')
            possible_loader |= is_loader
            continue
        if is_loader:
            loaders += 1
        record('Fabric Loader' if is_loader else 'Minecraft', fields[2])
    if loaders > 1 or (not loaders and not possible_loader):
        report.error('指定版本缺少或重复声明 Fabric Loader，请选择正确的 Fabric 客户端版本。')


def launcher(args, report):
    game = Path(args.instance)
    versions = {'Minecraft': [], 'Fabric Loader': []}

    def record(label, value):
        inf.require(isinstance(value, str) and re.fullmatch(r'[0-9][0-9A-Za-z._+-]{0,63}', value), '版本值无效')
        versions[label].append(value)

    with inf.directory(args.instance) as fd:
        if inf.info(fd, 'mmc-pack.json') is not None:
            try:
                parts = read_json(fd, 'mmc-pack.json').get('components')
                inf.require(isinstance(parts, list), '组件清单无效')
                for uid, label in [('net.minecraft', 'Minecraft'), ('net.fabricmc.fabric-loader', 'Fabric Loader')]:
                    records = [part for part in parts if isinstance(part, dict) and part.get('uid') == uid]
                    if len(records) != 1:
                        report.error(f'mmc-pack.json 缺少或重复声明 {label}，请在实例组件页检查版本。')
                    else:
                        record(label, records[0].get('version'))
            except BAD_INPUT:
                report.error('无法核对 mmc-pack.json，请在启动器中检查该实例的组件清单。')
            candidates = []
            for child in ('', '.minecraft', 'minecraft'):
                if child and inf.info(fd, child) is None:
                    continue
                with inf.directory(game / child) as sub:
                    if inf.info(sub, 'mods') is not None:
                        candidates.append(game / child)
            inf.require(len(candidates) == 1, '未能唯一确定 mods 目录，请直接指定包含 mods 的游戏目录')
            game = candidates[0]
    if args.version_id is not None:
        key = args.version_id
        try:
            with inf.directory(game / 'versions' / key) as fd:
                spec = read_json(fd, key + '.json')
            inf.require(spec.get('id') == key, '版本编号与目录不一致')
            if 'inheritsFrom' in spec:
                record('Minecraft', spec['inheritsFrom'])
            elif re.fullmatch(r'[0-9]+(?:\.[0-9]+){1,2}', key):
                record('Minecraft', key)
            libs = spec.get('libraries')
            inf.require(isinstance(libs, list), '版本库清单无效')
            runtime_libraries(libs, record, report)
            if spec.get('mainClass') not in ('net.fabricmc.loader.impl.launch.knot.KnotClient',
                                             'net.fabricmc.loader.launch.knot.KnotClient'):
                report.unknown('未识别到标准 Fabric 客户端入口，请核对启动器的实例类型。')
        except BAD_INPUT:
            report.error('指定的版本 JSON 缺失、损坏或编号不符，请核对 --version-id 和游戏目录。')
    for label, supplied in [('Minecraft', args.minecraft), ('Fabric Loader', args.loader)]:
        if supplied is not None:
            record(label, supplied)
        values = set(versions[label])
        if len(values) > 1:
            report.error(f'{label} 版本冲突（{", ".join(sorted(values))}），请确认启动器实际选择的版本。')
        elif values:
            source = '手动指定' if supplied is not None and len(versions[label]) == 1 else '实例描述'
            print(f'[{source}] {label} {versions[label][0]}')
    return game, versions


def scan_mods(fd, report):
    found = {inf.MOD: [], API: []}
    for name in sorted(os.listdir(fd)):
        if re.fullmatch(r'\.inf-update-[0-9a-f]{32}\.swap', name):
            report.error('检测到尚未确认的 INF 交换文件，请先按离线更新工具的恢复说明核对原件。')
        if name.startswith('.'):
            continue
        if name.lower().endswith('.mrpack'):
            report.error(f'{name!r} 是整合包，请用启动器导入。已有 Fabric 实例请使用独立 JAR。')
        if not name.lower().endswith('.jar'):
            continue
        try:
            with inf.regular(fd, name) as file, zipfile.ZipFile(file) as z:
                meta = inf.metadata(z, 'fabric.mod.json')
                if meta is None:
                    if name.lower().startswith(('inf-client', 'fabric-api')):
                        report.error(f'{name!r} 缺少 Fabric 描述，请核对下载文件。')
                    continue
                key = meta.get('id')
                if key in found:
                    found[key].append(name)
                elif key == 'fabricloader':
                    report.error(f'{name!r} 是加载器，请从启动器选择 Fabric Loader，勿放进 mods。')
                if key != inf.MOD and inf.MOD in (meta.get('provides') or []):
                    report.error(f'{name!r} 也声明提供 inf_client，请核对重复安装。')
        except BAD_INPUT:
            report.error(f'无法安全检查 {name!r}，请核对 JAR 是否损坏、为链接或元数据无效。')
    for key, label in [(inf.MOD, 'INF'), (API, 'Fabric API')]:
        if not found[key]:
            report.error(f'缺少 {label}，请将适配 {MC} 的客户端 JAR 放入该实例的 mods 目录。')
        elif len(found[key]) > 1:
            report.error(f'重复安装 {label}，请核对并只保留一份有效版本。候选文件 {", ".join(map(repr, found[key]))}')
    return found


def satisfies(actual, rule, dependency):
    """Compare a stable instance version to one simple Fabric constraint, or return unknown."""
    if rule == '*':
        return True
    if not isinstance(rule, str):
        return None
    if dependency == 'minecraft' and rule == '>=1.21.11- <1.21.12-':
        return actual == MC
    # Only a Java major is known. Minecraft modules also use pre-release lower bounds.
    if dependency == 'java':
        pattern = r'([0-9]{1,3})'
    elif dependency == 'minecraft':
        pattern = r'([0-9]{1,9}(?:\.[0-9]{1,9}){1,2})(?:-(?:alpha|beta|rc)?(?:\.[A-Za-z0-9]+)*)?'
    else:
        pattern = '(' + inf.VERSION + ')'
    match = re.fullmatch(r'(>=|<=|=|>|<)? *' + pattern, rule.strip())
    if not match:
        return None
    operator, bound = match.groups()
    # Release 1.21.11 is above its own beta and the open pre-release floor 1.21.11-.
    left, right = numbers(actual), numbers(bound)
    if len(right) < len(left):
        right += (0,) * (len(left) - len(right))
    order = (left > right) - (left < right)
    if order == 0 and '-' in rule:
        order = 1
    return {'=': order == 0, '>=': order >= 0, '>': order > 0,
            '<=': order <= 0, '<': order < 0}[operator or '=']


def api_requirements(deps, loaders, java, report, source='Fabric API'):
    inf.require(isinstance(deps, dict), 'Fabric API 依赖格式错误')
    # Missing versions are already reported at instance level. Do not infer them from the jar.
    versions = [('minecraft', 'Minecraft', [MC]),
                ('fabricloader', 'Fabric Loader', [v for v in loaders if re.fullmatch(inf.VERSION, v)]),
                ('java', 'Java', [str(java)] if java is not None else [])]
    for dependency, label, values in versions:
        if dependency not in deps or not values:
            continue
        rule = deps[dependency]
        results = [satisfies(value, rule, dependency) for value in values]
        if False in results:
            if dependency == 'minecraft':
                report.error(f'{source} 内部声明的游戏版本不符，请换成 {MC} 版。')
            else:
                report.error(f'{source} 要求 {label} {rule.strip()}，请核对启动器中的版本或选择兼容的 API。')
        elif None in results:
            report.unknown(f'请核对 {source} 额外要求的 {label} 版本范围。')


def check_api(data, minimum, pinned, loaders, java, report):
    with zipfile.ZipFile(io.BytesIO(data)) as z:
        inf.check_archive(z)
        meta = inf.metadata(z, 'fabric.mod.json')
        inf.require(meta and meta.get('id') == API and meta.get('environment', '*') in ('client', '*'), 'API 文件不匹配')
        declared = meta.get('jars')
        inf.require(isinstance(declared, list) and 0 < len(declared) <= 256, 'API 内嵌模块清单无效')
        names = set(z.namelist())
        # Bound the aggregate expansion as well as the individual nested archives.
        remaining = 2 * inf.JAR_LIMIT
        for number, part in enumerate(declared, 1):
            path = part.get('file') if isinstance(part, dict) else None
            inf.require(path in names and path.endswith('.jar'), 'API 内嵌文件缺失或重复')
            names.remove(path)
            with zipfile.ZipFile(io.BytesIO(z.read(path))) as nested:
                remaining -= sum(i.file_size for i in nested.infolist())
                inf.require(remaining >= 0, 'API 内嵌模块过大')
                inf.check_archive(nested)
                module = inf.metadata(nested, 'fabric.mod.json')
                inf.require(module, 'API 内嵌模块缺少描述文件')
                if module.get('environment') == 'server':
                    continue
                source = f'Fabric API 内嵌模块 #{number}'
                if module.get('environment', '*') not in ('client', '*') or module.get('jars'):
                    report.unknown(f'{source} 的加载环境或更深层依赖无法确认，请手动核对。')
                if module.get('id') == inf.MOD or inf.MOD in (module.get('provides') or []):
                    report.error(f'{source} 也声明提供 inf_client，请核对重复安装。')
                api_requirements(module.get('depends', {}), loaders, java, report, source)
        api_requirements(meta.get('depends', {}), loaders, java, report)
        actual = meta.get('version')
        match = API_VERSION.fullmatch(actual) if isinstance(actual, str) else None
        if not match:
            if isinstance(actual, str) and re.fullmatch(inf.VERSION, actual) and numbers(actual) < numbers(minimum.split('+')[0]):
                report.error(f'Fabric API 版本过低，请使用 {minimum} 或同游戏的更新版。')
                return
            report.unknown(f'无法识别 Fabric API 的游戏版本，请核对是否为 {minimum} 或同游戏的更新版。')
            return
        print(f'[实例] Fabric API {actual}')
        if match[2] != MC or numbers(match[1]) < numbers(minimum.split('+')[0]):
            report.error(f'Fabric API 版本过低或游戏版本不符，请使用 {minimum} 或同游戏的更新版。')
        elif pinned and actual == minimum:
            if (len(data) != pinned['fileSize'] or hashlib.sha512(data).hexdigest() != pinned['hashes']['sha512']
                    or hashlib.sha1(data).hexdigest() != pinned['hashes']['sha1']):
                report.error('Fabric API 与整合包清单的摘要或大小不符，请重新核对同版本原件。')
            else:
                print('[通过] Fabric API 大小、SHA-1 和 SHA-512 与整合包一致。')


def instance(args, expected, pinned, report):
    game, versions = launcher(args, report)
    if not versions['Minecraft']:
        report.unknown('无法确认 Minecraft 版本，请在启动器查看后传入 --minecraft，或指定 --version-id。')
    elif any(v != MC for v in versions['Minecraft']):
        report.error(f'游戏版本不符，请切换到 Minecraft Java {MC} 的 Fabric 实例。')
    if args.java is None:
        report.unknown('请核对启动器为此实例选择的 Java，使用 --java 指定实际主版本。')
    elif args.java < 21:
        report.error('Java 版本过低，请在此实例的启动设置中选择 Java 21 或更高版本。')
    else:
        print(f'[手动指定] Java {args.java}')
    with inf.directory(game / 'mods') as fd:
        found = scan_mods(fd, report)
        requirements = expected
        for name in found[inf.MOD]:
            try:
                data = inf.read(fd, name)
                mod = check_client(inf.inspect_inf(name, data), data)
                print(f'[实例] {name!r} 内含 INF {mod.version}，SHA-256 {mod.digest}')
                if expected and mod.digest != expected.digest:
                    report.error(f'{name!r} 与指定 INF {expected.version} 的内容不同，请核对版本和来源后再更新。')
                requirements = requirements or mod
            except BAD_INPUT:
                report.error(f'{name!r} 的 INF 包损坏、入口缺失或游戏版本不符，请用可信的 {MC} 发行件重新校验。')
        loader = requirements.loader[2:] if requirements else '0.20.1'
        api = requirements.api[2:] if requirements else '0.141.7+1.21.11'
        print(f'[要求] Fabric Loader >= {loader}，Fabric API >= {api}，Minecraft {MC}，Java >= 21。')
        if not versions['Fabric Loader']:
            report.unknown('无法确认 Fabric Loader 版本，请从启动器查看后传入 --loader。')
        elif any(not re.fullmatch(inf.VERSION, v) or numbers(v) < numbers(loader) for v in versions['Fabric Loader']):
            report.error(f'Fabric Loader 版本过低或格式不支持，请选择 {loader} 或更高稳定版。')
        for name in found[API]:
            try:
                check_api(inf.read(fd, name), api, pinned, versions['Fabric Loader'], args.java, report)
            except BAD_INPUT:
                report.error(f'{name!r} 的 Fabric API 损坏或不能用于客户端，请检查原件。')


def main(argv=None):
    parser = argparse.ArgumentParser(description='只读检查 INF 实例或本地发行文件，不启动游戏。', allow_abbrev=False)
    parser.add_argument('--instance', help='明确指定的游戏目录或 Prism / MultiMC 实例目录')
    parser.add_argument('--version-id', help='按 versions/<编号>/<编号>.json 核对选中的 Fabric 版本')
    parser.add_argument('--minecraft', help='启动器选择的游戏版本')
    parser.add_argument('--loader', help='启动器选择的 Fabric Loader 版本')
    parser.add_argument('--java', type=int, help='启动器选择的 Java 主版本')
    sources = parser.add_mutually_exclusive_group()
    sources.add_argument('--release', help='含 SHA256SUMS 的发行目录')
    sources.add_argument('--jar', help='本地 INF 客户端 JAR')
    sources.add_argument('--mrpack', help='本地 INF Modrinth 整合包')
    parser.add_argument('--sha256', help='可信的 INF JAR SHA-256，整合包时指内嵌 JAR')
    args = parser.parse_args(argv)
    source = any(x is not None for x in (args.jar, args.mrpack, args.release))
    if not args.instance and not source:
        parser.error('请指定 --instance 或一份本地发行文件。')
    if args.instance is not None and not args.instance.strip():
        parser.error('实例目录不能为空。')
    if any(v is not None and not re.fullmatch('[0-9][0-9A-Za-z._+-]{0,63}', v)
           for v in (args.minecraft, args.loader)):
        parser.error('请填写实际的 Minecraft 和 Fabric Loader 版本号。')
    if args.instance is None and any(v is not None for v in (args.minecraft, args.loader, args.java, args.version_id)):
        parser.error('实例版本参数需要同时指定 --instance。')
    if args.version_id is not None and not re.fullmatch('[A-Za-z0-9][A-Za-z0-9._+-]{0,127}', args.version_id):
        parser.error('版本编号必须是单个目录名。')
    if args.sha256 is not None and (not source or not re.fullmatch('[a-fA-F0-9]{64}', args.sha256)):
        parser.error('请提供发行文件和完整的 64 位 JAR SHA-256。')
    report = Report()
    mod = pinned = None
    if source:
        try:
            mod, pinned = reference(args)
        except BAD_INPUT as exc:
            reason = str(exc) if type(exc) is ValueError else '文件缺失、不可读、为链接或压缩包损坏'
            report.error(f'发行文件检查失败，{reason}。请重新核对同一次发行的原件。')
    if args.instance is not None:
        try:
            instance(args, mod, pinned, report)
        except BAD_INPUT:
            report.error('无法安全打开实例。请确认传入现有游戏目录，含唯一的 mods 目录，路径无链接或 ..。')
    return report.finish()


if __name__ == '__main__':
    sys.exit(main())
