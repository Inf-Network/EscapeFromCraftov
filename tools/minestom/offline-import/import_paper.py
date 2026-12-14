#!/usr/bin/env python3
"""Validate a detached Paper copy and atomically create a new Minestom run root."""
import argparse
import ctypes
import hashlib
import json
import os
from pathlib import Path
import re
import stat
import subprocess
import sys
import tempfile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
LIB = ROOT / 'platform/minestom/build/install/craftov/lib'
PLAYER = re.compile(r'[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}\.json')
PAPER_MARKET_LIMIT = 256 * 1024 * 1024
OUTPUT_MARKET_LIMIT = 128 * 1024 * 1024  # ProfileArchive.MAX_DOCUMENT, including the trailing newline.


def path_of(value):
    path = Path(value).absolute()
    if '..' in path.parts:
        raise ValueError('路径请使用规范形式，不含 ..')
    for part in reversed(path.parents):
        if part.is_symlink():
            raise ValueError('路径含符号链接，请使用实际路径')
    if path.is_symlink():
        raise ValueError('不接受符号链接')
    return path


def checked_paths(args):
    players, market, target = map(path_of, (args.players, args.market, args.target))
    # A complete temporary document can still precede Paper's atomic commit.
    if market.name != 'market.json':
        raise ValueError('交易行文件名必须是 market.json')
    if not players.is_dir() or not market.is_file():
        raise ValueError('必须显式提供离线玩家目录与交易行文件')
    if not target.parent.is_dir() or os.path.lexists(target):
        raise ValueError('目标必须不存在，且其父目录必须已存在')
    # samefile also catches aliases on a case-insensitive volume.
    if players == ROOT / 'build' or any(players.samefile(parent) for parent in (*target.parents, *market.parents)):
        raise ValueError('输入、输出路径不能嵌套在玩家目录下')
    if not os.access(target.parent, os.W_OK | os.X_OK):
        raise ValueError('目标父目录不可写')
    return players, market, target


def fingerprint(st):
    return st.st_dev, st.st_ino, st.st_size, st.st_mtime_ns, st.st_ctime_ns


def snapshot(players, market, dest=None, *, market_limit=PAPER_MARKET_LIMIT):
    """Read only the two declared inputs. Pin directories and reject journals and non-files."""
    if dest is not None:
        (dest / 'players').mkdir(parents=True, mode=0o700)
    identities = {}
    digest = hashlib.sha256()
    for directory, is_market in ((players, False), (market.parent, True)):
        fd = os.open(directory, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
        try:
            if is_market:
                names = [market.name]
                # Paper AtomicFiles uses market.json.<random>.tmp, including after a crash.
                if any(name == 'market.pending' or name == market.name + '.unsaved' or
                       (name.startswith(market.name + '.') and name.endswith('.tmp'))
                       for name in os.listdir(fd)):
                    raise ValueError('交易行有未处理的写入记录')
            else:
                names = sorted(os.listdir(fd))
                if not names or not all(PLAYER.fullmatch(name) for name in names):
                    raise ValueError('玩家目录须非空且只包含规范小写 UUID.json，须先排查未决记录或额外文件')
            for name in names:
                key = 'market.json' if is_market else 'players/' + name
                info = os.stat(name, dir_fd=fd, follow_symlinks=False)
                if not stat.S_ISREG(info.st_mode) or info.st_nlink != 1:
                    raise ValueError(f'{key} 必须是独立普通文件')
                limit = market_limit if is_market else 32 * 1024 * 1024
                if not 0 < info.st_size <= limit:
                    raise ValueError(f'{key} 为空或超出大小限制（{limit} 字节）')
                flags = os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK
                with os.fdopen(os.open(name, flags, dir_fd=fd), 'rb') as stream:
                    data = stream.read(info.st_size + 1)
                    if fingerprint(os.fstat(stream.fileno())) != fingerprint(info) or len(data) != info.st_size:
                        raise ValueError(f'{key} 在读取过程中发生变化')
                identities[key] = fingerprint(info)
                digest.update(key.encode('ascii') + b'\0' + hashlib.sha256(data).digest())
                if dest is not None:
                    with (dest / key).open('xb') as out:
                        out.write(data)
        finally:
            os.close(fd)
    return digest.hexdigest(), identities


def exclusive_move(source, target):
    """Use kernel no-replace semantics even if another publisher creates an empty directory."""
    libc = ctypes.CDLL(None, use_errno=True)
    src, dst = os.fsencode(source), os.fsencode(target)
    if sys.platform == 'darwin' and hasattr(libc, 'renamex_np'):
        result = libc.renamex_np(src, dst, 4)  # RENAME_EXCL
    elif sys.platform == 'linux' and hasattr(libc, 'renameat2'):
        result = libc.renameat2(-100, src, -100, dst, 1)  # AT_FDCWD, RENAME_NOREPLACE
    else:
        raise ValueError('当前系统无法保证原子且不覆盖地发布目录')
    if result:
        error = ctypes.get_errno()
        raise OSError(error, os.strerror(error), str(target))


def sync(path):
    fd = os.open(path, os.O_RDONLY | os.O_NOFOLLOW)
    try:
        os.fsync(fd)
    finally:
        os.close(fd)


def compile_checker(classes):
    if not all((LIB / name).is_file() for name in ('storage.jar', 'core.jar', 'minestom.jar')):
        raise ValueError('请先执行 ./gradlew --offline :platform:minestom:installDist')
    subprocess.run(['javac', '-proc:none', '-encoding', 'UTF-8', '-cp', str(LIB / '*'),
                    '-d', str(classes), str(HERE / 'PaperImport.java')], check=True)
    return os.pathsep.join((str(classes), str(LIB / '*')))


def convert(args, classpath):
    players, market, target = checked_paths(args)
    parent = target.parent
    parent_id = parent.stat()
    # A check uses only private scratch space. A publication must remain on the target filesystem.
    with tempfile.TemporaryDirectory(prefix='.craftov-import-', dir=parent if args.publish else ROOT / 'build') as scratch:
        work = Path(scratch)
        source = work / 'input'
        stage = work / 'prepared'
        # Exercise the actual primitive in private space before copying any records.
        probe = work / 'probe'
        probe.mkdir()
        exclusive_move(probe, work / 'moved')
        original = snapshot(players, market, source)
        if args.expect_sha256 is not None and args.expect_sha256 != original[0]:
            raise ValueError('输入副本与预检摘要不符')
        result = subprocess.run(['java', '-Djava.awt.headless=true', '-cp', classpath,
                                 'net.infnetwork.snowball.craftov.storage.PaperImport',
                                 str(source), str(stage)], capture_output=True, text=True)
        if result.returncode:
            raise ValueError(result.stderr.strip()[:400] or '校验工具返回失败')
        stage.chmod(0o700)
        report = json.loads(result.stdout)
        report['sourceSha256'] = original[0]
        data = stage / 'minestom-data'
        digest, files = snapshot(data / 'players', data / 'market.json', market_limit=OUTPUT_MARKET_LIMIT)
        if files.keys() != original[1].keys():
            raise ValueError('转换前后档案集合不一致')
        report['outputSha256'] = digest
        if args.publish:
            receipt = stage / 'import-report.json'
            receipt.write_text(json.dumps(report, indent=2, sort_keys=True) + '\n', encoding='utf-8')
            for key in files:
                sync(data / key)
            for entry in (receipt, data / 'players', data, stage):
                sync(entry)
        if checked_paths(args) != (players, market, target) or not os.path.samestat(parent_id, parent.stat()):
            raise ValueError('目标父目录或输入路径发生变化')
        if snapshot(players, market) != original:
            raise ValueError('预检期间源文件发生变化，未发布')
        if args.publish:
            exclusive_move(stage, target)
            try:
                sync(parent)
            except OSError as error:
                raise OSError('目标已发布，但父目录同步失败。请保留现场并核对摘要') from error
        return report


def arguments(argv=None):
    parser = argparse.ArgumentParser(description='仅从已停服的独立 Paper 副本导入全新 Minestom 运行目录', allow_abbrev=False)
    parser.add_argument('--players', required=True, help='离线玩家 JSON 目录')
    parser.add_argument('--market', required=True, help='离线 Paper market.json 文件')
    parser.add_argument('--target', required=True, help='不存在的目标运行目录')
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument('--check', action='store_true', help='仅预检（默认）')
    mode.add_argument('--publish', action='store_true', help='完成校验后原子发布')
    parser.add_argument('--expect-sha256', help='只接受与上次预检 sourceSha256 相同的输入')
    return parser.parse_args(argv)


def main():
    args = arguments()
    try:
        checked_paths(args)
        if not LIB.is_dir():
            raise ValueError('请先执行 ./gradlew --offline :platform:minestom:installDist')
        (ROOT / 'build').mkdir(exist_ok=True)
        with tempfile.TemporaryDirectory(prefix='import-code-', dir=ROOT / 'build') as classes:
            report = convert(args, compile_checker(classes))
        print(json.dumps(dict(report, published=args.publish), sort_keys=True))
    except (ValueError, OSError, subprocess.CalledProcessError) as error:
        print('迁移失败，' + (str(error) if not isinstance(error, subprocess.CalledProcessError) else '编译校验工具失败'), file=sys.stderr)
        return 1
    return 0


if __name__ == '__main__':
    sys.exit(main())
