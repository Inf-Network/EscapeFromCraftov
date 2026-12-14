"""Drawn dialog panels: menus as one picture of tiles and cards instead of rows of plain buttons.

A dialog's body text may use any font, and every piece of it can carry a click and a hover. So a
panel is text: glyphs of the font craftov:panel for the backdrop, the tiles (label, icon, frame)
and the cards (a frame with a title, for live text), invisible spaces, and the live text itself in
the normal font. The text widget draws 9 GUI px per line, so the layout works in lines:

  line 0      the backdrop glyph alone; its top at the line's top, it reaches down over every line
  line k      for each tile or card whose first line is k: its glyph (it reaches down over its rows);
              for each one that only covers line k: a space as wide with its click, or, on a card's
              text row, the live text in vanilla's font (Java measures it with ui/fontwidth.json) and a space after it
  everywhere  spaces in the gaps, so that every line is exactly as wide as the backdrop (the widget
              centres each line by itself)

A click anywhere inside a tile lands on its glyph or one of its spaces, which carry the same click.
Java (gui/PanelLayout) reads the layouts this writes (src/main/resources/ui/<panel>.json) and fills
in the clicks, hovers and text. Each tile has a few glyphs: normal, next (selected, or the
new-player guide's next step: an amber frame), dim (locked), and for some ok (done, green frame)
or cancel (the start button turned into cancel).

Images are drawn at 2x and the glyph height set in GUI px, so they stay sharp at GUI scale 2 and
up; images wider than 256 px (the font atlas's limit) are split into strips. A bitmap glyph's
advance is its width in GUI px + 1, so the art always reaches its right edge.
"""
import hashlib
import os
from pathlib import Path

from fontTools.ttLib import TTFont
from PIL import Image, ImageDraw, ImageFont, ImageOps
import yaml

from px import rgb

HERE = os.path.dirname(os.path.abspath(__file__))
FONT_BOLD = os.path.join(HERE, 'fonts', 'jiangcheng', 'bold.ttf')
FONT_TEXT = os.path.join(HERE, 'fonts', 'jiangcheng', 'text.ttf')
UI = os.path.join(HERE, '..', '..', 'src', 'main', 'resources', 'pack', 'craftov', 'resourcepack', 'assets', 'craftov',
                  'textures', 'item', 'ui')
S = 2  # image px per GUI px
LINE = 9

BG = rgb('#0D1014'); PANEL = rgb('#151A20'); RAISED = rgb('#1C222A'); EDGE = rgb('#2C333D')
ACCENT = rgb('#F2B544'); TEXT = rgb('#E9E5DA'); MUTED = rgb('#A4AAB3'); DIM = rgb('#69707A')
OK = rgb('#7FD1AE'); DANGER = rgb('#E5484D')

PAD = 6
GAP = 4
CONTENT = 382
VARIANTS = ('normal', 'next', 'dim')


def _row(line, lines, specs, **extra):
    """Tiles side by side over the full content width: specs are (id, label, icon, advance)."""
    out, x = [], PAD
    for tid, label, icon, adv in specs:
        out.append(dict({'id': tid, 'label': label, 'icon': icon, 'x': x, 'adv': adv, 'line': line, 'lines': lines}, **extra))
        x += adv + GAP
    assert x - GAP == PAD + CONTENT, (line, x - GAP)
    return out


def _card(cid, x, adv, line, lines, title, icon=None, rows=(), text_x=8):
    """A frame with a title for live text: rows are line offsets (from the card's first line) of
    its text rows, which run from text_x GUI px in to 6 px short of its right side."""
    return {'id': cid, 'kind': 'card', 'label': title, 'icon': icon, 'x': x, 'adv': adv, 'line': line, 'lines': lines,
            'slot': {'dx': text_x, 'w': adv - text_x - 6, 'rows': list(rows)}, 'variants': ('normal',)}


TERMINAL = (
    [{'id': 'deploy', 'label': '开始行动', 'icon': 'icon_deploy', 'x': PAD, 'adv': 150, 'line': 1, 'lines': 6, 'kind': 'hero'}]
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

OPERATOR = (
    _row(1, 9, [('vanguard', '掠影', 'op_vanguard', 92), ('medic', '白鸮', 'op_medic', 92),
                ('recon', '听潮', 'op_recon', 92), ('engineer', '铁砧', 'op_engineer', 94)], kind='big')
    + [_card('info', PAD, CONTENT, 10, 4, '技能', 'icon_operator', rows=(1, 2), text_x=30)]
)
for _spec, _sub in zip(OPERATOR, ('突击', '支援', '侦察', '工程')):
    _spec['sub'] = _sub

DEPLOY = (
    [dict(t, kind='big') for t in _row(1, 6, [('training', '训练行动', 'icon_start', 92), ('rustport', '锈港', 'map_rustport', 92),
                                              ('chiyuan', '赤渊地热站', 'map_chiyuan', 92), ('proving', '试验场', 'map_proving', 94)])]
    + _row(7, 3, [('NORMAL', '常规', 'tier_normal', 125), ('CONFIDENTIAL', '机密', 'tier_confidential', 125),
                  ('SECRET', '绝密', 'tier_secret', 124)])
    + _row(10, 3, [('solo', '单人行动', 'icon_solo', 73), ('trio', '三人小队', 'icon_party', 73), ('ranked', '排位赛', 'icon_rank', 73),
                   ('fill', '自动补位', 'icon_fill', 73), ('insure', '装备保险', 'icon_secure', 74)])
    + [_card('info', PAD, 230, 13, 5, '出发前', 'icon_value', rows=(1, 2, 3), text_x=8),
       {'id': 'start', 'label': '开始匹配', 'icon': 'icon_deploy', 'x': PAD + 234, 'adv': 148, 'line': 13, 'lines': 5,
        'kind': 'hero', 'variants': ('normal', 'cancel', 'dim'),
        'alt': {'cancel': {'label': '取消匹配', 'icon': 'icon_cancel'}}}]
)

TASKS = [t for i in range(3) for t in (
    dict(_card('task%d' % i, PAD, 318, 1 + i * 4, 4, '任务 %d' % (i + 1), 'icon_tasks', rows=(1, 2), text_x=30),
         variants=('normal', 'ok')),
    {'id': 'swap%d' % i, 'label': '更换', 'icon': None, 'x': PAD + 322, 'adv': 60, 'line': 1 + i * 4, 'lines': 4})] + [
    _card('info', PAD, CONTENT, 13, 3, '说明', None, rows=(1,), text_x=8)]

RANK = [
    _card('me', PAD, CONTENT, 1, 4, '我的战绩', 'icon_rank', rows=(1, 2), text_x=30),
    _card('top', PAD, 189, 5, 10, '排位榜', None, rows=range(1, 9), text_x=8),
    _card('rich', PAD + 193, 189, 5, 10, '收益榜', None, rows=range(1, 9), text_x=8),
    _card('reports', PAD, CONTENT, 15, 7, '最近行动', None, rows=range(1, 6), text_x=8),
]

RAID = [
    _card('wounds', PAD, 189, 1, 5, '伤势', 'body_chest', rows=(1, 2, 3), text_x=8),
    _card('squad', PAD + 193, 189, 1, 5, '小队', 'icon_party', rows=(1, 2, 3), text_x=8),
    _card('extracts', PAD, CONTENT, 6, 7, '撤离点', 'icon_map', rows=range(1, 6), text_x=8),
] + _row(13, 3, [('health', '伤势详情', None, 51), ('secure', '安全箱', None, 51), ('gunsmith', '改枪台', None, 51),
                 ('skill', '干员技能', None, 51), ('tasks', '每日任务', None, 51), ('catalog', '军械库', None, 51),
                 ('surrender', '放弃行动', None, 52)])
RAID[-1]['danger'] = True

# Reuse a single set of status glyphs for every cell. Names, amounts and click actions stay live.
SEASON = [_card('info', PAD, CONTENT, 1, 3, '赛季进度', 'icon_season', rows=(1,), text_x=30)] + [
    dict(_card('tier%d' % i, PAD + (i % 2) * 193, 189, 4 + (i // 2) * 3, 3,
               '未解锁', 'icon_secure', rows=(1,), text_x=30),
         art='tier', variants=('normal', 'next', 'ok'),
         alt={'next': {'label': '点击领取', 'icon': 'icon_season'},
              'ok': {'label': '已领取', 'icon': 'icon_mail'}})
    for i in range(8)]


def collection_cards(resources):
    with open(os.path.join(resources, 'items.yml'), encoding='utf-8') as source:
        items = yaml.safe_load(source)['items']
    # Index the art by item id, not YAML order. Custom catalogues can fall back to the generic badge.
    icons = {}
    for key, item in items.items():
        if item['category'] == 'COLLECTIBLE' and os.path.isfile(os.path.join(UI, '..', 'gui', key + '.png')):
            icons[key] = {'icon': '../gui/' + key, 'muted_icon': True}
            icons['found_' + key] = {'icon': '../gui/' + key, 'label': '已收录', 'found': True}
    icons['ok'] = {'label': '已收录'}
    entries = [dict(_card('item%d' % i, PAD + (i % 3) * 129, 124, 1 + (i // 3) * 3, 3,
                          '未收录', 'icon_collection', rows=(1,), text_x=30),
                    art='item', variants=('normal', *icons), alt=icons) for i in range(13)]
    entries.append(_card('info', PAD + 129, 253, 13, 3, '收藏进度', rows=(1,)))
    for i, threshold in enumerate((25, 50, 75, 100)):
        entries.append(dict(_card('goal%d' % i, PAD + i * 96, 94, 16, 3, '%d%%' % threshold, rows=(1,)),
                            variants=('normal', 'ok'), alt={'ok': {'label': '%d%%   已领取' % threshold}}))
    return entries


PANELS = {'terminal': (TERMINAL, 20), 'operator': (OPERATOR, 15), 'deploy': (DEPLOY, 19), 'tasks': (TASKS, 17),
          'rank': (RANK, 23), 'raid': (RAID, 17)}


# A vanilla client can have just 320 logical pixels across and does not advertise its
# GUI scale. Leave 20 for a centred scrollbar, 8 for widget padding and 4 for rounding.
COMPACT_CONTENT = 272


def compact_layout(pid, tiles, lines):
    """Reflow the same actions, keeping each slot and every row of its hit area together."""
    result = []
    for original in tiles:
        t = dict(original, compact=True)
        x = original['x'] - PAD
        left = round(x * COMPACT_CONTENT / CONTENT)
        right = round((x + original['adv']) * COMPACT_CONTENT / CONTENT)
        t.update(x=PAD + left, adv=right - left)
        if pid == 'terminal':
            # Shorten the top and bottom groups so the last row is visible at 320 x 240.
            if t['id'] in ('deploy', 'market', 'secure') or t['line'] == 16:
                t['lines'] -= 1
            if t['line'] >= 7:
                t['line'] -= 1
        elif pid == 'deploy':
            if t['line'] == 1:
                t['lines'] -= 1
            else:
                if t['line'] == 10:
                    t['icon'] = None
                t['line'] -= 1
        elif pid == 'operator' and t['id'] == 'info':
            t.update(lines=5, slot=dict(t['slot'], rows=[1, 2, 3]))
        elif pid == 'raid' and t['line'] == 13:
            # Seven labels cannot share a row at this width.
            i = sum(t['line'] == 13 for t in tiles[:len(result)])
            columns = 4 if i < 4 else 3
            cell = (COMPACT_CONTENT + 4) // columns
            t.update(x=PAD + (i if i < 4 else i - 4) * cell, adv=cell - 4, line=13 if i < 4 else 16)
        elif pid == 'season' and t.get('art') == 'tier':
            # Use the left margin for the live name on the row below the tier title.
            t['slot'] = dict(t['slot'], dx=3)
        if 'slot' in t:
            t['slot'] = dict(t['slot'], w=t['adv'] - t['slot']['dx'] - 3)
        result.append(t)
    return result, {'terminal': 18, 'deploy': 18, 'operator': 16, 'raid': 20}.get(pid, lines)


def _font(path, px):
    return ImageFont.truetype(path, px)


_BOLD_CMAP = None


def _bold(text, px):
    """The heavy face, or the regular one for a label with characters the heavy subset lacks."""
    global _BOLD_CMAP
    if _BOLD_CMAP is None:
        _BOLD_CMAP = set(TTFont(FONT_BOLD).getBestCmap())
    return _font(FONT_BOLD if all(ord(c) in _BOLD_CMAP for c in text) else FONT_TEXT, px)


def _frame(d, w, h, color, width=S):
    d.rectangle([0, 0, w - 1, h - 1], outline=color, width=width)


def _brackets(d, w, h, color, arm):
    for x0, y0, dx, dy in ((0, 0, 1, 1), (w - 1, 0, -1, 1), (0, h - 1, 1, -1), (w - 1, h - 1, -1, -1)):
        d.line([(x0, y0), (x0 + dx * arm, y0)], fill=color, width=S)
        d.line([(x0, y0), (x0, y0 + dy * arm)], fill=color, width=S)


def _gradient(img, top, bottom):
    w, h = img.size
    d = ImageDraw.Draw(img)
    for y in range(h):
        f = y / max(1, h - 1)
        d.line([(0, y), (w - 1, y)], fill=tuple(int(top[i] + (bottom[i] - top[i]) * f) for i in range(3)) + (255,))


def _icon(name, px):
    return Image.open(os.path.join(UI, name + '.png')).convert('RGBA').resize((px, px), Image.NEAREST)


def _centered(d, w, y, text, font, fill):
    d.text(((w - d.textlength(text, font=font)) / 2, y), text, font=font, fill=fill)


def tile(spec, variant, inset=False):
    spec = dict(spec, **spec.get('alt', {}).get(variant, {}))
    if spec.get('found'):
        variant = 'ok'
    kind = spec.get('kind', 'tile')
    w = (spec['adv'] - 1) * S
    h = (spec['lines'] * LINE - 2) * S
    img = Image.new('RGBA', (w, h))
    hero = kind == 'hero'
    danger = variant == 'cancel' or spec.get('danger')
    if hero:
        _gradient(img, rgb('#3A1416') if danger else rgb('#2A2112'), rgb('#160A0A') if danger else rgb('#141108'))
    elif kind == 'card':
        _gradient(img, PANEL, rgb('#11151A'))
    else:
        _gradient(img, RAISED, PANEL)
    d = ImageDraw.Draw(img)
    tone = DANGER if danger else ACCENT
    if hero:
        for x in range(-h, w, 14):
            d.polygon([(x, h - 10), (x + 7, h - 10), (x + 17, h), (x + 10, h)], fill=tone[:3] + (60,))
    edge = {'next': ACCENT, 'ok': OK, 'cancel': DANGER}.get(variant, tone if hero else EDGE)
    highlight = variant in ('next', 'ok')
    _frame(d, w, h, edge, S * (2 if highlight and not inset else 1))
    if inset and highlight:
        d.rectangle((0, 0, 2 * S, h - 1), fill=edge)
    if kind != 'card':
        _brackets(d, w, h, DIM if variant == 'dim' else (OK if variant == 'ok' else tone), 14 if hero else 8)
    label = spec['label']
    if hero:
        side = 48 if spec.get('compact') else 64
        icon = _icon(spec['icon'], side)
        img.alpha_composite(icon, (w - side - 12, (h - side) // 2 - 4))
        size = 27 if spec.get('compact') else 34 if spec['adv'] > 149 else 28
        if spec.get('sub'):
            d.text((16, h // 2 - size - 4), label, font=_bold(label, size), fill=tone)
            d.text((18, h // 2 + 10), spec['sub'], font=_font(FONT_TEXT, 16), fill=MUTED)
        else:
            d.text((16, (h - size) // 2 - 6), label, font=_bold(label, size), fill=tone)
    elif kind == 'big':
        isz, top = (64, 12) if h >= 150 else (42, 7) if h < 100 else (48, 12)
        img.alpha_composite(_icon(spec['icon'], isz), ((w - isz) // 2, top))
        f = _bold(label, 22 if len(label) <= 4 else 18)
        _centered(d, w, top + isz + 4, label, f, TEXT if variant != 'next' else ACCENT)
        if spec.get('sub'):
            _centered(d, w, top + isz + 32, spec['sub'], _font(FONT_TEXT, 15), MUTED)
        if variant == 'next':
            d.polygon([(w - 2, 2), (w - 34, 2), (w - 2, 34)], fill=ACCENT)
    elif kind == 'card':
        x = 10
        if spec.get('icon') and spec['slot']['dx'] >= 30:  # the icon only where the text starts right of it
            icon = _icon(spec['icon'], 32)
            if spec.get('muted_icon'):
                toned = ImageOps.colorize(ImageOps.grayscale(icon), '#344351', '#CAD5DE')
                toned.putalpha(icon.getchannel('A'))
                icon = toned
            img.alpha_composite(icon, (10, 8))
            x = 50
        # In compact reward cards leave space above the status for the highlighted frame.
        y = 4 if inset else 0
        if inset:
            x = spec['slot']['dx'] * S
        font = _bold(label, 12 if inset else 13)
        d.text((x, y), label, font=font, fill=OK if variant == 'ok' else ACCENT)
        if spec['slot']['dx'] < 30:
            d.line([(x + d.textlength(label, font=font) + 6, y + 8), (w - 10, y + 8)], fill=EDGE, width=1)
    elif spec['icon']:
        isz = 26 if spec.get('compact') else 32
        img.alpha_composite(_icon(spec['icon'], isz), (8, (h - isz) // 2))
        start = isz + 16
        size = min(20, (w - start - 8) // len(label)) if spec.get('compact') else 20 if len(label) <= 4 else 17
        f = _bold(label, size)
        tw = d.textlength(label, font=f)
        d.text((start + (w - start - 8 - tw) / 2, (h - 22) / 2 - 2), label, font=f, fill=ACCENT if variant == 'next' else TEXT)
    else:
        f = _bold(label, 18 if w > 110 else 16)
        _centered(d, w, (h - 20) / 2 - 2, label, f, DANGER if danger else TEXT)
    if variant == 'dim':
        px = img.load()
        for y in range(h):
            for x in range(w):
                r, g, b, a = px[x, y]
                v = int((r * 0.3 + g * 0.59 + b * 0.11) * 0.45)
                px[x, y] = (v, v, v + 4, a)
    for y in range(h):  # the art must reach the right edge, or the glyph's advance comes out short
        if img.getpixel((w - 1, y))[3] == 0:
            img.putpixel((w - 1, y), (*EDGE[:3], 255))
    return img


def backdrop(lines, content=CONTENT):
    """Drawn at 1x: at 2x it would be taller than a glyph may be (256 px)."""
    w = PAD + content + PAD
    h = lines * LINE
    img = Image.new('RGBA', (w, h), BG)
    d = ImageDraw.Draw(img)
    d.rectangle([0, 0, w - 1, h - 1], outline=EDGE, width=1)
    for x0, y0, dx, dy in ((0, 0, 1, 1), (w - 1, 0, -1, 1), (0, h - 1, 1, -1), (w - 1, h - 1, -1, -1)):
        d.line([(x0, y0), (x0 + dx * 11, y0)], fill=ACCENT, width=1)
        d.line([(x0, y0), (x0, y0 + dy * 11)], fill=ACCENT, width=1)
    d.line([(PAD, 3), (w - PAD, 3)], fill=(242, 181, 68, 90), width=1)
    return img


MAX = 256  # the widest glyph image the font atlas takes


class _Glyphs:
    """Font providers for images, each split into strips at most MAX px wide (the strips join up
    through a -1 space, since every strip's advance is its width + 1)."""

    def __init__(self, cv, save, code):
        self.cv, self.save, self.code = cv, save, code
        self.providers = []
        self.sheets = {}
        self.back = self.next_char()

    def next_char(self):
        c = chr(self.code)
        self.code += 1
        return c

    def add(self, name, img, gui_height, scale):
        w, h = img.size
        assert h <= MAX, (name, h)
        n = -(-w // MAX)
        step = -(-w // n)
        step += step % scale  # whole GUI px per strip
        out = []
        for i, x in enumerate(range(0, w, step)):
            strip = img.crop((x, 0, min(w, x + step), h))
            sname = name if n == 1 else '%s_%d' % (name, i)
            c = self.next_char()
            if name.startswith('compact_'):
                # Glyphs may share a sheet. Vanilla measures the last nontransparent column
                # in each cell, so padding a narrower strip on the right keeps its advance.
                self.sheets.setdefault((h, gui_height), []).append((c, strip))
                out.append(c)
                continue
            self.save(strip, os.path.join(self.cv, 'textures', 'font', 'panel', sname + '.png'))
            self.providers.append({'type': 'bitmap', 'file': 'craftov:font/panel/%s.png' % sname, 'height': gui_height,
                                   'ascent': 7, 'chars': [c]})
            out.append(c)
        return self.back.join(out)

    def save_sheets(self):
        for (height, gui_height), entries in self.sheets.items():
            width = max(strip.width for _, strip in entries)
            columns = min(len(entries), 2048 // width)
            rows = -(-len(entries) // columns)
            sheet = Image.new('RGBA', (columns * width, rows * height))
            chars = []
            for row in range(rows):
                cells = entries[row * columns:(row + 1) * columns]
                for col, (_, strip) in enumerate(cells):
                    sheet.paste(strip, (col * width, row * height))
                chars.append(''.join(c for c, _ in cells).ljust(columns, '\0'))
            name = 'compact_%d_%d.png' % (height, gui_height)
            self.save(sheet, os.path.join(self.cv, 'textures', 'font', 'panel', name))
            self.providers.append({'type': 'bitmap', 'file': 'craftov:font/panel/' + name, 'height': gui_height,
                                   'ascent': 7, 'chars': chars})


def font_widths():
    """Vanilla's text widths in GUI px (tools/art/vanilla_widths.json, read off the 1.21.11 client's
    bitmap fonts), so Java can measure live text; hanzi and the rest come from unifont, 9 px."""
    import json
    with open(os.path.join(HERE, 'vanilla_widths.json'), encoding='utf-8') as f:
        table = json.load(f)['widths']
    # The currency symbol is a narrow Unifont glyph, not a full-width hanzi.
    table['◈'] = 4
    return {'default': 9.0, 'widths': {c: float(w) for c, w in table.items() if w != 9}}


def _segments(spec, k):
    """The pieces of a tile or card on line k (not its first)."""
    slot = spec.get('slot')
    off = k - spec['line']
    if slot and off in slot['rows']:
        rest = spec['adv'] - slot['dx'] - slot['w']
        return [{'tile': spec['id'], 'w': slot['dx']},
                {'tile': spec['id'], 'slot': slot['rows'].index(off), 'w': slot['w']},
                {'tile': spec['id'], 'w': rest}]
    return [{'tile': spec['id'], 'w': spec['adv']}]


def build(cv, resources, save, write_json, first=0xE300):
    """Writes the glyph images, the font craftov:panel, each panel's layout and the text widths."""
    glyphs = _Glyphs(cv, save, first)
    spaces = {}
    for bit in range(10):
        spaces[str(1 << bit)] = glyphs.next_char()
    advances = {c: int(n) for n, c in spaces.items()}
    advances[glyphs.back] = -1
    # Append only: old panels must keep their original code points.
    panels = {**PANELS, 'season': (SEASON, 17), 'collection': (collection_cards(resources), 20)}
    reward_files = ['font/panel.json']
    compact = {'terminal', 'operator', 'deploy', 'raid', 'tasks', 'season', 'collection'}
    panels.update({'compact_' + pid: compact_layout(pid, *panels[pid]) for pid in list(panels) if pid in compact})
    for pid, (tiles, lines) in panels.items():
        narrow = pid.startswith('compact_')
        content = COMPACT_CONTENT if narrow else CONTENT
        width = PAD + content + PAD + 1
        start = len(glyphs.providers)
        reward = pid.removeprefix('compact_') in ('tasks', 'season', 'collection')
        bg = glyphs.add(pid, backdrop(lines, content), lines * LINE, 1)
        tile_chars, artwork = {}, {}
        for spec in tiles:
            art = spec.get('art', spec['id'])
            if art not in artwork:
                inset = reward and spec.get('kind') == 'card'
                artwork[art] = {v: glyphs.add(('%s_%s_%s' % (pid, art, v)).lower(), tile(spec, v, inset),
                                              spec['lines'] * LINE - 2, S) for v in spec.get('variants', VARIANTS)}
            tile_chars[spec['id']] = artwork[art]
        if reward and not narrow:
            reward_files.extend('textures/' + provider['file'].removeprefix('craftov:')
                                for provider in glyphs.providers[start:])
        layout_lines = []
        for k in range(1, lines):
            segs, x = [], 0
            for spec in sorted((t for t in tiles if t['line'] <= k < t['line'] + t['lines']), key=lambda t: t['x']):
                assert x <= spec['x'] and spec['x'] + spec['adv'] <= width, (pid, k, spec['id'])
                if spec['x'] > x:
                    segs.append({'pad': spec['x'] - x})
                if k == spec['line']:
                    segs.append({'tile': spec['id'], 'glyph': True})
                else:
                    segs.extend(_segments(spec, k))
                x = spec['x'] + spec['adv']
            if width > x:
                segs.append({'pad': width - x})
            layout_lines.append(segs)
        write_json(os.path.join(resources, 'ui', pid + '.json'),
                   {'backdrop': bg, 'spaces': spaces, 'tiles': tile_chars, 'lines': layout_lines, 'width': width})
    start = len(glyphs.providers)
    glyphs.save_sheets()
    reward_files.extend('textures/' + provider['file'].removeprefix('craftov:') for provider in glyphs.providers[start:])
    write_json(os.path.join(resources, 'ui', 'fontwidth.json'), font_widths())
    write_json(os.path.join(cv, 'font', 'panel.json'), {'providers': [{'type': 'space', 'advances': advances}] + glyphs.providers})
    # The server carries the expected hashes independently of any client ZIP it is asked to host.
    write_json(os.path.join(resources, 'ui', 'reward-panels.json'),
               {'assets/craftov/' + name: hashlib.sha256((Path(cv) / name).read_bytes()).hexdigest()
                for name in reward_files})
