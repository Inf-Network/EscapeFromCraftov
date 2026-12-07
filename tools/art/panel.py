"""Drawn dialog panels: the lobby terminal as one picture of tiles instead of rows of plain buttons.

A dialog's body text may use any font, and every piece of it can carry a click and a hover. So the
panel is text in the font craftov:panel: one tall glyph for the backdrop, one glyph per tile (its
art: label, icon, frame), and invisible spaces. The text widget draws 9 GUI px per line, so the
layout works in lines:

  line 0      the backdrop glyph alone; its top at the line's top, it reaches down over every line
  line k      for each tile whose first line is k: its glyph (it reaches down over its rows);
              for each tile that only covers line k: a space as wide, with the tile's click
  everywhere  spaces in the gaps, so that every line is exactly as wide as the backdrop (the widget
              centres each line by itself)

A click on any line inside a tile lands on that tile's glyph or one of its spaces, all carrying the
same click event. Java (gui/PanelLayout) reads the layout this writes (src/main/resources/ui/<id>.json)
and fills in the clicks and hovers; each tile has three glyphs: normal, next (the new-player guide's
next step, an amber frame) and dim (locked).

Images are drawn at 2x and the glyph height set in GUI px, so they stay sharp at GUI scale 2 and up.
A bitmap glyph's advance is its width in GUI px + 1; the art always reaches its right edge.
"""
import json
import os

from PIL import Image, ImageDraw, ImageFont

from px import rgb

HERE = os.path.dirname(os.path.abspath(__file__))
FONT_BOLD = os.path.join(HERE, 'fonts', 'jiangcheng', 'bold.ttf')
FONT_TEXT = os.path.join(HERE, 'fonts', 'jiangcheng', 'text.ttf')
S = 2  # image px per GUI px
LINE = 9

BG = rgb('#0D1014'); PANEL = rgb('#151A20'); RAISED = rgb('#1C222A'); EDGE = rgb('#2C333D')
ACCENT = rgb('#F2B544'); TEXT = rgb('#E9E5DA'); MUTED = rgb('#A4AAB3'); DIM = rgb('#69707A')

PAD = 6
GAP = 4
CONTENT = 382


def _row(line, lines, specs):
    """Tiles side by side over the full content width: specs are (id, label, icon, advance)."""
    out, x = [], PAD
    for tid, label, icon, adv in specs:
        out.append({'id': tid, 'label': label, 'icon': icon, 'x': x, 'adv': adv, 'line': line, 'lines': lines})
        x += adv + GAP
    assert x - GAP == PAD + CONTENT, (line, x - GAP)
    return out


TERMINAL = (
    [{'id': 'deploy', 'label': '开始行动', 'icon': 'icon_deploy', 'x': PAD, 'adv': 150, 'line': 1, 'lines': 6, 'hero': True,
      'sub': '选择地图 · 难度 · 出发'}]
    + [{'id': t, 'label': l, 'icon': i, 'x': PAD + 154 + c * 116, 'adv': 112, 'line': 1 + r * 3, 'lines': 3}
       for (t, l, i, c, r) in (('stash', '仓库', 'icon_stash', 0, 0), ('trader', '商人', 'icon_trader', 1, 0),
                               ('market', '交易行', 'icon_market', 0, 1), ('secure', '安全箱', 'icon_secure', 1, 1))]
    + _row(7, 3, [('range', '靶场', 'icon_target', 92), ('gunsmith', '改枪台', 'icon_gunsmith', 92),
                  ('preset', '配装方案', 'icon_preset', 92), ('operator', '干员', 'icon_operator', 94)])
    + _row(10, 3, [('tasks', '每日任务', 'icon_tasks', 92), ('season', '赛季通行证', 'icon_season', 92),
                   ('rank', '排位战绩', 'icon_rank', 92), ('collection', '收藏室', 'icon_collection', 94)])
    + _row(13, 3, [('hideout', '藏身处', 'icon_hideout', 92), ('escort', '护航大厅', 'icon_escort', 92),
                   ('bounty', '悬赏榜', 'icon_bounty', 92), ('skins', '外观', 'icon_skins', 94)])
    + _row(16, 3, [('party', '小队', None, 60), ('repair', '一键维修', None, 60), ('freekit', '免费补给', None, 60),
                   ('help', '操作说明', None, 60), ('briefing', '新手简报', None, 60), ('catalog', '军械库', None, 62)])
)
TERMINAL_LINES = 20  # line 0 and line 19 are the backdrop's margins

PANELS = {'terminal': (TERMINAL, TERMINAL_LINES)}


def _font(path, px):
    return ImageFont.truetype(path, px)


def _frame(d, w, h, color, width=S):
    d.rectangle([0, 0, w - 1, h - 1], outline=color, width=width)


def _brackets(d, w, h, color, arm):
    t = S
    for x0, y0, dx, dy in ((0, 0, 1, 1), (w - 1, 0, -1, 1), (0, h - 1, 1, -1), (w - 1, h - 1, -1, -1)):
        d.line([(x0, y0), (x0 + dx * arm, y0)], fill=color, width=t)
        d.line([(x0, y0), (x0, y0 + dy * arm)], fill=color, width=t)


def _gradient(img, top, bottom):
    w, h = img.size
    d = ImageDraw.Draw(img)
    for y in range(h):
        f = y / max(1, h - 1)
        d.line([(0, y), (w - 1, y)], fill=tuple(int(top[i] + (bottom[i] - top[i]) * f) for i in range(3)) + (255,))


def _icon(name, px):
    path = os.path.join(HERE, '..', '..', 'src', 'main', 'resources', 'pack', 'craftov', 'resourcepack', 'assets', 'craftov',
                        'textures', 'item', 'ui', name + '.png')
    icon = Image.open(path).convert('RGBA')
    return icon.resize((px, px), Image.NEAREST)


def tile(spec, variant, ui_icons=None):
    w = (spec['adv'] - 1) * S
    h = (spec['lines'] * LINE - 2) * S
    img = Image.new('RGBA', (w, h))
    hero = spec.get('hero')
    if hero:
        _gradient(img, rgb('#2A2112'), rgb('#141108'))
    else:
        _gradient(img, RAISED, PANEL)
    d = ImageDraw.Draw(img)
    if hero:
        # Hazard stripes along the foot, Craftov's deploy motif.
        for x in range(-h, w, 14):
            d.polygon([(x, h - 10), (x + 7, h - 10), (x + 17, h), (x + 10, h)], fill=(242, 181, 68, 60))
    edge = ACCENT if (variant == 'next' or hero) else EDGE
    _frame(d, w, h, edge, S * (2 if variant == 'next' else 1))
    _brackets(d, w, h, ACCENT if variant != 'dim' else DIM, 8 if not hero else 14)
    label = spec['label']
    if hero:
        icon = _icon(spec['icon'], 64)
        img.alpha_composite(icon, (w - 64 - 14, (h - 64) // 2 - 6))
        f = _font(FONT_BOLD, 34)
        d.text((16, 22), label, font=f, fill=ACCENT)
        d.text((18, 70), spec.get('sub', ''), font=_font(FONT_TEXT, 16), fill=MUTED)
    elif spec['icon']:
        icon = _icon(spec['icon'], 32)
        img.alpha_composite(icon, (8, (h - 32) // 2))
        f = _font(FONT_BOLD, 20)
        tw = d.textlength(label, font=f)
        d.text((48 + (w - 48 - 8 - tw) / 2, (h - 22) / 2 - 2), label, font=f, fill=TEXT)
    else:
        f = _font(FONT_BOLD, 18)
        tw = d.textlength(label, font=f)
        d.text(((w - tw) / 2, (h - 20) / 2 - 2), label, font=f, fill=TEXT)
    if variant == 'dim':
        px = img.load()
        for y in range(h):
            for x in range(w):
                r, g, b, a = px[x, y]
                v = int((r * 0.3 + g * 0.59 + b * 0.11) * 0.45)
                px[x, y] = (v, v, v + 4, a)
    # The art must reach the right edge, or the glyph's advance comes out short.
    for y in range(h):
        if img.getpixel((w - 1, y))[3] == 0:
            img.putpixel((w - 1, y), (*EDGE[:3], 255))
    return img


def backdrop(lines):
    """Drawn at 1x: at 2x it would be taller than a glyph may be (256 px)."""
    w = PAD + CONTENT + PAD
    h = lines * LINE
    img = Image.new('RGBA', (w, h), BG)
    d = ImageDraw.Draw(img)
    d.rectangle([0, 0, w - 1, h - 1], outline=EDGE, width=1)
    for x0, y0, dx, dy in ((0, 0, 1, 1), (w - 1, 0, -1, 1), (0, h - 1, 1, -1), (w - 1, h - 1, -1, -1)):
        d.line([(x0, y0), (x0 + dx * 11, y0)], fill=ACCENT, width=1)
        d.line([(x0, y0), (x0, y0 + dy * 11)], fill=ACCENT, width=1)
    d.line([(PAD, 3), (w - PAD, 3)], fill=(242, 181, 68, 90), width=1)
    return img


MAX = 256  # the largest glyph image the font atlas takes


class _Glyphs:
    """Font providers for images, each split into strips at most MAX px wide (narrower strips join
    up through a -1 space, since every strip's advance is its width + 1)."""

    def __init__(self, cv, save, code):
        self.cv, self.save, self.code = cv, save, code
        self.providers = []
        self.back = self.next_char()

    def next_char(self):
        c = chr(self.code)
        self.code += 1
        return c

    def add(self, name, img, gui_height, scale):
        w, h = img.size
        n = -(-w // MAX)
        step = -(-w // n)
        step += step % scale  # whole GUI px per strip
        out = []
        for i, x in enumerate(range(0, w, step)):
            strip = img.crop((x, 0, min(w, x + step), h))
            sname = name if n == 1 else '%s_%d' % (name, i)
            self.save(strip, os.path.join(self.cv, 'textures', 'font', 'panel', sname + '.png'))
            c = self.next_char()
            self.providers.append({'type': 'bitmap', 'file': 'craftov:font/panel/%s.png' % sname, 'height': gui_height,
                                   'ascent': 7, 'chars': [c]})
            out.append(c)
        return self.back.join(out)


def build(cv, resources, save, write_json, first=0xE300):
    """Writes the glyph images, the font craftov:panel and each panel's layout for Java."""
    glyphs = _Glyphs(cv, save, first)
    spaces = {}
    for bit in range(10):
        spaces[str(1 << bit)] = glyphs.next_char()
    advances = {c: int(n) for n, c in spaces.items()}
    advances[glyphs.back] = -1
    for pid, (tiles, lines) in PANELS.items():
        bg = glyphs.add(pid, backdrop(lines), lines * LINE, 1)
        tile_chars = {}
        for spec in tiles:
            tile_chars[spec['id']] = {v: glyphs.add('%s_%s_%s' % (pid, spec['id'], v), tile(spec, v), spec['lines'] * LINE - 2, S)
                                      for v in ('normal', 'next', 'dim')}
        width = PAD + CONTENT + PAD + 1
        layout_lines = []
        for k in range(1, lines):
            segs, x = [], 0
            for spec in sorted((t for t in tiles if t['line'] <= k < t['line'] + t['lines']), key=lambda t: t['x']):
                if spec['x'] > x:
                    segs.append({'pad': spec['x'] - x})
                segs.append({'tile': spec['id'], 'glyph': k == spec['line'], 'w': spec['adv']})
                x = spec['x'] + spec['adv']
            if width > x:
                segs.append({'pad': width - x})
            layout_lines.append(segs)
        write_json(os.path.join(resources, 'ui', pid + '.json'),
                   {'backdrop': bg, 'spaces': spaces, 'tiles': tile_chars, 'lines': layout_lines, 'width': width})
    write_json(os.path.join(cv, 'font', 'panel.json'), {'providers': [{'type': 'space', 'advances': advances}] + glyphs.providers})
