#!/usr/bin/env python3
"""Preview, install or roll back the local INF mod without launching Minecraft."""
import argparse
from contextlib import contextmanager
from dataclasses import dataclass
import hashlib
import io
import json
import os
from pathlib import Path
import re
import secrets
import stat
import sys
import zipfile
import zlib

MC = '1.21.11'
MOD = 'inf_client'
ENTRY = 'net.infnetwork.snowball.craftov.client.InfClient'
CLASS = ENTRY.replace('.', '/') + '.class'
VERSION = r'(?:0|[1-9][0-9]{0,8})(?:\.(?:0|[1-9][0-9]{0,8})){2}'
INF_JAR = re.compile(r'inf-client-1\.21\.11-(' + VERSION + r')\.jar')
DIGEST = r'[0-9a-f]{64}'
JAR_LIMIT = 32 * 1024 * 1024
META_LIMIT = 1024 * 1024


def require(ok, message):
    if not ok:
        raise ValueError(message)


def sha(data):
    return hashlib.sha256(data).hexdigest()


@contextmanager
def directory(path):
    """Anchor all access at real directories, including each parent of a relative path."""
    require(os.name == 'posix' and os.listdir in os.supports_fd, '需要支持目录文件描述符的 macOS 或 Linux')
    require(path and '..' not in Path(path).parts, '请指定明确目录，路径不能包含 ..')
    absolute = Path(path).absolute()
    flags = os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW
    fd = os.open(absolute.anchor, flags)
    try:
        for part in absolute.parts[1:]:
            child = os.open(part, flags, dir_fd=fd)
            os.close(fd)
            fd = child
        yield fd
    finally:
        os.close(fd)


def info(fd, name):
    try:
        return os.stat(name, dir_fd=fd, follow_symlinks=False)
    except FileNotFoundError:
        return None


@contextmanager
def regular(fd, name):
    require(name and '/' not in name and name not in ('.', '..'), '文件名无效')
    before = info(fd, name)
    require(before and stat.S_ISREG(before.st_mode) and before.st_nlink == 1,
            f'缺失、链接或非常规文件 {name!r}')
    with os.fdopen(os.open(name, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK, dir_fd=fd), 'rb') as f:
        current = os.fstat(f.fileno())
        require(os.path.samestat(before, current) and current.st_nlink == 1, '文件已变化，请重新预览')
        yield f


def read(fd, name, limit=JAR_LIMIT):
    with regular(fd, name) as f:
        data = f.read(limit + 1)
        require(0 < len(data) <= limit, f'文件为空或过大 {name!r}')
        return data


def unique(pairs):
    result = {}
    for key, value in pairs:
        require(key not in result, 'JSON 包含重复字段')
        result[key] = value
    return result


def metadata(archive, name):
    entries = [i for i in archive.infolist() if i.filename.casefold() == name]
    if not entries:
        return None
    require(len(entries) == 1 and entries[0].filename == name and entries[0].file_size <= META_LIMIT,
            f'{name} 重复、大小写错误或过大')
    parsed = json.loads(archive.read(entries[0]).decode('utf-8-sig'), object_pairs_hook=unique)
    require(isinstance(parsed, dict), f'{name} 格式不正确')
    return parsed


def check_archive(z):
    # No extraction. Reject ambiguous names and limit the work done by CRC verification.
    seen = set()
    total = 0
    for item in z.infolist():
        name = item.filename.rstrip('/')
        total += item.file_size
        require(item.orig_filename == item.filename and name.casefold() not in seen
                and not any(part in ('', '.', '..') for part in name.split('/'))
                and not any(c in name for c in '\\:\r\n')
                and stat.S_IFMT(item.external_attr >> 16) in (0, stat.S_IFDIR, stat.S_IFREG)
                and item.compress_type in (zipfile.ZIP_STORED, zipfile.ZIP_DEFLATED)
                and not item.flag_bits & 1 and total <= 2 * JAR_LIMIT and len(seen) < 4096,
                'INF 压缩包有重复或异常条目，或解压后过大')
        seen.add(name.casefold())
    require(z.testzip() is None, 'INF 压缩包损坏')


@dataclass(frozen=True)
class Mod:
    name: str
    version: str
    digest: str
    loader: str
    api: str


def inspect_inf(name, data):
    with zipfile.ZipFile(io.BytesIO(data)) as z:
        check_archive(z)
        meta = metadata(z, 'fabric.mod.json')
        require(meta and meta.get('id') == MOD and meta.get('environment') == 'client'
                and meta.get('schemaVersion') == 1, '不是有效的 INF 客户端模组')
        version = meta.get('version')
        require(isinstance(version, str) and re.fullmatch(VERSION, version), '无法比较 INF 版本')
        deps = meta.get('depends')
        require(isinstance(deps, dict) and deps.get('minecraft') == MC, 'INF 不适用于 Minecraft 1.21.11')
        require(deps.get('java') == '>=21' and re.fullmatch('>=' + VERSION, str(deps.get('fabricloader')))
                and re.fullmatch('>=' + VERSION + r'\+1\.21\.11', str(deps.get('fabric-api'))),
                'INF 的 Java、Fabric Loader 或 Fabric API 依赖不符合当前发行格式')
        points = meta.get('entrypoints')
        require(isinstance(points, dict) and points.get('client') == [ENTRY] and CLASS in z.namelist()
                and z.read(CLASS).startswith(b'\xca\xfe\xba\xbe'), 'INF 客户端入口缺失或不正确')
        return Mod(name, version, sha(data), deps['fabricloader'], deps['fabric-api'])


def inspect_pack(packed):
    """Return the exact embedded release and index. Never resolve paths from an archive on disk."""
    with zipfile.ZipFile(io.BytesIO(packed)) as z:
        check_archive(z)
        index = metadata(z, 'modrinth.index.json')
        deps = index.get('dependencies') if index else None
        require(isinstance(deps, dict) and deps.get('minecraft') == MC and index.get('game') == 'minecraft',
                '整合包必须适用于 Minecraft 1.21.11')
        version = index.get('versionId')
        require(isinstance(version, str) and re.fullmatch(VERSION, version), '整合包版本不正确')
        name = f'inf-client-{MC}-{version}.jar'
        embedded = 'overrides/mods/' + name
        require({i.filename for i in z.infolist() if not i.is_dir()} == {'modrinth.index.json', embedded},
                '整合包内嵌 INF JAR 缺失、重复或含额外文件')
        data = z.read(embedded)
        require(len(data) <= JAR_LIMIT, '整合包内嵌 INF JAR 过大')
        mod = inspect_inf(name, data)
        require(version == mod.version and deps.get('fabric-loader') == mod.loader[2:],
                '整合包版本或加载器与内嵌 INF JAR 不一致')
        return mod, data, index


def inspect_release(fd, expected=None):
    """Consume only INF artifacts. Other checksum entries never become paths to open."""
    sums = {}
    for line in read(fd, 'SHA256SUMS', META_LIMIT).decode('ascii').splitlines():
        match = re.fullmatch(r'([0-9a-fA-F]{64})  ([A-Za-z0-9][A-Za-z0-9._+-]*)', line)
        require(match and match[2].casefold() not in sums, 'SHA256SUMS 行格式无效或文件名重复')
        sums[match[2].casefold()] = (match[2], match[1].lower())
    names = [name for name, _ in sums.values() if name.lower().startswith('inf-client-') and name.lower().endswith('.jar')]
    require(len(names) == 1 and INF_JAR.fullmatch(names[0]), 'SHA256SUMS 应只列一份 1.21.11 的 INF JAR')
    name = names[0]
    pack = name[:-4] + '.mrpack'
    candidates = {n for n in os.listdir(fd) if n.lower().startswith('inf-client-')
                  and n.lower().endswith(('.jar', '.mrpack'))}
    declared = {n for n, _ in sums.values() if n.lower().startswith('inf-client-')
                and n.lower().endswith(('.jar', '.mrpack'))}
    require(declared in ({name}, {name, pack}) and candidates == declared,
            '发行目录与 SHA256SUMS 的 INF JAR 或整合包不一致')
    data = read(fd, name)
    digest = sha(data)
    require(digest == sums[name][1], 'INF JAR 与 SHA256SUMS 不符')
    require(expected is None or digest == expected.lower(), 'INF JAR 与指定的可信摘要不符')
    mod = inspect_inf(name, data)
    require(mod.version == INF_JAR.fullmatch(name)[1], '文件名与 INF 内部版本不符')
    if pack in declared:
        packed = read(fd, pack)
        require(sums.get(pack) == (pack, sha(packed)), 'INF 整合包与 SHA256SUMS 不符')
        embedded, inner, index = inspect_pack(packed)
        require(embedded == mod and inner == data, '整合包内嵌 INF JAR 与独立文件不一致')
        return mod, data, index
    return mod, data, None


def release(fd, expected=None):
    mod, data, index = inspect_release(fd, expected)
    if index is not None:
        print('已核对整合包摘要、版本和内嵌 JAR。')
    return mod, data


def installed(fd):
    """Look only at top-level active JARs. An ambiguous installation needs manual review."""
    found = []
    providers = []
    apis = []
    for name in sorted(os.listdir(fd)):
        if name.startswith('.') or not name.lower().endswith('.jar'):
            continue
        try:
            with regular(fd, name) as f, zipfile.ZipFile(f) as z:
                meta = metadata(z, 'fabric.mod.json')
                if meta is None:
                    continue
                if meta.get('id') == MOD:
                    found.append(name)
                elif MOD in (meta.get('provides') or []):
                    providers.append(name)
                if meta.get('id') == 'fabric-api':
                    apis.append(meta.get('version'))
        except (ValueError, zipfile.BadZipFile, RuntimeError, TypeError, zlib.error) as exc:
            raise ValueError(f'无法安全识别模组 {name!r}，请检查文件、链接和模组 ID') from exc
    require(not providers, '其他模组声明提供 inf_client，请手动检查 ' + ', '.join(map(repr, providers)))
    require(len(found) < 2, '重复 INF 模组，请关闭游戏并手动检查 ' + ', '.join(map(repr, found)))
    if not found:
        return None, None, apis
    data = read(fd, found[0])
    return inspect_inf(found[0], data), data, apis


def backup_prefix(name, current):
    # Bind a restore to the active file name and actual successor bytes, never a path from a manifest.
    return '.inf-update-' + sha(os.fsencode(name) + b'\0' + current.encode('ascii')) + '-'


def restore(fd, current, backup):
    require(current is not None, '实例中没有可回滚的 INF')
    prefix = backup_prefix(current.name, current.digest)
    options = [name[len(prefix):-4] for name in os.listdir(fd)
               if re.fullmatch(re.escape(prefix) + DIGEST + r'\.bak', name)]
    require(options, '未找到与当前 INF 文件名及摘要匹配的升级备份')
    if backup is None:
        require(len(options) == 1, '有多个匹配的备份，用 --backup 指定原版摘要 ' + ', '.join(sorted(options)))
        backup = options[0]
    require(backup in options, '未找到指定的 INF 备份')
    name = prefix + backup + '.bak'
    data = read(fd, name)
    require(sha(data) == backup, '备份摘要不符，已拒绝回滚')
    return inspect_inf(name, data), data


class CommittedError(Exception):
    """A namespace change succeeded. Repeating a rollback could select an older backup."""


def rename_api():
    # Both calls take two directory descriptors. Never fall back to a clobbering rename.
    if sys.platform == 'darwin':
        symbol, exclusive, exchange = 'renameatx_np', 4, 2  # RENAME_EXCL, RENAME_SWAP
    elif sys.platform == 'linux':
        symbol, exclusive, exchange = 'renameat2', 1, 2  # RENAME_NOREPLACE, RENAME_EXCHANGE
    else:
        raise ValueError('当前平台不支持安全发布和原子交换，拒绝写入')
    try:
        import ctypes
        rename = getattr(ctypes.CDLL(None, use_errno=True), symbol)
    except (AttributeError, ImportError, OSError) as error:
        raise ValueError(f'无法使用 {symbol}，拒绝写入') from error
    rename.argtypes = [ctypes.c_int, ctypes.c_char_p, ctypes.c_int, ctypes.c_char_p, ctypes.c_uint]
    rename.restype = ctypes.c_int
    return rename, exclusive, exchange


def atomic_rename(fd, source, target, *, exchange):
    import ctypes
    rename, exclusive, swap = rename_api()
    if rename(fd, os.fsencode(source), fd, os.fsencode(target), swap if exchange else exclusive) != 0:
        code = ctypes.get_errno()
        raise OSError(code, f'原子文件操作失败，未降级覆盖。{os.strerror(code)}')


def check_identity(fd, name, expected):
    actual = info(fd, name)
    require(actual and os.path.samestat(expected, actual) and actual.st_nlink == 1
            and stat.S_ISREG(actual.st_mode), f'文件身份或链接数已变化 {name!r}')
    require((actual.st_size, actual.st_mtime_ns) == (expected.st_size, expected.st_mtime_ns),
            f'文件内容已变化 {name!r}')


@contextmanager
def staged(fd, data, suffix):
    name = '.inf-update-' + secrets.token_hex(16) + suffix
    out = os.open(name, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW, 0o600, dir_fd=fd)
    with os.fdopen(out, 'wb') as f:
        own = os.fstat(f.fileno())
        try:
            f.write(data)
            f.flush()
            os.fsync(f.fileno())
            require(read(fd, name) == data, '临时文件回读不符')
            yield name, os.fstat(f.fileno())
        except CommittedError:
            # After exchange this path can hold an unrelated file. Never clean it on failure.
            raise
        except Exception:
            remaining = info(fd, name)
            if remaining and os.path.samestat(own, remaining):
                os.unlink(name, dir_fd=fd)
            raise


def publish_new(fd, name, data):
    # A single no-replace rename consumes the temporary name. There is no two-link interval.
    with staged(fd, data, '.tmp') as (tmp, own):
        check_identity(fd, tmp, own)
        atomic_rename(fd, tmp, name, exchange=False)
        try:
            os.fsync(fd)
            check_identity(fd, name, own)
            require(read(fd, name) == data, '发布后回读不符')
        except Exception as error:
            action = '备份已提交，活动模组尚未切换' if name.endswith('.bak') else '安装已提交'
            raise CommittedError(f'{action}，状态待确认。请先核对 mods/{name!r} 的 SHA-256 {sha(data)}。{error}') from error


def exchange_mod(fd, old, old_data, data, backup, backup_data, action):
    # Pin both inodes across the call. A writer ignoring our lock can change either path
    # even after the last read. Exchange keeps the actual displaced entry under a private name.
    with regular(fd, old.name) as original, staged(fd, data, '.swap') as (tmp, own):
        previous = os.fstat(original.fileno())
        require(installed(fd)[0] == old, '当前 INF 已变化，请重新预览')
        require(read(fd, backup) == backup_data, '备份已变化')
        require(read(fd, tmp) == data, '临时文件已变化')
        require(original.read(JAR_LIMIT + 1) == old_data, '当前 INF 已变化，请重新预览')
        check_identity(fd, tmp, own)
        check_identity(fd, old.name, previous)
        print(f'交换文件 mods/{tmp}', flush=True)
        atomic_rename(fd, tmp, old.name, exchange=True)
        try:
            os.fsync(fd)
            check_identity(fd, old.name, own)
            check_identity(fd, tmp, previous)
            require(read(fd, old.name) == data, '活动文件回读不符')
            require(read(fd, tmp) == old_data, '换出的文件内容已变化')
            require(read(fd, backup) == backup_data, '备份已变化，保留交换文件')
            check_identity(fd, old.name, own)
            check_identity(fd, tmp, previous)
            os.unlink(tmp, dir_fd=fd)
        except Exception as error:
            raise CommittedError(
                f'{action}已提交，状态待确认。不要重复执行 --apply。请关闭游戏和同步程序，'
                f'保留活动文件 {old.name!r} 和交换文件 {tmp!r}，核对两者的 SHA-256。'
                f'如需还原，请先将活动文件移到空闲的非 JAR 路径，再将确认过的交换文件移回原名。{error}'
            ) from error


def version(mod):
    return tuple(map(int, mod.version.split('.')))


def describe(mod):
    print(f'INF {mod.version}  SHA-256 {mod.digest}')
    print(f'需要 Minecraft {MC}、Java >=21、Fabric Loader {mod.loader}、Fabric API {mod.api}。')


def update(fd, args, incoming=None):
    import fcntl
    # All instances of this tool coordinate on the already existing mods directory.
    try:
        fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
    except BlockingIOError as exc:
        raise ValueError('该实例正在更新，请稍后重试') from exc
    pending = [n for n in os.listdir(fd) if re.fullmatch(r'\.inf-update-[0-9a-f]{32}\.swap', n)]
    if pending:
        warning = '存在待确认的交换文件 ' + ', '.join(sorted(pending)) + '。请保留文件，按恢复说明核对后再写入。'
        require(not args.apply, warning)
        print(warning)
    old, old_data, apis = installed(fd)
    rolling = args.action == 'rollback'
    new, data = restore(fd, old, args.backup) if rolling else incoming
    name = old.name if old else 'inf-client.jar'
    print(f'目标 {str(Path(args.instance).absolute() / "mods" / name)!r}')
    if old:
        print(f'当前 INF {old.version}  SHA-256 {old.digest}')
    describe(new)
    if apis != [new.api[2:]]:
        print('提示：未检测到唯一且与发行基准版本完全相同的 Fabric API，请自行核对依赖。')
    if not old:
        require(info(fd, name) is None, '目标文件已被占用，拒绝覆盖')
        action = '安装'
    elif old.digest == new.digest:
        print('已是相同版本和内容，未修改。')
        return
    elif rolling:
        require(version(new) < version(old), '备份不是更早的 INF 版本')
        action = '回滚'
    else:
        require(version(new) != version(old), '同版本但内容不同，请核对来源')
        require(version(new) > version(old), '不允许安装旧版，请用 rollback 恢复已验证的备份')
        action = '升级'
    if old:
        backup = new.name if rolling else backup_prefix(name, new.digest) + old.digest + '.bak'
        backup_data = data if rolling else old_data
        print(('回滚来源' if rolling else '保留旧版') + f' mods/{backup}')
        if info(fd, backup) is not None:
            require(read(fd, backup) == backup_data, '备份内容不符，拒绝覆盖')
    if not args.apply:
        print(f'预览将{action}，未修改。' + ('请先核对交换文件。' if pending else '关闭游戏与启动器后加 --apply 执行。'))
        return
    rename_api()  # Refuse unsupported hosts before creating a backup or temporary file.
    if not old:
        require(installed(fd)[0] is None, '发现新的 INF，请重新预览')
        publish_new(fd, name, data)
    else:
        if not rolling and info(fd, backup) is None:
            publish_new(fd, backup, old_data)
        exchange_mod(fd, old, old_data, data, backup, backup_data, action)
    print(f'已{action} INF {new.version}。')


def main(argv=None):
    parser = argparse.ArgumentParser(description='INF 本地校验、安装与回滚。请先退出游戏和启动器。', allow_abbrev=False)
    sub = parser.add_subparsers(dest='action', required=True)
    for action, help_text in [('verify', '仅校验发行目录'), ('install', '安装或升级'), ('rollback', '恢复上个版本')]:
        cmd = sub.add_parser(action, help=help_text, allow_abbrev=False)
        if action != 'verify':
            cmd.add_argument('--instance', required=True, help='已有 1.21.11 Fabric 实例的游戏目录，内含 mods')
            cmd.add_argument('--apply', action='store_true', help='执行写入，默认只预览')
        if action != 'rollback':
            cmd.add_argument('--release', required=True, help='包含 INF JAR 与 SHA256SUMS 的本地发行目录')
            cmd.add_argument('--sha256', help='另行取得的可信 INF JAR SHA-256')
        else:
            cmd.add_argument('--backup', help='有多个备份时指定旧 INF 的 SHA-256')
    args = parser.parse_args(argv)
    try:
        incoming = None
        if args.action != 'rollback':
            with directory(args.release) as fd:
                incoming = release(fd, args.sha256)
            if args.action == 'verify':
                describe(incoming[0])
                print('INF JAR 校验通过。')
                return 0
        require(args.instance.strip(), '实例目录不能为空')
        with directory(os.path.join(args.instance, 'mods')) as fd:
            update(fd, args, incoming)
        return 0
    except CommittedError as error:
        print(error, file=sys.stderr)
        return 3
    except (OSError, ValueError, TypeError, RuntimeError, zipfile.BadZipFile, zlib.error, EOFError) as error:
        print(f'操作中止。{error}', file=sys.stderr)
        return 1


if __name__ == '__main__':
    sys.exit(main())
