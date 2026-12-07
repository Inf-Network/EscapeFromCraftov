"""3D models over the lobby's stations (LobbyService spins them slowly on their stands).

Each station had a flat interface icon turning to face the viewer, which looked like a cheap
hologram (owner, 12-07). These are small cuboid sculptures of what the station is, on a palette
texture (station_palette.png, 4x4 cells), built like relics.py. Units: a block is 16; the models
stand on y = 0 and turn about their middle.
"""
from PIL import Image

from px import rgb
from relics import box, separate

PALETTE = [
    rgb('#2E3236'), rgb('#4A5056'), rgb('#8A9198'), rgb('#1E1F22'),
    rgb('#F2B544'), rgb('#B8862B'), rgb('#5E6B3C'), rgb('#3F4A27'),
    rgb('#7A5230'), rgb('#A87A4A'), rgb('#3FD17F'), rgb('#2FA3A3'),
    rgb('#C0392B'), rgb('#E8E8E8'), rgb('#3D6FB6'), rgb('#F2C14E'),
]
STEEL_D, STEEL, STEEL_L, BLACK, AMBER, AMBER_D, OLIVE, OLIVE_D, WOOD, WOOD_L, GREEN, TEAL, RED, WHITE, BLUE, GOLD = range(16)


def palette_texture():
    img = Image.new('RGBA', (16, 16))
    for i, c in enumerate(PALETTE):
        for dx in range(4):
            for dy in range(4):
                img.putpixel(((i % 4) * 4 + dx, (i // 4) * 4 + dy), c)
    return img


def deploy():
    """A supply crate with a mission flag: amber cloth, a black crosshair on it."""
    out = [box((3, 0, 5), (12, 5, 11), OLIVE), box((2.8, 1, 4.8), (12.2, 1.6, 11.2), OLIVE_D),
           box((2.8, 3.4, 4.8), (12.2, 4, 11.2), OLIVE_D), box((6.6, 5, 7), (8.4, 5.4, 9), STEEL),
           box((11.2, 5, 7.4), (12, 15.6, 8.2), STEEL_L), box((11, 15.6, 7.2), (12.2, 16, 8.4), AMBER),
           box((4, 10.4, 7.5), (11.2, 15, 8.1), AMBER), box((4, 10.4, 7.45), (4.6, 15, 8.15), AMBER_D)]
    # The crosshair: ring sides and a dot, a hair proud of the cloth on both faces.
    for z0, z1 in ((7.3, 7.5), (8.1, 8.3)):
        out += [box((6, 11.6, z0), (9.2, 12.0, z1), BLACK), box((6, 13.4, z0), (9.2, 13.8, z1), BLACK),
                box((6, 11.6, z0), (6.4, 13.8, z1), BLACK), box((8.8, 11.6, z0), (9.2, 13.8, z1), BLACK),
                box((7.4, 12.5, z0), (7.8, 12.9, z1), RED)]
    return out


def stash():
    """Stacked crates: a big wooden one, a smaller one beside it, an ammo can on top."""
    out = [box((2, 0, 3), (10, 7, 12), WOOD), box((7, 0, 9), (14, 5, 14), WOOD_L)]
    for y in (0.6, 6):
        out.append(box((1.8, y, 2.8), (10.2, y + 0.6, 12.2), WOOD_L))
    out += [box((1.8, 0, 2.8), (2.4, 7, 3.4), WOOD_L), box((9.6, 0, 2.8), (10.2, 7, 3.4), WOOD_L),
            box((1.8, 0, 11.6), (2.4, 7, 12.2), WOOD_L), box((9.6, 0, 11.6), (10.2, 7, 12.2), WOOD_L),
            box((6.8, 2.2, 8.8), (14.2, 2.8, 14.2), WOOD), box((3, 7, 5), (8.6, 10.4, 9), OLIVE),
            box((3, 10.4, 5), (8.6, 11, 9), OLIVE_D), box((5, 11, 6.6), (6.6, 11.6, 7.4), STEEL),
            box((3.6, 8, 4.8), (5.6, 9.6, 5), WHITE)]
    return out


def trader():
    """A stack of coins and a banknote bundle, with Craftov's diamond over them."""
    out = []
    for i, (x, z) in enumerate(((4, 6), (4, 6), (4.4, 6.3), (3.8, 5.8), (4.2, 6.1))):
        y = i * 1.3
        out += [box((x, y, z), (x + 5, y + 1.2, z + 5), GOLD if i % 2 == 0 else AMBER),
                box((x + 0.75, y, z - 0.6), (x + 4.25, y + 1.2, z + 5.6), GOLD if i % 2 == 0 else AMBER)]
    out += [box((9.5, 0, 4), (14, 2.4, 12), GREEN), box((9.3, 0.6, 7.2), (14.2, 1.8, 8.8), WHITE),
            box((9.5, 2.4, 4), (14, 2.6, 12), GREEN)]
    rot = ('z', 45, (8, 12.5, 8))
    out += [box((6.2, 10.7, 7.2), (9.8, 14.3, 8.8), AMBER, rot), box((7.1, 11.6, 7), (8.9, 13.4, 9), GOLD, rot)]
    return out


def market():
    """A trading screen on a stand: green and red bars and a rising line."""
    out = [box((5, 0, 6), (11, 1, 10), STEEL_D), box((7.4, 1, 7.4), (8.6, 4, 8.6), STEEL),
           box((1.5, 4, 7), (14.5, 14, 9), STEEL_D), box((2.3, 4.8, 8.9), (13.7, 13.2, 9.1), BLACK)]
    for i, (h, c) in enumerate(((3, GREEN), (2, RED), (4.2, GREEN), (5.4, GREEN), (3.6, RED), (6.6, GREEN))):
        x = 3 + i * 1.7
        out.append(box((x, 5.6, 9.1), (x + 1.1, 5.6 + h, 9.3), c))
    out += [box((2.8, 12.2, 9.1), (6, 12.6, 9.3), WHITE), box((10, 12.2, 9.1), (13.2, 12.6, 9.3), AMBER)]
    return out


def operator():
    """A tactical helmet on a stand: shell, brim, black visor, a night-vision mount."""
    out = [box((5.5, 0, 5.5), (10.5, 1, 10.5), STEEL_D), box((7.2, 1, 7.2), (8.8, 4, 8.8), STEEL),
           box((4, 4, 4), (12, 9, 12), OLIVE), box((4.6, 9, 4.6), (11.4, 10.6, 11.4), OLIVE),
           box((5.6, 10.6, 5.6), (10.4, 11.4, 10.4), OLIVE), box((3.6, 4, 3.6), (12.4, 4.8, 12.4), OLIVE_D),
           box((4.4, 5.2, 11.8), (11.6, 7.6, 12.6), BLACK), box((4.6, 7.4, 12), (11.4, 7.6, 12.7), TEAL),
           box((7.2, 8.4, 11.6), (8.8, 10, 12.8), STEEL), box((6.4, 9.6, 12.4), (9.6, 11, 14), STEEL_D),
           box((6.8, 10, 14), (7.6, 10.8, 14.4), GREEN), box((8.4, 10, 14), (9.2, 10.8, 14.4), GREEN),
           box((3.4, 6, 6.5), (4, 8, 9.5), STEEL), box((12, 6, 6.5), (12.6, 8, 9.5), STEEL)]
    return out


def escort():
    """A kite shield: steel with a teal cross, its point stepped down."""
    out = [box((7.4, 0, 7.4), (8.6, 2, 8.6), STEEL_D), box((5, 0, 6.5), (11, 0.8, 9.5), STEEL_D)]
    widths = ((2, 6, 15), (2.4, 4, 6), (3.4, 3, 4), (4.8, 2, 3), (6.2, 1.2, 2))
    for inset, y0, y1 in widths:
        out.append(box((inset, y0 + 1, 7.2), (16 - inset, y1 + 1, 8.8), STEEL_L))
    out += [box((2.4, 15, 7), (13.6, 16, 9), STEEL), box((7.2, 4, 8.8), (8.8, 15, 9.2), TEAL),
            box((3.4, 10, 8.8), (12.6, 11.6, 9.2), TEAL), box((7.2, 4, 6.8), (8.8, 15, 7.2), TEAL),
            box((3.4, 10, 6.8), (12.6, 11.6, 7.2), TEAL)]
    return out


def collection():
    """A trophy cup: base, stem, bowl with handles, a red jewel."""
    out = [box((4.5, 0, 4.5), (11.5, 1.6, 11.5), WOOD), box((5.5, 1.6, 5.5), (10.5, 2.4, 10.5), GOLD),
           box((7.2, 2.4, 7.2), (8.8, 6, 8.8), AMBER), box((6, 6, 6), (10, 7, 10), GOLD),
           box((4.4, 7, 4.4), (11.6, 12, 11.6), GOLD), box((4, 12, 4), (12, 13, 12), GOLD),
           box((5.2, 12.6, 5.2), (10.8, 13.1, 10.8), AMBER_D),
           box((2.4, 8, 7.4), (4.4, 9, 8.6), GOLD), box((2.4, 8, 7.4), (3.2, 11.6, 8.6), GOLD), box((2.4, 10.8, 7.4), (4.4, 11.6, 8.6), GOLD),
           box((11.6, 8, 7.4), (13.6, 9, 8.6), GOLD), box((12.8, 8, 7.4), (13.6, 11.6, 8.6), GOLD), box((11.6, 10.8, 7.4), (13.6, 11.6, 8.6), GOLD),
           box((7.2, 8.8, 11.6), (8.8, 10.4, 12), RED)]
    return out


def rank():
    """A winners' podium: gold in the middle, silver left, bronze right, a star over first place."""
    out = [box((5.5, 0, 5), (10.5, 8, 11), AMBER), box((1, 0, 5), (5.5, 5.5, 11), STEEL_L), box((10.5, 0, 5), (15, 4, 11), WOOD_L),
           box((5.5, 7.4, 4.9), (10.5, 8, 11.1), GOLD), box((1, 5, 4.9), (5.5, 5.5, 11.1), WHITE),
           box((10.5, 3.5, 4.9), (15, 4, 11.1), WOOD)]
    # The place numbers on the front, in blocky strokes.
    out += [box((7.6, 2.5, 11), (8.4, 6, 11.2), BLACK),
            box((2.4, 3.6, 11), (4.2, 4, 11.2), BLACK), box((3.8, 2.6, 11), (4.2, 3.8, 11.2), BLACK),
            box((2.4, 2.4, 11), (4.2, 2.8, 11.2), BLACK), box((2.4, 1.2, 11), (2.8, 2.6, 11.2), BLACK), box((2.4, 1, 11), (4.2, 1.4, 11.2), BLACK),
            box((11.8, 2.8, 11), (13.6, 3.2, 11.2), BLACK), box((13.2, 1, 11), (13.6, 3.2, 11.2), BLACK),
            box((12.2, 1.9, 11), (13.6, 2.3, 11.2), BLACK), box((11.8, 1, 11), (13.6, 1.4, 11.2), BLACK)]
    star = ('z', 45, (8, 12, 8))
    out += [box((6.6, 10.6, 7.4), (9.4, 13.4, 8.6), GOLD, star), box((6.6, 10.6, 7.4), (9.4, 13.4, 8.6), GOLD),
            box((7.4, 11.4, 7.2), (8.6, 12.6, 8.8), AMBER)]
    return out


def range_rack():
    """The range: a round target on a stand, a rifle propped on a rest in front of it."""
    out = [box((3, 0, 4), (13, 0.8, 12), STEEL_D),
           box((7.4, 0.8, 4.6), (8.6, 7, 5.6), WOOD),
           box((3.5, 6, 4.4), (12.5, 15, 5.2), WHITE), box((4.5, 7, 5.2), (11.5, 14, 5.4), RED),
           box((5.5, 8, 5.4), (10.5, 13, 5.6), WHITE), box((6.5, 9, 5.6), (9.5, 12, 5.8), RED),
           box((7.4, 9.9, 5.8), (8.6, 11.1, 6), BLACK)]
    # The rifle across the front, on a rest: stock, receiver with a magazine, barrel, a scope.
    out += [box((7, 0.8, 9.4), (9, 3, 10.6), STEEL), box((2, 3, 9.6), (5, 4.6, 10.4), WOOD),
            box((5, 3.2, 9.6), (10, 4.8, 10.4), BLACK), box((7, 1.6, 9.7), (8.2, 3.2, 10.3), STEEL_D),
            box((10, 3.7, 9.8), (14.8, 4.3, 10.2), STEEL_D), box((6, 4.8, 9.7), (9.4, 5.6, 10.3), STEEL),
            box((14.2, 3.5, 9.7), (15, 4.5, 10.3), BLACK)]
    return out


MODELS = {'deploy': deploy, 'stash': stash, 'trader': trader, 'market': market, 'operator': operator,
          'escort': escort, 'collection': collection, 'rank': rank, 'range': range_rack}


def model(sid):
    return {'textures': {'p': 'craftov:item/station_palette', 'particle': 'craftov:item/station_palette'},
            'display': {'fixed': {'rotation': [0, 0, 0], 'translation': [0, 0, 0], 'scale': [1, 1, 1]}},
            'elements': separate(MODELS[sid]())}
