#!/usr/bin/env python3
"""Measure the glyphs in the final BetterHud export, not the editor's uncropped PNGs."""
import hashlib
import io
import json
from pathlib import Path
from zipfile import ZipFile

from PIL import Image

ROOT = Path(__file__).resolve().parents[2]
PACK = ROOT / 'build/minestom/pack/craftov.zip'
OUTPUT = ROOT / 'platform/minestom/src/main/resources/hud/atlas.json'


def measure(archive, face):
    sources = json.loads(archive.read('assets/betterhud/font/' + face + '.json'))['providers']
    for source in sources:
        if source['type'] != 'bitmap':
            continue
        filename = source['file'].removeprefix('betterhud:')
        with Image.open(io.BytesIO(archive.read('assets/betterhud/textures/' + filename))) as sheet:
            image = sheet.convert('RGBA').getchannel('A')
        rows = source['chars']
        w, h = image.width // len(rows[0]), image.height // len(rows)
        for y, row in enumerate(rows):
            for x, char in enumerate(row):
                if char == '\0':
                    continue
                bounds = image.crop((x*w, y*h, (x+1)*w, (y+1)*h)).getbbox()
                width = bounds[2] if bounds else 0
                yield filename, char, width, h, source['height']


def generate(pack):
    output = {'sha1': hashlib.sha1(pack.read_bytes()).hexdigest()}
    with ZipFile(pack) as archive:
        widths = {}
        for _, char, width, h, height in measure(archive, 'hud_craftov_hud_text_1_2_1'):
            if h != 48 or height != 12:
                raise ValueError('Unexpected HUD font metrics')
            widths.setdefault(width, []).append(char)
        output['widths'] = {str(n): ''.join(sorted(group)) for n, group in sorted(widths.items())}
        for key, font in [('images', 'hud_craftov_hud_image'), ('center', 'hud_craftov_crosshair_image')]:
            icons = {}
            objectives = 0
            feed_rows = 0
            for filename, char, width, h, height in measure(archive, font):
                name = filename.split('craftov_')[-1].removesuffix('.png')
                if name == 'feed_band':
                    feed_rows += 1
                    if feed_rows > 1:
                        name = f'feed_band_{feed_rows}'
                if name in ('panel_mate', 'progress_empty') and name in icons:
                    name += '_2'
                # The three raid guide rows share the skill artwork but have distinct ascents.
                if name == 'panel_skill' and name in icons:
                    name = f'panel_raid_goal_{objectives}'
                    objectives += 1
                icons.setdefault(name, [ord(char), int(width * height / h + .5) + 1])
            if key == 'images' and feed_rows != 5:
                raise ValueError('Expected five BetterHud feed bands')
            output[key] = icons
    return json.dumps(output, ensure_ascii=False, sort_keys=True, indent=1) + '\n'


if __name__ == '__main__':
    OUTPUT.parent.mkdir(parents=True, exist_ok=True)
    OUTPUT.write_text(generate(PACK), encoding='utf-8')
