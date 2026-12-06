"""Images used by the BetterHud layout, in the design palette (palette.py)."""
from PIL import Image, ImageDraw
import palette as PAL
from px import rgb, shade

BG = rgb(PAL.PANEL, 190)
ACCENT = rgb(PAL.ACCENT)


def panel(w, h, accent=ACCENT, side='left', top=True):
    """A translucent panel with a hairline top edge and the amber tick on the outer side. Without the
    top edge it continues the panel above it (the alert banner's second and third rows)."""
    img = Image.new('RGBA', (w, h), BG)
    d = ImageDraw.Draw(img)
    if top:
        d.line([(0, 0), (w - 1, 0)], fill=rgb(PAL.LINE, 230))
    if side == 'left':
        d.rectangle([0, 1 if top else 0, 1, h - 1], fill=accent)
    else:
        d.rectangle([w - 2, 1, w - 1, h - 1], fill=accent)
    return img


def band(w, h, accent=ACCENT):
    """A darker strip with a coloured top edge, behind the interaction prompt."""
    img = Image.new('RGBA', (w, h), rgb(PAL.BG, 215))
    d = ImageDraw.Draw(img)
    d.line([(0, 0), (w - 1, 0)], fill=accent)
    d.line([(0, h - 1), (w - 1, h - 1)], fill=rgb(PAL.LINE, 230))
    return img


def feed_band(w, h):
    """Behind a kill feed row (#217): the text's outline alone vanished on a bright sky. Dark, fading out
    toward the left over its first quarter (the rows are right-aligned and most are shorter than the band),
    with a 1 px line on the right edge."""
    img = Image.new('RGBA', (w, h), (0, 0, 0, 0))
    base = rgb(PAL.BG)
    fade = max(1, w // 4)
    for x in range(w):
        a = int(190 * min(1.0, x / fade))
        for y in range(h):
            img.putpixel((x, y), (base[0], base[1], base[2], a))
    d = ImageDraw.Draw(img)
    d.line([(w - 1, 0), (w - 1, h - 1)], fill=rgb(PAL.LINE, 230))
    return img


def icon(kind, size=9):
    """9x9 status icons for the vitals panel: bleeding, heavy bleeding, fracture, painkiller, and the
    tiny helmet and vest marks in front of the armour bars."""
    img = Image.new('RGBA', (size, size), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    red, dark, amber, ok = rgb(PAL.DANGER), rgb('#A3242A'), rgb(PAL.ACCENT), rgb(PAL.OK)
    if kind == 'bleed':
        d.polygon([(4, 0), (7, 5), (4, 8), (1, 5)], fill=red)
        d.ellipse([1, 3, 7, 8], fill=red)
    elif kind == 'heavy':
        for x in (0, 4):
            d.polygon([(x + 2, 0), (x + 4, 4), (x + 2, 6), (x, 4)], fill=dark)
            d.ellipse([x, 3, x + 4, 7], fill=red)
    elif kind == 'fracture':
        d.line([(1, 7), (3, 4), (5, 5), (7, 1)], fill=amber, width=2)
    elif kind == 'pain':
        d.rounded_rectangle([0, 2, 8, 6], 2, fill=ok)
        d.rectangle([4, 2, 8, 6], fill=rgb(PAL.TEXT))
    return img


def bar(w, h, color, empty=False):
    img = Image.new('RGBA', (w, h), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    if empty:
        d.rectangle([0, 0, w - 1, h - 1], fill=(255, 255, 255, 38))
        return img
    for x in range(w):
        t = x / max(1, w - 1)
        c = shade(color, 0.85 + 0.3 * t)
        d.line([(x, 0), (x, h - 1)], fill=c)
    d.line([(0, 0), (w - 1, 0)], fill=shade(color, 1.4))
    return img


def track(w, h):
    """A bar's dark groove with a one-pixel rim: (w + 2) x (h + 2), the bar drawn 1 px in."""
    img = Image.new('RGBA', (w + 2, h + 2), rgb(PAL.BG, 200))
    d = ImageDraw.Draw(img)
    d.rectangle([1, 1, w, h], fill=(255, 255, 255, 38))
    return img


def marker(color, size=15, thick=2, gap=3):
    img = Image.new('RGBA', (size, size), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    m = size - 1
    d.line([(0, 0), (m // 2 - gap, m // 2 - gap)], fill=color, width=thick)
    d.line([(m, 0), (m // 2 + gap, m // 2 - gap)], fill=color, width=thick)
    d.line([(0, m), (m // 2 - gap, m // 2 + gap)], fill=color, width=thick)
    d.line([(m, m), (m // 2 + gap, m // 2 + gap)], fill=color, width=thick)
    return img


# Crosshair gaps in GUI pixels, narrowest first: HudData.CROSSHAIR_GAPS has the same list (the HUD picks
# one by the cone of the next shot, hud.crosshair.pixels-per-degree). One more picture after them is the
# dot alone, without a gun. Steps of one pixel where a pistol's or a sneaking rifleman's cone sits, wider
# ones up to a sniper rifle on the move.
CROSSHAIR_GAPS = [3, 4, 5, 6, 7, 8, 10, 12, 14, 16, 19, 22, 26, 30, 35, 40]
CROSSHAIR_ARM = 5
CROSSHAIR_SIZE = 2 * (CROSSHAIR_GAPS[-1] + CROSSHAIR_ARM) + 1 + 2   # the widest one, outline included: every picture is this big

CROSSHAIR_COLOR = (240, 240, 240, 235)
CROSSHAIR_EDGE = (0, 0, 0, 150)


def crosshair(gap, arm=CROSSHAIR_ARM):
    """Four arms `gap` pixels out from a centre dot, each `arm` long, all one pixel wide with a dark
    outline so they read on sky, snow and grey concrete alike. The vanilla crosshair is cleared
    (vanilla_crosshair): this is the only one."""
    n = CROSSHAIR_SIZE
    c = n // 2
    img = Image.new('RGBA', (n, n), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    boxes = [(c, c, c, c)]
    if gap:
        boxes += [(c - gap - arm + 1, c, c - gap, c), (c + gap, c, c + gap + arm - 1, c),
                  (c, c - gap - arm + 1, c, c - gap), (c, c + gap, c, c + gap + arm - 1)]
    for x0, y0, x1, y1 in boxes:
        d.rectangle([x0 - 1, y0 - 1, x1 + 1, y1 + 1], fill=CROSSHAIR_EDGE)
    for x0, y0, x1, y1 in boxes:
        d.rectangle([x0, y0, x1, y1], fill=CROSSHAIR_COLOR)
    return pin_corners(img)


def pin_corners(img):
    """BetterHud trims fully transparent rows off an image, so pictures of one size with smaller
    content would sit lower or higher: a barely visible pixel in each corner keeps the whole canvas."""
    w, h = img.size
    for x, y in ((0, 0), (w - 1, 0), (0, h - 1), (w - 1, h - 1)):
        img.putpixel((x, y), (0, 0, 0, 2))
    return img


def dot_crosshair():
    """The crosshair without a gun: the outlined dot alone, for doors, boxes and the knife."""
    return crosshair(0)


def vanilla_crosshair():
    """The vanilla crosshair sprite (15x15), cleared: the client draws it over the camera overlay and
    the held item, where even a single inverted dot covered a red dot's 4-pixel reticle. Craftov's
    crosshair is a HUD of its own (craftov_crosshair), drawn at the hip and hidden while aiming, when
    the sights are the aim point."""
    return Image.new('RGBA', (15, 15), (0, 0, 0, 0))


def knock_marker(color, size=19, ring=2, inner=3, outer=5):
    """
    The knock-down marker: a ring around a small cross, so it reads apart at a glance from the plain
    hit and headshot crosses and from the bold red kill cross.
    """
    img = Image.new('RGBA', (size, size), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    d.ellipse([0, 0, size - 1, size - 1], outline=color, width=ring)
    c = size // 2
    for sx in (-1, 1):
        for sy in (-1, 1):
            d.line([(c + sx * inner, c + sy * inner), (c + sx * outer, c + sy * outer)], fill=color, width=2)
    return img


# Compass letters (#192): the rounded text face of the rest of the HUD, drawn at COMPASS_K texels per
# GUI pixel and shown at 1 / COMPASS_K (the compass's scale), like the HUD's text sheet.
# The cardinals are a 13 px em (9.6 px capitals, the old pixel letters were 10), the others the HUD
# text's 9 px em. A soft dark rim keeps them readable against a bright sky.
COMPASS_K = 4
COMPASS_COLOR = (235, 230, 215, 255)


def compass_art(img, k=COMPASS_K):
    """A compass picture drawn at one texel per GUI pixel, each pixel blown up to k x k."""
    return img.resize((img.width * k, img.height * k), Image.NEAREST)


def compass_letter(text, color=COMPASS_COLOR, em=9, k=COMPASS_K):
    from PIL import ImageFilter, ImageFont
    import textfont
    font = ImageFont.truetype(textfont.OUT, em * k)
    left, top, right, bottom = font.getbbox(text, anchor='ls')
    pad = k
    # Whole GUI pixels on both sides, so the client scales the picture by exactly 1 / k.
    w = -(-(right - left + 2 * pad) // k) * k
    h = -(-(bottom - top + 2 * pad) // k) * k
    mask = Image.new('L', (w, h), 0)
    ImageDraw.Draw(mask).text(((w - (right - left)) // 2 - left, (h - (bottom - top)) // 2 - top), text,
                              font=font, fill=255, anchor='ls')
    rim = mask.filter(ImageFilter.MaxFilter(2 * (k // 2) + 1)).point(lambda a: a * 110 // 255)
    img = Image.new('RGBA', (w, h), (12, 14, 18, 0))
    img.putalpha(rim)
    img.alpha_composite(Image.composite(Image.new('RGBA', (w, h), color), Image.new('RGBA', (w, h), (0, 0, 0, 0)), mask))
    # BetterHud trims fully transparent edges; two all but invisible corners keep the whole-pixel size.
    img.putpixel((0, 0), (12, 14, 18, 1))
    img.putpixel((w - 1, h - 1), (12, 14, 18, 1))
    return img


def tick(h=6, color=(235, 230, 215, 140)):
    img = Image.new('RGBA', (1, h), color)
    return img


def diamond(color, size=9):
    img = Image.new('RGBA', (size, size), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    m = size // 2
    d.polygon([(m, 0), (size - 1, m), (m, size - 1), (0, m)], fill=color)
    d.polygon([(m, 2), (size - 3, m), (m, size - 3), (2, m)], fill=shade(color, 1.35))
    return img


def pointer(color=ACCENT):
    img = Image.new('RGBA', (7, 5), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    d.polygon([(0, 0), (6, 0), (3, 4)], fill=color)
    return img


# Front-view body figure for the vitals panel: each part is its own full-size layer so BetterHud can
# colour them independently. The character's right side is drawn on the viewer's left.
BODY_W, BODY_H = 16, 34
BODY_PARTS = {
    'head': ('ellipse', 5, 0, 10, 5),
    'chest': ('rect', 5, 7, 10, 12),
    'stomach': ('rect', 5, 13, 10, 17),
    'right_arm': ('rect', 2, 7, 3, 17),
    'left_arm': ('rect', 12, 7, 13, 17),
    'right_leg': ('rect', 5, 19, 7, 33),
    'left_leg': ('rect', 8, 19, 10, 33),
}
BODY_STATES = ['#7E848C', '#FF8A80', '#FF2D2D', '#FFB74D', '#FF6B3D']


def body_part(part, state):
    img = Image.new('RGBA', (BODY_W, BODY_H), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    kind, x0, y0, x1, y1 = BODY_PARTS[part]
    fill = rgb(BODY_STATES[state], 210 if state == 0 else 255)
    edge = shade(fill, 0.55)
    if kind == 'ellipse':
        d.ellipse([x0, y0, x1, y1], fill=fill, outline=edge)
    else:
        d.rectangle([x0, y0, x1, y1], fill=fill, outline=edge)
    # BetterHud crops transparent borders off single images, which would slide every part to the
    # same corner; a barely-there pixel in two corners keeps the layer full size (the HUD shader
    # discards anything under 10% alpha, so they never show).
    img.putpixel((0, 0), (0, 0, 0, 1))
    img.putpixel((BODY_W - 1, BODY_H - 1), (0, 0, 0, 1))
    return img


def damage_arc(index, size=96, radius=38, width=7, span=36):
    """Hit-direction marker: a red arc on a ring around the crosshair, index 0 = front, clockwise in 45s."""
    import math
    img = Image.new('RGBA', (size * 4, size * 4), (0, 0, 0, 0))
    px = img.load()
    c = size * 2
    centre = math.radians(index * 45 - 90)
    for y in range(size * 4):
        for x in range(size * 4):
            dx, dy = (x - c) / 4, (y - c) / 4
            r = math.hypot(dx, dy)
            if abs(r - radius) > width / 2:
                continue
            a = math.atan2(dy, dx) - centre
            a = (a + math.pi) % (2 * math.pi) - math.pi
            t = abs(math.degrees(a)) / (span / 2)
            if t > 1:
                continue
            alpha = (1 - t ** 2) * (1 - (abs(r - radius) / (width / 2)) ** 3)
            px[x, y] = (255, 77, 64, int(235 * alpha))
    return img.resize((size, size), Image.LANCZOS)
