"""Draw the six original local search icons. Run manually with Pillow to regenerate."""
import json
from pathlib import Path
from PIL import Image, ImageDraw

ROOT = Path(__file__).resolve().parents[1] / 'src/main/resources/assets/craftov_enhancement'
INK, EDGE, SLATE = '#101e2a', '#628394', '#294353'
TEAL, LIGHT, GOLD = '#3adfc7', '#d0fff2', '#ffc65b'


def draw(name, frame):
    image = Image.new('RGBA', (32, 32))
    pen = ImageDraw.Draw(image)
    rect, line, oval = pen.rectangle, pen.line, pen.ellipse
    if name.startswith('ui/'):
        rect((1, 1, 30, 30), INK)
        rect((2, 2, 29, 29), '#172733')
        if name == 'ui/search_active':
            for x in (7, 13, 19, 25):
                line((x, 5, x, 26), SLATE)
                line((5, x, 26, x), SLATE)
            for x, dx in ((4, 1), (27, -1)):
                for y, dy in ((4, 1), (27, -1)):
                    line([(x+dx*5, y), (x, y), (x, y+dy*5)], TEAL, 2)
            oval((10, 9, 19, 18), INK, LIGHT, 2)
            line((18, 17, 23, 22), LIGHT, 3)
            y = 6 + frame
            for i, color in enumerate((TEAL, '#1d7c75', '#255352')):
                if y-i >= 6:
                    line((5, y-i, 26, y-i), color)
        elif name == 'ui/search_hidden':
            rect((4, 4, 27, 27), outline=SLATE)
            line([(11, 12), (11, 10), (13, 8), (18, 8), (20, 10), (20, 13),
                  (16, 17), (16, 19)], EDGE, 3)
            rect((15, 22, 17, 24), EDGE)
        else:
            rect((2, 2, 29, 29), outline=GOLD)
            rect((14, 6, 17, 14), GOLD)
            pen.polygon([(8, 13), (23, 13), (16, 21), (15, 21)], GOLD)
            line([(7, 20), (7, 24), (24, 24), (24, 20)], LIGHT, 2)
    elif name == 'quantum_cpu':
        for i in range(7, 27, 4):
            rect((i, 2, i+1, 29), GOLD)
            rect((2, i, 29, i+1), GOLD)
        rect((5, 5, 26, 26), INK, '#0d1119', 2)
        rect((7, 7, 24, 24), SLATE, TEAL)
        rect((10, 10, 21, 21), '#139989', LIGHT, 2)
        line((12, 17, 17, 12), TEAL, 2)
        line((15, 19, 19, 15), TEAL)
        rect((6, 25, 8, 26), GOLD)
    elif name == 'tape':
        pen.polygon([(18, 12), (28, 17), (29, 26), (19, 23)], '#ce782c', INK, 2)
        for y in range(8, 2, -1):
            oval((3, y, 25, y+19), '#d08430' if y > 3 else '#ffca63', INK if y in (3, 8) else None)
        oval((9, 8, 19, 17), '#a9c2c9', INK)
        oval((11, 11, 17, 16), INK)
        line((6, 10, 10, 6), '#fff3b6', 2)
        line((25, 18, 28, 19), GOLD, 2)
    else:
        for x, y in ((7, 7), (18, 10), (9, 16)):
            line((x-3, y+11, x+5, y+3), INK, 7)
            line((x-3, y+11, x+5, y+3), '#92b3c8', 4)
            for i in range(0, 7, 3):
                line((x-4+i, y+9-i, x-1+i, y+12-i), SLATE, 2)
            oval((x-1, y-4, x+10, y+6), '#d8e5ec', INK, 2)
            line((x+2, y-1, x+7, y+3), SLATE, 2)
    return image


def save(path, data):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(data, indent=2) + '\n')


def generate(name):
    model = 'craftov_enhancement:item/' + name
    save(ROOT / 'items' / (name + '.json'), {'model': {'type': 'minecraft:model', 'model': model}})
    save(ROOT / 'models/item' / (name + '.json'), {'parent': 'minecraft:item/generated', 'textures': {'layer0': model}})
    path = ROOT / 'textures/item' / (name + '.png')
    path.parent.mkdir(parents=True, exist_ok=True)
    frames = 20 if name == 'ui/search_active' else 1
    atlas = Image.new('RGBA', (32, 32 * frames))
    for frame in range(frames):
        atlas.paste(draw(name, frame), (0, frame*32))
    atlas.save(path)
    if frames > 1:
        save(path.with_suffix('.png.mcmeta'), {'animation': {'frametime': 1, 'interpolate': True}})


if __name__ == '__main__':
    for key in ('ui/search_active', 'ui/search_hidden', 'ui/info_take_all', 'tape', 'screws', 'quantum_cpu'):
        generate(key)
