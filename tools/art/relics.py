"""3D models for the showpiece collectibles (the ones on the lobby collection's pedestals).

Their 32x32 icons, extruded by item/generated, looked crude as statues on a pedestal (owner,
12-07), so here each is built from cuboid elements, every face painted with one cell of a small
palette texture (relic_palette.png, 4x4 cells of 4x4 pixels). The inventory keeps the icon (the
item definition's gui case); in hand, on the ground and in a display it is this model.

Coordinates are model units (a block is 16), the front faces south (+z).
"""
from PIL import Image

from px import rgb

PALETTE = [
    rgb('#F2C14E'), rgb('#FFE08A'), rgb('#B8862B'), rgb('#7A5418'),   # gold, light, dark, deep
    rgb('#C0392B'), rgb('#2F6EDB'), rgb('#2E9E57'), rgb('#F3F0EA'),   # ruby, sapphire, emerald, pearl
    rgb('#8C1C2B'), rgb('#9FD8FF'), rgb('#4FA3FF'), rgb('#1F5FAF'),   # velvet, crystal light, mid, dark
    rgb('#2A1F3D'), rgb('#3A3F46'), rgb('#1E1F22'), rgb('#C9CED4'),   # chip, stone, black, silver
]
GOLD, GOLD_L, GOLD_D, GOLD_X, RUBY, SAPH, EMER, PEARL, VELVET, CRY_L, CRY, CRY_D, CHIP, STONE, BLACK, SILVER = range(16)


def palette_texture():
    img = Image.new('RGBA', (16, 16))
    for i, c in enumerate(PALETTE):
        x, y = (i % 4) * 4, (i // 4) * 4
        for dx in range(4):
            for dy in range(4):
                img.putpixel((x + dx, y + dy), c + (255,) if len(c) == 3 else c)
    return img


def box(a, b, color, rot=None):
    u, v = (color % 4) * 4 + 1, (color // 4) * 4 + 1
    e = {'from': list(a), 'to': list(b),
         'faces': {f: {'uv': [u, v, u + 2, v + 2], 'texture': '#p'} for f in ('north', 'south', 'east', 'west', 'up', 'down')}}
    if rot:
        axis, angle, origin = rot
        e['rotation'] = {'axis': axis, 'angle': angle, 'origin': list(origin)}
    return e


def separate(elements, step=0.05):
    """Pushes apart faces that would z-fight: where a later box has a face in the same plane and
    facing the same way as an earlier one, overlapping it, the later face moves out by step (and
    again, until it is alone). Boxes turned by a rotation are left as they are."""
    def overlap(a, b, axis):
        return all(min(a['to'][k], b['to'][k]) - max(a['from'][k], b['from'][k]) > 1e-6 for k in range(3) if k != axis)

    for i, e in enumerate(elements):
        if 'rotation' in e:
            continue
        for axis in range(3):
            for side, sign in (('from', -1), ('to', 1)):
                moved = True
                while moved:
                    moved = False
                    for other in elements[:i]:
                        if 'rotation' in other:
                            continue
                        if abs(other[side][axis] - e[side][axis]) < 1e-6 and overlap(e, other, axis):
                            e[side][axis] = round(e[side][axis] + sign * step, 4)
                            moved = True
    return elements


def crown():
    out = []
    # The band: a square ring with a wider dark rim at its foot, red velvet cap inside.
    out += [box((2.6, 2, 2.6), (13.4, 2.8, 13.4), GOLD_D),
            box((3, 2.8, 3), (13, 6, 4.4), GOLD), box((3, 2.8, 11.6), (13, 6, 13), GOLD),
            box((3, 2.8, 4.4), (4.4, 6, 11.6), GOLD), box((11.6, 2.8, 4.4), (13, 6, 11.6), GOLD),
            box((3.2, 5.6, 3.2), (12.8, 6.2, 12.8), GOLD_L),
            box((4.4, 3, 4.4), (11.6, 8.6, 11.6), VELVET)]
    # Points round the top: tall ones mid-edge, shorter at the corners, each with a pearl.
    for x, z, h in ((7.2, 2.9, 10), (7.2, 11.7, 10), (2.9, 7.2, 10), (11.7, 7.2, 10),
                    (3, 3, 8.6), (11.4, 3, 8.6), (3, 11.4, 8.6), (11.4, 11.4, 8.6)):
        w = 1.6
        out.append(box((x, 6, z), (x + w, h, z + w), GOLD))
        out.append(box((x + 0.3, h, z + 0.3), (x + w - 0.3, h + 1.0, z + w - 0.3), PEARL))
    # Jewels on the band: a big ruby in front flanked by sapphires, emeralds on the sides.
    out += [box((7, 3.2, 2.5), (9, 5.4, 3), RUBY),
            box((4.5, 3.6, 2.6), (5.7, 4.8, 3), SAPH), box((10.3, 3.6, 2.6), (11.5, 4.8, 3), SAPH),
            box((7, 3.2, 13), (9, 5.4, 13.5), RUBY),
            box((2.5, 3.4, 7.2), (3, 5.2, 8.8), EMER), box((13, 3.4, 7.2), (13.5, 5.2, 8.8), EMER)]
    # The orb and cross on top of the velvet.
    out += [box((7, 8.6, 7), (9, 10.4, 9), GOLD),
            box((7.6, 10.4, 7.6), (8.4, 13.2, 8.4), GOLD_L),
            box((6.6, 11.6, 7.6), (9.4, 12.4, 8.4), GOLD_L)]
    return out


def lion():
    out = []
    # Plinth with a moulded top edge.
    out += [box((2, 0, 3), (14, 1.6, 13), STONE), box((2.4, 1.6, 3.4), (13.6, 2.2, 12.6), GOLD_D)]
    # Sitting body: haunches at the back, chest up front, the front legs straight down to the paws.
    out += [box((5, 2.2, 4.4), (11, 6.4, 9.4), GOLD),
            box((4.4, 2.2, 4.6), (6.2, 5.4, 8.6), GOLD_D), box((9.8, 2.2, 4.6), (11.6, 5.4, 8.6), GOLD_D),
            box((5.6, 4, 8.6), (10.4, 8.4, 11), GOLD),
            box((5.8, 2.2, 10), (7.2, 6, 11.6), GOLD), box((8.8, 2.2, 10), (10.2, 6, 11.6), GOLD),
            box((5.6, 2.2, 11.4), (7.4, 3.0, 12.6), GOLD_L), box((8.6, 2.2, 11.4), (10.4, 3.0, 12.6), GOLD_L)]
    # Head: a full mane, the face in front of it, muzzle, nose, eyes and ears.
    out += [box((4.6, 7, 8.2), (11.4, 13, 11.4), GOLD_D),
            box((5.4, 6.4, 9), (10.6, 7.4, 11.2), GOLD_D),
            box((6, 8, 11.2), (10, 12.2, 12.4), GOLD),
            box((6.9, 8, 12.4), (9.1, 9.8, 13.6), GOLD_L),
            box((7.5, 9.2, 13.6), (8.5, 9.8, 13.9), GOLD_X),
            box((6.6, 10.6, 12.4), (7.4, 11.2, 12.6), BLACK), box((8.6, 10.6, 12.4), (9.4, 11.2, 12.6), BLACK),
            box((5.6, 12.6, 9.6), (6.8, 13.8, 10.8), GOLD_D), box((9.2, 12.6, 9.6), (10.4, 13.8, 10.8), GOLD_D)]
    # The tail curled round the left haunch, its tuft by the paw.
    out += [box((7.4, 2.2, 3.4), (8.6, 3.0, 4.6), GOLD),
            box((3.6, 2.2, 3.6), (7.6, 3.0, 4.4), GOLD),
            box((3.4, 2.2, 4.4), (4.2, 3.0, 9.4), GOLD),
            box((3.2, 2.2, 9.2), (4.6, 3.4, 10.6), GOLD_D)]
    return out


def _spire(cx, cz, base, top, half, color, light, tilt=None):
    """A crystal: a square column that steps in towards its point, turned 45 degrees about y."""
    out = []
    steps = [(base, top - 3.2, half), (top - 3.2, top - 1.6, half * 0.7), (top - 1.6, top - 0.6, half * 0.42), (top - 0.6, top, half * 0.18)]
    for i, (y0, y1, h) in enumerate(steps):
        rot = tilt or ('y', 45, (cx, y0, cz))
        out.append(box((cx - h, y0, cz - h), (cx + h, y1, cz + h), light if i == len(steps) - 1 else color, rot))
    # A bright streak down one facet.
    out.append(box((cx - half * 0.25, base + 0.5, cz + half - 0.05), (cx + half * 0.25, top - 3.4, cz + half + 0.15),
                   light, tilt or ('y', 45, (cx, base, cz))))
    return out


def star_crystal():
    out = [box((3.5, 0, 4), (12.5, 1.4, 12), STONE), box((4.5, 1.4, 5), (11, 2.2, 11), STONE)]
    out += _spire(8, 8, 1.6, 15.2, 2.0, CRY, CRY_L)
    out += _spire(5.4, 9.2, 1.6, 9.6, 1.2, CRY_D, CRY, ('z', 22.5, (5.4, 1.6, 9.2)))
    out += _spire(10.8, 7, 1.6, 10.8, 1.3, CRY_D, CRY, ('z', -22.5, (10.8, 1.6, 7)))
    out += _spire(8.6, 5, 1.6, 7.6, 0.9, CRY, CRY_L, ('x', -22.5, (8.6, 1.6, 5)))
    # A little four-point star caught inside the main crystal.
    out += [box((7.8, 9, 7.2), (8.2, 12, 8.8), PEARL), box((7.2, 10.3, 7.8), (8.8, 10.7, 8.2), PEARL)]
    return out


def master_chip():
    out = []
    # Standing on a small stand so it reads face-on in a display: package, lid, die, pins.
    out.append(box((5, 0, 6), (11, 1.2, 10), STONE))
    stand = ('x', -22.5, (8, 1.2, 8))
    out += [box((3, 1.2, 7.2), (13, 11.2, 8.8), CHIP, stand),
            box((4.4, 2.6, 8.8), (11.6, 9.8, 9.3), SILVER, stand),
            box((6.4, 4.6, 9.3), (9.6, 7.8, 9.7), RUBY, stand),
            box((7.2, 5.4, 9.7), (8.8, 7.0, 9.9), PEARL, stand),
            box((4.6, 9.0, 9.3), (5.6, 9.4, 9.5), GOLD_L, stand)]
    for i in range(6):
        p = 3.9 + i * 1.5
        out += [box((p, 11.2, 7.6), (p + 0.7, 12.4, 8.4), GOLD, stand),
                box((1.8, p - 2.7 + 1.2, 7.6), (3, p - 2.7 + 1.9, 8.4), GOLD, stand),
                box((13, p - 2.7 + 1.2, 7.6), (14.2, p - 2.7 + 1.9, 8.4), GOLD, stand)]
    return out


MODELS = {'gold_crown': crown, 'lion_statue': lion, 'star_crystal': star_crystal, 'master_chip': master_chip}

# Like an item held flat (minecraft:item/generated's hand and ground sizes), and as large as the
# icon was in a display (fixed), so the lobby's pedestals keep their scale.
DISPLAY = {
    'thirdperson_righthand': {'rotation': [0, 0, 0], 'translation': [0, 3, 1], 'scale': [0.55, 0.55, 0.55]},
    'thirdperson_lefthand': {'rotation': [0, 0, 0], 'translation': [0, 3, 1], 'scale': [0.55, 0.55, 0.55]},
    'firstperson_righthand': {'rotation': [0, -25, 0], 'translation': [1.1, 3.2, 1.1], 'scale': [0.68, 0.68, 0.68]},
    'firstperson_lefthand': {'rotation': [0, -25, 0], 'translation': [1.1, 3.2, 1.1], 'scale': [0.68, 0.68, 0.68]},
    'ground': {'rotation': [0, 0, 0], 'translation': [0, 2, 0], 'scale': [0.5, 0.5, 0.5]},
    'head': {'rotation': [0, 180, 0], 'translation': [0, 13, 7], 'scale': [1, 1, 1]},
    'fixed': {'rotation': [0, 180, 0], 'translation': [0, 0, 0], 'scale': [1, 1, 1]},
}


def model(item_id):
    return {'textures': {'p': 'craftov:item/relic_palette', 'particle': 'craftov:item/relic_palette'},
            'display': DISPLAY, 'elements': separate(MODELS[item_id]())}
