#!/usr/bin/env python3
"""Export a stopped worktree's local Paper maps for Worlds(root). Requires PyYAML.

    python3 tools/minestom/export_maps.py build/minestom-maps

Use a fresh destination. Never update a template while Minestom is reading it.
"""

import argparse
import fcntl
from pathlib import Path
import re
import shutil
import tempfile

import yaml


ROOT = Path(__file__).resolve().parents[2]
REGION = re.compile(r'r\.-?\d+\.-?\d+\.mca')
NAME = re.compile(r'[a-zA-Z0-9_-]+')


def child(parent, name):
    path = parent / name
    if path.is_symlink():
        raise ValueError(f'拒绝跟随符号链接 {path}')
    return path


def export(paper, target, training_only=False):
    maps = child(child(child(paper, 'plugins'), 'Craftov'), 'maps')
    worlds = set() if training_only else {'craftov_lobby'}
    (target / 'maps').mkdir()
    for path in sorted(maps.glob('training.yml' if training_only else '*.yml')):
        child(maps, path.name)
        data = yaml.safe_load(path.read_text(encoding='utf-8'))
        if not data.get('enabled', True):
            continue
        template = data.get('template', 'craftov_tpl_' + data['id'])
        if not NAME.fullmatch(template) or template.startswith(('craftov_raid_', 'craftov_edit_')):
            raise ValueError(f'{path} 的模板名称无效')
        course = data['id'] == 'training'
        if training_only and not course or course and template != 'craftov_tpl_training':
            raise ValueError(f'{path} 的训练模板名称无效')
        worlds.add(template)
        dest = target / 'maps' / ('training.yml' if course else path.name)
        if dest.exists():
            raise ValueError(f'重复地图 {dest.name}')
        shutil.copyfile(path, dest)
    if training_only and not worlds:
        raise ValueError('缺少已启用的训练场')
    if not training_only and not worlds.difference({'craftov_lobby', 'craftov_tpl_training'}):
        raise ValueError(f'{maps} 没有可匹配的地图')
    for name in sorted(worlds):
        region = child(child(paper, name), 'region')
        files = [p for p in region.iterdir() if REGION.fullmatch(p.name)]
        if not files:
            raise ValueError(f'{region} 缺少区域文件')
        dest = target / 'templates' / name / 'region'
        dest.mkdir(parents=True)
        for path in files:
            shutil.copyfile(child(region, path.name), dest / path.name)
        print(f'{name}  {len(files)} 个区域文件')


def main():
    parser = argparse.ArgumentParser(description='从已关服的独立 Paper 测试服导出大厅和对局地图')
    parser.add_argument('root', type=Path, help='传给 Worlds 的新目录')
    parser.add_argument('--training-from', type=Path, metavar='WORKTREE',
                        help='仅从另一个已停止的独立 worktree 导出训练场')
    args = parser.parse_args()
    if not (ROOT / '.git').is_file():
        parser.error('只能在独立的 git worktree 中导出')
    source = (args.training_from or ROOT).absolute()
    if source.is_symlink() or not child(source, '.git').is_file():
        parser.error('来源必须是独立的 git worktree')
    paper = child(child(source, 'server'), 'run')
    properties = child(paper, 'server.properties').read_text(encoding='utf-8')
    if not re.search(r'^server-ip=127\.0\.0\.1$', properties, re.M):
        parser.error('只允许导出监听 127.0.0.1 的独立测试服')
    dest = args.root.absolute()
    if dest.exists() or dest.is_symlink():
        parser.error('请指定尚不存在的输出目录')
    # Paper holds this OS lock for its whole lifetime, including world generation and shutdown.
    with child(child(paper, 'world'), 'session.lock').open('rb') as lock:
        try:
            fcntl.lockf(lock, fcntl.LOCK_SH | fcntl.LOCK_NB)
        except BlockingIOError:
            parser.error('请先关闭独立 Paper 测试服')
        dest.parent.mkdir(parents=True, exist_ok=True)
        with tempfile.TemporaryDirectory(dir=dest.parent) as tmp:
            stage = Path(tmp) / 'export'
            stage.mkdir()
            export(paper, stage, args.training_from is not None)
            stage.rename(dest)
    print(f'地图已导出到 {dest}')


if __name__ == '__main__':
    try:
        main()
    except (OSError, ValueError, KeyError, TypeError, yaml.YAMLError) as error:
        raise SystemExit(f'导出失败：{error}') from error
