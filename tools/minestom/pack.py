#!/usr/bin/env python3
"""Export the final CraftEngine + BetterHud ZIP with a versioned line shader for a static HTTP(S) host."""
import argparse
import hashlib
import io
import json
from pathlib import Path
import tempfile
import zipfile
import zlib

ROOT = Path(__file__).resolve().parents[2]
SOURCE = ROOT / 'server/run/plugins/CraftEngine/generated/resource_pack.zip'
OUTPUT = ROOT / 'build/minestom/pack/craftov.zip'
FORMAT = [75, 0]  # Minecraft 1.21.11


def validate(pack):
    bad = pack.testzip()
    if bad:
        raise ValueError(f'ZIP CRC 校验失败 {bad}')
    files = {entry.filename for entry in pack.infolist() if entry.file_size}

    def require(name):
        if name not in files:
            raise ValueError(f'资源包缺少 {name}')

    def read(name):
        require(name)
        return json.loads(pack.read(name))

    def supports_client(entry):
        return entry['min_format'] <= FORMAT <= entry['max_format']

    metadata = read('pack.mcmeta')
    if not supports_client(metadata['pack']):
        raise ValueError('资源包不支持 1.21.11 (75.0)')
    # A concurrent BetterHud reload can leave a valid ZIP containing only CraftEngine's assets.
    overlays = [entry['directory'] for entry in metadata['overlays']['entries'] if supports_client(entry)]
    shader = 'assets/minecraft/shaders/core/rendertype_text.vsh'
    if not any(f'{directory}/{shader}' in files for directory in overlays):
        raise ValueError('缺少适用于 1.21.11 的 BetterHud 文字着色器')

    providers = read('assets/craftov/font/text.json')['providers']
    if not any(p['type'] == 'ttf' and p['file'] == 'craftov:text.ttf' for p in providers):
        raise ValueError('craftov:text 缺少圆体字体定义')
    require('assets/craftov/font/text.ttf')
    require('assets/craftov/font/text.license.txt')
    require('assets/craftov/sounds.json')
    counts = {}
    for folder, suffix in [('items', '.json'), ('models', '.json'), ('textures', '.png'), ('sounds', '.ogg')]:
        counts[folder] = sum(f.startswith(f'assets/craftov/{folder}/') and f.endswith(suffix) for f in files)
        if not counts[folder]:
            raise ValueError(f'缺少 Craftov 资源 {folder}')

    prefix = 'assets/betterhud/font/'
    fonts = [f for f in files if f.startswith(prefix + 'hud_craftov_hud_text_') and f.endswith('.json')]
    if not fonts:
        raise ValueError('缺少 BetterHud 生成的 Craftov HUD 文字')
    for name in ('hud_craftov_hud_image', 'hud_craftov_crosshair_image', 'compass_craftov_compass'):
        fonts.append(prefix + name + '.json')
    for font in fonts:
        sheets = [p['file'] for p in read(font)['providers'] if p['type'] == 'bitmap']
        if not sheets:
            raise ValueError(f'字体缺少位图 {font}')
        for sheet in sheets:
            namespace, path = sheet.split(':', 1)
            require(f'assets/{namespace}/textures/{path}')
    counts['hud_fonts'] = len(fonts)
    return counts


def has_reward_panels(pack):
    """Only declare an external export compatible with the matching server build."""
    manifest = ROOT / 'src/main/resources/ui/reward-panels.json'
    if not manifest.is_file():
        return False
    expected = json.loads(manifest.read_bytes())
    if 'assets/craftov/font/panel.json' not in expected or len(expected) < 2:
        return False
    # Match PackOrigin: even a loaded pack may have shadowed, missing or stale glyphs.
    seen = set()
    for name in pack.namelist():
        start = name.rfind('assets/craftov/')
        if start < 0 or name[start:] not in expected:
            continue
        if start != 0 or name in seen or hashlib.sha256(pack.read(name)).hexdigest() != expected[name]:
            return False
        seen.add(name)
    return seen == expected.keys()


def responsive_hud(data):
    """Lift the two edge panels above the vanilla hotbar on narrow GUI layouts."""
    marker = b'pos.x += xGui;'
    # BetterHud assigns these cases to the two corner anchors in the Craftov export.
    # Adjust GUI pixels on the client so resizing never needs a server round trip.
    offset = (b'if (ui.x < 428.0 && yGui == ui.y && (xGui == 0.0 || xGui == ui.x)) {pos.y -= 24.0;}'
              b'if (id == 6 && ui.x < 384.0) {pos.x += (384.0 - ui.x) * 0.5;}')
    # Only the streak face has a negative Y on anchor 7. Keep it between the top
    # panels and the reticle, without moving any of the progress faces below it.
    badge_start = b'if (id == 7 && pos.y < -15.0 && ui.y < 220.0) {'
    old_badge = badge_start + b'pos.y += min(20.0, (220.0 - ui.y) * 0.5);pos.x += 58.0;}'
    # The right column now owns the entire edge on short INF screens. Leave the
    # badge above the reticle, including when the streak label grows to six or more.
    badge = badge_start + b'pos.y += min(5.0, (220.0 - ui.y) * 0.125);}'
    result = io.BytesIO()
    with zipfile.ZipFile(io.BytesIO(data)) as source:
        edits = {}
        for name in source.namelist():
            if not name.startswith('betterhud_') or not name.endswith(('/core/rendertype_text.vsh', '/core/text.vsh')):
                continue
            # An already exported pack may still contain the old horizontal offset.
            original = source.read(name)
            shader = original.replace(old_badge, b'')
            if offset in shader and badge in shader and shader == original:
                continue
            if shader.count(marker) != 1 or b'pos.y += yGui;' not in shader:
                raise ValueError('无法识别 HUD 锚点 ' + name)
            edits[name] = shader.replace(marker, (b'' if offset in shader else offset)
                                         + (b'' if badge in shader else badge) + marker)
        if not edits:
            return data
        with zipfile.ZipFile(result, 'w') as out:
            for info in source.infolist():
                out.writestr(info, edits[info.filename] if info.filename in edits else source.read(info))
    return result.getvalue()


def compatible(data):
    """Keep the original line effect through 26.2. Newer renderers use their built-in shader."""
    shader = 'assets/minecraft/shaders/core/rendertype_lines.fsh'
    layer = 'craftov_lines_75_96'
    result = io.BytesIO()
    with zipfile.ZipFile(io.BytesIO(data)) as source:
        if shader not in source.namelist():
            return data
        metadata = json.loads(source.read('pack.mcmeta'))
        entries = metadata['overlays']['entries']
        if any(e['directory'] == layer for e in entries) or any(n.startswith(layer + '/') for n in source.namelist()):
            raise ValueError('线条着色器兼容层已存在且基础包仍包含旧文件')
        entries.append(dict(directory=layer, min_format=[75, 0], max_format=[96, 0], formats=[75, 96]))
        metadata['pack']['max_format'] = max(metadata['pack']['max_format'], [104, 0])
        with zipfile.ZipFile(result, 'w') as out:
            for info in source.infolist():
                content = source.read(info)
                if info.filename == shader:
                    info.filename = layer + '/' + shader
                elif info.filename == 'pack.mcmeta':
                    content = json.dumps(metadata, separators=(',', ':'), ensure_ascii=False).encode('utf-8')
                out.writestr(info, content)
    return result.getvalue()


def incoming_font(data):
    """Use the eight original 96 px canvases to keep the transparent margins around each arc."""
    result = io.BytesIO()
    assets = {}
    providers = []
    with zipfile.ZipFile(io.BytesIO(data)) as source:
        for index in range(8):
            popup = f'assets/betterhud/font/popup_craftov_damage_{index}_image.json'
            original = json.loads(source.read(popup))['providers']
            bitmap, = (p for p in original if p['type'] == 'bitmap')
            if bitmap['ascent'] != -8458191:
                raise ValueError('受伤图标与中心定位不匹配 ' + popup)
            filename = f'damage_{index}.png'
            sprite = (ROOT / 'src/main/resources/betterhud/assets/craftov' / filename).read_bytes()
            if sprite[16:24] != b'\x00\x00\x00\x60' * 2:
                raise ValueError('需要原始 96 像素画布 ' + filename)
            assets['assets/craftov/textures/hud/' + filename] = sprite
            providers.append(dict(type='bitmap', file='craftov:hud/' + filename, ascent=bitmap['ascent'],
                                  height=96, chars=[chr(0xe600 + index)]))
        assets['assets/craftov/font/incoming.json'] = json.dumps({'providers': providers}, separators=(',', ':')).encode()
        if all(name in source.namelist() and source.read(name) == value for name, value in assets.items()):
            return data
        with zipfile.ZipFile(result, 'w') as out:
            for entry in source.infolist():
                if entry.filename not in assets:
                    out.writestr(entry, source.read(entry))
            for name, value in assets.items():
                out.writestr(zipfile.ZipInfo(name), value, compress_type=zipfile.ZIP_DEFLATED)
    return result.getvalue()


def action_clock_font(data):
    """Keep the medical bar off the hotbar even at a logical height of 180 pixels."""
    path = 'assets/betterhud/font/hud_craftov_hud_image.json'
    with zipfile.ZipFile(io.BytesIO(data)) as source:
        layout = json.loads(source.read(path))
        providers = layout['providers']
        # Down and medical progress are mutually exclusive. Use the same vertical
        # anchor for both so that a rescue can replace a countdown in place.
        frames = {p.get('file'): p for p in providers if p['type'] == 'bitmap'}
        changed = False
        for index in range(1, 33):
            prefix = 'betterhud:image_image_craftov_'
            med = frames[f'{prefix}med_bar_left_32_{index}.png']
            down = frames[f'{prefix}downed_bar_left_32_{index}.png']
            if med['ascent'] != down['ascent']:
                med['ascent'] = down['ascent']
                changed = True
        if not changed:
            return data
        result = io.BytesIO()
        with zipfile.ZipFile(result, 'w') as out:
            for entry in source.infolist():
                content = json.dumps(layout, separators=(',', ':')).encode() if entry.filename == path else source.read(entry)
                out.writestr(entry, content)
        return result.getvalue()


def clear_pointer(data):
    """Leave the dry six-face pointer without quads for the client's crack pass."""
    rotations = {'north': {}, 'east': {'y': 90}, 'south': {'y': 180}, 'west': {'y': 270},
                 'up': {'x': 270}, 'down': {'x': 90}}
    # Vanilla renders all six directions when no side is set. Otherwise keep each
    # enabled face if the block is waterlogged or at least one other side is off.
    none = dict.fromkeys(rotations, 'false')
    parts = []
    for face, rotation in rotations.items():
        cases = [none, {face: 'true', 'waterlogged': 'true'}]
        cases.extend({face: 'true', other: 'false'} for other in rotations if other != face)
        model = {'model': 'minecraft:block/sculk_vein', **rotation}
        if rotation:
            model['uvlock'] = True
        parts.append({'when': {'OR': cases}, 'apply': model})
    pointer = dict.fromkeys(rotations, 'true')
    pointer['waterlogged'] = 'false'
    parts.append({'when': pointer, 'apply': {'model': 'craftov:block/pointer_surface'}})
    assets = {
        'assets/minecraft/blockstates/sculk_vein.json': {'multipart': parts},
        'assets/craftov/models/block/pointer_surface.json': {
            'textures': {'particle': 'minecraft:block/sculk_vein'}, 'elements': []},
    }
    texture = 'assets/minecraft/textures/block/sculk_vein.png'
    result = io.BytesIO(data)
    with zipfile.ZipFile(result, 'a') as archive:
        names = archive.namelist()
        for name in (texture, *assets):
            if names.count(name) > 1 or any(path.endswith('/' + name) for path in names):
                raise ValueError('捕获面资源重复或存在覆盖层 ' + name)
        if texture not in names or not archive.getinfo(texture).file_size:
            raise ValueError('缺少捕获面透明粒子贴图 ' + texture)
        for name, asset in assets.items():
            if name in names:
                if json.loads(archive.read(name)) != asset:
                    raise ValueError('捕获面资源与现有文件冲突 ' + name)
            else:
                # Append only the two small JSON files, with a fixed timestamp.
                archive.writestr(zipfile.ZipInfo(name), json.dumps(asset, separators=(',', ':')))
    return result.getvalue()


def export(source, output):
    if source.resolve() == output.resolve():
        raise ValueError('请将资源包导出到独立位置')
    # Take a single snapshot. A rebuild replacing the source must not change the bytes after validation.
    data = action_clock_font(incoming_font(responsive_hud(compatible(source.read_bytes()))))
    data = clear_pointer(data)
    with zipfile.ZipFile(io.BytesIO(data)) as pack:
        counts = validate(pack)
        rewards = has_reward_panels(pack)
    digest = hashlib.sha1(data).hexdigest()
    output.parent.mkdir(parents=True, exist_ok=True)
    # A static host should never serve a partially written ZIP.
    with tempfile.TemporaryDirectory(dir=output.parent) as tmp:
        target = Path(tmp) / output.name
        target.write_bytes(data)
        target.replace(output)
        checksum = Path(tmp) / (output.name + '.sha1')
        checksum.write_text(digest + '\n', encoding='ascii')
        checksum.replace(output.with_name(checksum.name))
    print(output, len(data), 'bytes', *(f'{key}={value}' for key, value in counts.items()))
    print('CRAFTOV_PACK_SHA1=' + digest)
    print('CRAFTOV_PACK_COMPACT_V1_SHA1=' + (digest if rewards else ''))


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.ArgumentDefaultsHelpFormatter)
    parser.add_argument('--source', type=Path, default=SOURCE, help='CraftEngine 生成的完整 ZIP')
    parser.add_argument('--output', type=Path, default=OUTPUT, help='导出 ZIP，旁边同时写入 .sha1')
    args = parser.parse_args()
    try:
        export(args.source, args.output)
    except (OSError, zipfile.BadZipFile, zlib.error, ValueError, KeyError, TypeError) as exc:
        parser.error(f'导出失败，请检查 CraftEngine 和 BetterHud 是否已合包完成。{exc}')


if __name__ == '__main__':
    main()
