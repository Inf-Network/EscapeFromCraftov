"""Box-built 3D models (guns, containers) with flat palette textures, plus 2D icon renders."""
import json
import math
import os
from PIL import Image, ImageDraw

import gunvox
import hands
import meshprim
import reload
from px import Canvas, rgb, shade

# Shared 16-color palette laid out as 4x4 cells on a 16x16 texture.
GUN_PALETTE = ['#1B1C1F', '#2D3035', '#4A4F57', '#7A5230', '#4F3420', '#B59E76', '#5B653C', '#2F7FB8',
               '#E23B3B', '#C9A24A', '#8D949C', '#111214', '#3A3D42', '#6E7B48', '#D8D2C2', '#9A6A3A']
BOX_PALETTE = ['#4C6B3C', '#3A5130', '#B08A5A', '#7E5E36', '#C8CCD2', '#8A9198', '#2E3236', '#C0392B',
               '#E8E8E8', '#E2B33C', '#1F2E46', '#6B7079', '#F2C14E', '#3D6FB6', '#2B2B2B', '#5A4632']


def palette_texture(colors):
    img = Image.new('RGBA', (16, 16))
    for i, c in enumerate(colors):
        x, y = (i % 4) * 4, (i // 4) * 4
        col = rgb(c[:7], int(c[7:9], 16)) if len(c) == 9 else rgb(c)
        for dx in range(4):
            for dy in range(4):
                img.putpixel((x + dx, y + dy), col)
    return img


def uv(i):
    x, y = (i % 4) * 4, (i // 4) * 4
    return [x + 1, y + 1, x + 3, y + 3]


def element(box, tex='#p'):
    x0, y0, z0, x1, y1, z1, col = box[:7]
    rot = box[7] if len(box) > 7 else None
    e = {'from': [x0, y0, z0], 'to': [x1, y1, z1],
         'faces': {f: {'uv': uv(col), 'texture': tex} for f in ('north', 'south', 'east', 'west', 'up', 'down')}}
    if rot:
        axis, angle, origin = rot
        e['rotation'] = {'angle': angle, 'axis': axis, 'origin': origin}
    return e


# ---------------------------------------------------------------- guns
# Boxes: (x0,y0,z0, x1,y1,z1, palette index[, (axis, angle, origin)]). +Z is the muzzle direction.
K, DG, MG, WD, DW, TN, OL, GL, RD, BR, LG, BK, RL, OD, WH, LW = range(16)


def rifle_k47():
    return [(7, 8, 0, 9, 11, 7, WD), (7, 9.5, 6, 9, 11.5, 9, WD), (6.8, 9, 9, 9.2, 12, 18, DG), (7.2, 12, 10, 8.8, 12.6, 17, MG),
            (7.2, 5, 13, 8.8, 9, 15, DW, ('x', -22.5, [8, 9, 14])), (7.1, 3, 16, 8.9, 9, 19, K, ('x', 22.5, [8, 9, 17])),
            (6.9, 8.8, 18, 9.1, 11.6, 24, WD), (7.4, 11.6, 18, 8.6, 12.4, 25, MG), (7.5, 10, 24, 8.5, 11, 31, K),
            (7.6, 11, 28, 8.4, 13, 29, K), (7.3, 9.8, 31, 8.7, 11.2, 32, DG)]


def rifle_m4c():
    return [(7, 8, 0, 9, 11.5, 5, BK), (7.4, 10, 5, 8.6, 11, 9, DG), (6.8, 9, 9, 9.2, 12, 18, DG),
            (7.2, 12, 9.5, 8.8, 12.6, 18, RL), (7.3, 12.6, 11, 8.7, 14.4, 14, K), (7.5, 13, 13.6, 8.5, 14, 14.1, RD),
            (7.2, 5, 12, 8.8, 9, 14, BK, ('x', -22.5, [8, 9, 13])), (7.2, 3, 15, 8.8, 9, 17.5, MG, ('x', 11.25, [8, 9, 16])),
            (6.9, 8.8, 18, 9.1, 12, 26, RL), (7.5, 9.8, 26, 8.5, 10.8, 31, K), (7.4, 9.6, 30, 8.6, 11, 32, DG)]


def smg_sv9():
    return [(7.3, 9, 2, 8.7, 10.5, 7, K), (7, 8, 2, 9, 10, 3, K), (6.9, 9, 7, 9.1, 12, 17, DG), (7.3, 12, 8, 8.7, 13, 15, K),
            (7.2, 5, 10, 8.8, 9, 12, BK, ('x', -22.5, [8, 9, 11])), (7.2, 3, 13, 8.8, 9, 15, K, ('x', 22.5, [8, 9, 14])),
            (6.9, 8.6, 17, 9.1, 11.8, 21, BK), (7.5, 9.8, 21, 8.5, 10.8, 24, K)]


def pdw_v57():
    return [(6.6, 6.5, 3, 9.4, 12, 20, TN), (6.8, 12, 6, 9.2, 13, 18, GL), (7.3, 13, 9, 8.7, 14.5, 13, K),
            (7, 4.5, 8, 9, 7, 11, TN, ('x', -22.5, [8, 6, 9])), (7.5, 9.5, 20, 8.5, 10.5, 23, K), (6.8, 6, 3, 9.2, 8, 7, DG)]


def rifle_scr():
    return [(7, 8, 0, 9, 11.5, 6, TN), (6.8, 9, 6, 9.2, 12.2, 18, TN), (7.2, 12.2, 7, 8.8, 12.8, 22, RL),
            (7.1, 12.8, 9, 8.9, 14.8, 15, K), (7.4, 13.6, 15, 8.6, 14.2, 15.3, GL),
            (7.2, 5, 12, 8.8, 9, 14, BK, ('x', -22.5, [8, 9, 13])), (7.2, 3.5, 15, 8.8, 9, 17.5, K),
            (6.9, 8.8, 18, 9.1, 12, 25, TN), (7.5, 9.9, 25, 8.5, 10.9, 31, K), (7.3, 9.6, 30, 8.7, 11.2, 32, DG)]


def lmg_kl7():
    return [(7, 8, 0, 9, 11.5, 6, BK), (6.7, 8.8, 6, 9.3, 12.4, 18, DG), (7.2, 12.4, 7, 8.8, 13, 17, RL),
            (7.2, 5, 11, 8.8, 9, 13, BK, ('x', -22.5, [8, 9, 12])), (5.8, 2.5, 13, 10.2, 8.8, 18, OD),
            (6.9, 8.8, 18, 9.1, 12, 23, DG), (7.5, 9.8, 23, 8.5, 10.8, 32, K), (7.6, 10.8, 29, 8.4, 12.4, 30, K),
            (7.6, 4, 24, 8.4, 9.8, 25, K, ('x', -22.5, [8, 9.8, 24.5]))]


def shotgun_r12():
    return [(7, 7.5, 0, 9, 11, 8, WD), (6.8, 9, 8, 9.2, 12, 15, DG), (7.2, 5, 10, 8.8, 9, 12, WD, ('x', -22.5, [8, 9, 11])),
            (7.3, 8.2, 15, 8.7, 9.4, 28, K), (6.9, 7.4, 17, 9.1, 10, 22, DW), (7.3, 9.9, 15, 8.7, 11.2, 31, MG),
            (7.6, 11.2, 29, 8.4, 11.8, 30, BR)]


def dmr_dm14():
    return [(7, 7.5, 0, 9, 11.2, 9, WD), (6.8, 9, 9, 9.2, 12, 18, DG), (7.2, 5, 12, 8.8, 9, 14, WD, ('x', -22.5, [8, 9, 13])),
            (7.2, 3.8, 15, 8.8, 9, 17, K), (6.9, 8.8, 18, 9.1, 11.8, 25, WD), (7.5, 9.8, 25, 8.5, 10.8, 32, K),
            (7.2, 12, 10, 8.8, 13, 17, K), (7, 13, 9, 9, 15.4, 18, BK), (7.3, 13.4, 18, 8.7, 15, 18.4, GL)]


def sniper_awr():
    return [(7, 7, 0, 9, 11, 9, OD), (7.3, 7.6, 3, 8.7, 9.4, 6, (0)), (6.8, 9, 9, 9.2, 12, 19, OD),
            (7.2, 5, 12, 8.8, 9, 14, OD, ('x', -22.5, [8, 9, 13])), (7.2, 6.5, 15, 8.8, 9, 18, K),
            (9.2, 10.5, 15, 10.8, 11.5, 16, LG), (7.6, 10, 19, 8.4, 10.8, 32, K),
            (6.9, 12.6, 7, 9.1, 15.8, 20, BK), (7.2, 13, 20, 8.8, 15.4, 20.5, GL), (7.4, 12, 11, 8.6, 12.6, 16, DG),
            (7.6, 6, 22, 8.4, 10, 23, K, ('x', 22.5, [8, 10, 22.5]))]


def pistol_p18():
    return [(7.2, 10, 6, 8.8, 12.2, 15, DG), (7.25, 8.6, 6, 8.75, 10, 14, K),
            (7.2, 3.5, 6, 8.8, 9, 8.8, K, ('x', -22.5, [8, 9, 7])), (7.6, 12.2, 13.8, 8.4, 12.8, 14.4, K),
            (7.5, 8, 9, 8.5, 8.6, 11, K)]


def pistol_d50():
    return [(7, 10, 5, 9, 13, 16, LG), (7.1, 8.3, 5, 8.9, 10, 14.5, MG),
            (7.1, 3, 5, 8.9, 9, 8.5, BK, ('x', -22.5, [8, 9, 6.5])), (7.5, 13, 14.5, 8.5, 13.8, 15.5, K),
            (7.4, 7.6, 8.5, 8.6, 8.4, 11, MG)]


GUNS = {'k47': rifle_k47, 'm4c': rifle_m4c, 'sv9': smg_sv9, 'v57': pdw_v57, 'scr': rifle_scr, 'kl7': lmg_kl7,
        'r12': shotgun_r12, 'dm14': dmr_dm14, 'awr': sniper_awr, 'p18': pistol_p18, 'd50': pistol_d50}
PISTOLS = {'p18', 'd50'}


def _to_x_axis(box, shift):
    """Re-orients a box authored muzzle-along-+Z so the barrel runs along +X.

    Vanilla handheld items (swords) point their sprite's +X forward in first person with a
    [0, -90, 25] display rotation; building guns along +X lets them reuse that proven transform.
    """
    x0, y0, z0, x1, y1, z1, col = box[:7]
    out = [z0 + shift, y0, 16 - x1, z1 + shift, y1, 16 - x0, col]
    if len(box) > 7 and box[7]:
        axis, angle, origin = box[7]
        out.append(('z', -angle, [origin[2] + shift, origin[1], 16 - origin[0]]))
    return out


SMGS = {'sv9', 'v57'}


def voxel_gun(gid):
    """Painted, textured model built from a CC0 mesh: rotated primitives by meshprim.py when the gun has a
    tools/art/guns/<id>.yml, else voxels by gunvox.py; None falls back to the hand-built boxes."""
    if meshprim.has_spec(gid):
        return meshprim.build(gid)
    if not os.path.exists(os.path.join(gunvox.VOXGUNS, gid + '.json')):
        return None
    return gunvox.build(gid)


def gun_texture(gid):
    return 'craftov:item/gun/' + gid + '_skin' if voxel_gun(gid) else 'craftov:item/gun_palette'


def gun_skin_image(gid):
    data = voxel_gun(gid)
    return data['texture'] if data else None


def gun_parts(gid):
    """Model elements per part ('body', and 'mag' or 'pump' when the gun has a moving part)."""
    data = voxel_gun(gid)
    if data:
        return data['parts']
    shift = 0 if gid in PISTOLS else -4
    return {'body': [element(_to_x_axis(b, shift)) for b in GUNS[gid]()]}


def gun_elements(gid):
    """Model elements, barrel along +X, top +Y, centred on (8, 8, 8)."""
    return [e for part in gun_parts(gid).values() for e in part]


def _bounds(elements):
    return [(min(e['from'][i] for e in elements), max(e['to'][i] for e in elements)) for i in range(3)]


def _gun_class(gid):
    return 'pistol' if gid in PISTOLS else 'smg' if gid in SMGS else 'rifle'


def first_person(gid, elements, ads, sight_y=None, eye=None):
    """Display transforms tuned with tools/art/fpview.py (the client's own first-person maths).

    Guns are built barrel-along-+X, so a +90 degree yaw points the barrel away from the camera. ADS
    centres the gun with its top surface just under the crosshair and the stock near the cheek; hip
    fire sits lower right with a slight inward yaw. The left hand mirrors the right one: the client
    negates the left-hand yaw/roll and X offset, so the JSON uses (yaw-180) for a mirrored barrel.
    eye: (model x, blocks) puts that point of the gun that far in front of the eye when aimed (a 1x
    sight's window, see sight_eye) instead of the stock at the cheek.
    """
    (x0, _), (_, y1), _ = _bounds(elements)
    kind = _gun_class(gid)
    s = {'rifle': 0.6, 'smg': 0.66, 'pistol': 0.72}[kind]
    rear = {'rifle': -0.30, 'smg': -0.33, 'pistol': -0.52}[kind]
    if ads:
        # Iron sights: the gun's top edge sits just under the crosshair. Optics: the reticle sits on it.
        ty = 16 * (0.505 - (y1 - 8) / 16 * s) if sight_y is None else 16 * (0.52 - (sight_y - 8) / 16 * s)
        tz = 16 * (rear + 0.72 + (x0 - 8) / 16 * s)
        if eye is not None:
            tz = 16 * (-eye[1] + 0.72 + (eye[0] - 8) / 16 * s)
        right = {'rotation': [0, 90, 0], 'translation': [-8.96, round(ty, 2), round(tz, 2)], 'scale': [s] * 3}
        left = {'rotation': [0, -90, 0], 'translation': [-8.96, round(ty, 2), round(tz, 2)], 'scale': [s] * 3}
        return right, left
    hs = round(s * 0.85, 3)
    ty = 16 * (0.505 - (y1 - 8) / 16 * hs) - 3.4
    tz = 16 * (rear - 0.02 + 0.72 + (x0 - 8) / 16 * hs)
    t = [-1.2, round(ty, 2), round(tz, 2)]
    return ({'rotation': [0, 94, 3], 'translation': t, 'scale': [hs] * 3},
            {'rotation': [0, -86, -3], 'translation': t, 'scale': [hs] * 3})


def third_person(gid, arm_raise):
    """Barrel forward from the hand: [arm, 90, 90] cancels the holder's arm pitch (player ~18, zombie ~80)."""
    pistol = gid in PISTOLS
    t = [0, 1, 1] if pistol else [0, -3.5, 1]
    s = [0.75] * 3 if pistol else [0.6] * 3
    return ({'rotation': [-arm_raise, 90, 90], 'translation': t, 'scale': s},
            {'rotation': [-arm_raise, -90, -90], 'translation': t, 'scale': s})


# Seen by other players, the gun travels as a charged crossbow so their client draws the
# two-handed crossbow-hold pose (main arm pitch -90+5.7 degrees plus look pitch, yaw 17 degrees
# inward). This rotation undoes that arm transform exactly: barrel straight ahead, top up, the
# stock on the shoulder. Solved numerically against the 1.21.11 ItemInHandLayer chain.
AIMED_ROTATION = [5.73, 72.81, 0]


def third_person_aimed(gid):
    pistol = gid in PISTOLS
    t = [0, 1, 1] if pistol else [0, -3.5, 1]
    s = [0.75] * 3 if pistol else [0.6] * 3
    r = AIMED_ROTATION
    return ({'rotation': list(r), 'translation': t, 'scale': s},
            {'rotation': [r[0], -r[1], -r[2]], 'translation': t, 'scale': s})


def gun_aimed_model(gid, parent, crouched=False):
    """Variant shown to other players while the holder has the gun up (see AIMED_ROTATION)."""
    tp_r, tp_l = third_person_crouched(third_person_aimed(gid), AIM_ARM) if crouched else third_person_aimed(gid)
    return {'parent': parent, 'display': {'thirdperson_righthand': tp_r, 'thirdperson_lefthand': tp_l}}


# The main arm with the gun shouldered and the look level (AnimationUtils.animateCrossbowHold), and how
# much further back crouching swings both arms (HumanoidModel.setupAnim: xRot + 0.4, the arms following
# the body's lean). Crouched, the gun would point 23 degrees under the look and the low carry at the
# feet, so StanceService marks a crouching holder (custom_model_data flag 1) and these variants turn
# the gun back in the hand by as much.
AIM_ARM = (-math.pi / 2 + 0.1, -0.3)
CROUCH_ARM = 0.4


def third_person_crouched(displays, arm):
    """(right, left) displays that hold the gun as `displays` do with the arm at `arm`, for an arm swung
    CROUCH_ARM further back: the gun turned about the hand so it points the same way."""
    right = displays[0]
    standing = hand_chain(*arm)
    crouched = hand_chain(arm[0] + CROUCH_ARM, arm[1])
    turn = reload._mul([list(row) for row in zip(*crouched)], standing)
    r = reload._mul(turn, reload.euler_matrix(right['rotation']))
    t = reload._apply(turn, right['translation'])
    rotation = reload.to_euler(r)
    out = {'rotation': rotation, 'translation': [round(v, 3) for v in t], 'scale': right['scale']}
    return out, {'rotation': [rotation[0], -rotation[1], -rotation[2]], 'translation': out['translation'], 'scale': right['scale']}


# The low carry (StanceService LOW: standing, walking, crouching, sprinting, drawing, reloading). Others
# get the gun with a crossbow's use animation and see the player using it, which is the crossbow-charge
# pose at its start (AnimationUtils.animateCrossbowCharge, the use restarted so it stays there): both arms
# 55.6 degrees up from hanging, the right turned 46 degrees in, the left 23. The gun is solved into the
# right hand: its barrel LOW_CARRY pitch degrees under level and yaw degrees across the body, its top up
# (rolled by roll), the middle of the fist (hands.grip in the gun's spec) in the hand. Across the body
# rather than straight ahead, so it still reads as a gun held low from the front, where a barrel pointing
# at the viewer foreshortens to a stub (tools/art/tpview.py shows both).
LOW_ARM = (-0.97079635, -0.8)
LOW_CARRY = {'pitch': 22.0, 'yaw': 38.0, 'roll': -12.0}


def _r3(axis, a):
    c, s = math.cos(a), math.sin(a)
    if axis == 'x':
        return [[1, 0, 0], [0, c, -s], [0, s, c]]
    if axis == 'y':
        return [[c, 0, s], [0, 1, 0], [-s, 0, c]]
    return [[c, -s, 0], [s, c, 0], [0, 0, 1]]


def hand_chain(arm_x, arm_y):
    """Rotation from a held item's display space to the player model's (+Y down, -Z forward, +X the
    player's left): the arm (ModelPart rotationZYX, no z) then ItemInHandLayer's -90 about X, 180 about Y."""
    m = reload._mul(_r3('y', arm_y), _r3('x', arm_x))
    return reload._mul(reload._mul(m, _r3('x', math.radians(-90))), _r3('y', math.pi))


def hands_spec(gid):
    """The spec's hands (see guns/k47.yml), or {} for a gun without one."""
    return meshprim.spec(gid).get('hands', {}) if meshprim.has_spec(gid) else {}


def grip_point(gid):
    """Model point of the middle of the right fist: the spec's hands.grip, else under the gun's middle."""
    grip = hands_spec(gid).get('grip')
    if grip:
        return [grip[0], grip[1], 8.0]
    (x0, x1), (y0, _), _ = _bounds(gun_elements(gid))
    return [x0 + (x1 - x0) * 0.3, y0 + 2.0, 8.0]


def third_person_low(gid, carry=None):
    """(right, left) third-person displays of the low carry (see LOW_CARRY)."""
    c = dict(LOW_CARRY, **(carry or {}))
    p, y, roll = (math.radians(c[k]) for k in ('pitch', 'yaw', 'roll'))
    d = [math.cos(p) * math.sin(y), math.sin(p), -math.cos(p) * math.cos(y)]
    up = [0.0, -1.0, 0.0]
    k = sum(a * b for a, b in zip(up, d))
    up = [a - k * b for a, b in zip(up, d)]
    n = math.sqrt(sum(a * a for a in up))
    up = [a / n for a in up]
    side = [d[1] * up[2] - d[2] * up[1], d[2] * up[0] - d[0] * up[2], d[0] * up[1] - d[1] * up[0]]
    # Roll about the barrel: the top leans towards the side.
    up, side = ([math.cos(roll) * u + math.sin(roll) * s for u, s in zip(up, side)],
                [math.cos(roll) * s - math.sin(roll) * u for u, s in zip(up, side)])
    world = [[d[i], up[i], side[i]] for i in range(3)]
    chain = hand_chain(*LOW_ARM)
    r = reload._mul([list(row) for row in zip(*chain)], world)
    s = 0.75 if gid in PISTOLS else 0.6
    g = grip_point(gid)
    t = [-s * v for v in reload._apply(r, [g[0] - 8, g[1] - 8, g[2] - 8])]
    rotation = reload.to_euler(r)
    right = {'rotation': rotation, 'translation': [round(v, 3) for v in t], 'scale': [s] * 3}
    left = {'rotation': [rotation[0], -rotation[1], -rotation[2]], 'translation': right['translation'], 'scale': [s] * 3}
    return right, left


def gun_lowready_model(gid, parent, crouched=False):
    """Variant shown to other players while the holder carries the gun low (see LOW_CARRY)."""
    tp_r, tp_l = third_person_crouched(third_person_low(gid), LOW_ARM) if crouched else third_person_low(gid)
    return {'parent': parent, 'display': {'thirdperson_righthand': tp_r, 'thirdperson_lefthand': tp_l}}


def gun_model(gid):
    elements = gun_elements(gid)
    fp_r, fp_l = first_person(gid, elements, False)
    tp_r, tp_l = third_person(gid, 18)
    texture = gun_texture(gid)
    return {
        'textures': {'p': texture, 'particle': texture},
        'elements': elements,
        'display': {
            'firstperson_righthand': fp_r,
            'firstperson_lefthand': fp_l,
            'thirdperson_righthand': tp_r,
            'thirdperson_lefthand': tp_l,
            'ground': {'rotation': [0, 0, 0], 'translation': [0, 2, 0], 'scale': [0.4, 0.4, 0.4]},
            'fixed': {'rotation': [0, 180, 0], 'scale': [0.55, 0.55, 0.55]},
            'head': {'rotation': [0, -90, 0], 'scale': [0.55, 0.55, 0.55]},
        },
    }


def posed(display, view=(0, 0, 0), roll=0.0, shift=(0, 0, 0), left=False):
    """A first-person display transform moved into another pose.

    view: extra rotation about the camera axes in degrees (pitch up, yaw left, roll counter-clockwise),
    roll: cant about the barrel (model +X), shift: pixels (right, up, toward the camera). The result
    is solved back into the XYZ Euler angles the client applies (rotationXYZ, item pivot at its centre).
    """
    from scipy.spatial.transform import Rotation
    base = Rotation.from_euler('XYZ', display['rotation'], degrees=True)
    pitch, yaw, spin = view
    if left:
        # The client mirrors left-hand transforms (Y and Z angles negated), so mirror the change too.
        yaw, spin, roll = -yaw, -spin, -roll
    v = Rotation.from_euler('ZYX', [spin, yaw, pitch], degrees=True)
    r = v * base * Rotation.from_euler('X', roll, degrees=True)
    t = list(display.get('translation', [0, 0, 0]))
    dx, dy, dz = shift
    t = [round(t[0] + dx, 2), round(t[1] + dy, 2), round(t[2] + dz, 2)]
    out = {'rotation': [round(float(a), 2) for a in r.as_euler('XYZ', degrees=True)], 'translation': t}
    if 'scale' in display:
        out['scale'] = display['scale']
    return out


# First-person poses picked on the client from held keys (no server round trip). Values are tuned
# with fpview.py: sprint carries the gun low and canted, strafing leans it.
HIP_POSES = {
    'sprint': dict(view=(-30, 40, 20), roll=40, shift=(-0.5, -1.5, 0.5)),
    'left': dict(view=(0, 0, 5), roll=0, shift=(-0.4, 0, 0)),
    'right': dict(view=(0, 0, -5), roll=0, shift=(0.4, 0, 0)),
}
ADS_POSES = {
    'left': dict(view=(0, 0, 2), roll=0, shift=(0, 0, 0)),
    'right': dict(view=(0, 0, -2), roll=0, shift=(0, 0, 0)),
}

# The kick of one shot at full strength: muzzle up (degrees) and the gun pushed back toward the camera.
# The server starts the gun's cooldown on every shot it really fires (WeaponService.shoot), and the
# item model steps through these poses as the client counts that cooldown down: the gun snaps back
# with the flash, then settles over the rest of the shot's kick time.
HIP_KICK = dict(view=(3.4, 0, 0), roll=0, shift=(0, 0.3, 1.6))
# Aimed, the gun is pushed back and tips up a little but is not lifted: the aimed display is scaled
# up so far that a lift of a tenth of a pixel carried a red dot 46 px off the crosshair of a 900 px
# screen with every round, 100 px on the SCR (real-client frames, issue #118), while tipping it moves
# the dot a few pixels at most. The view's own climb (WeaponService.recoil) is the kick that aims;
# this one only has to be felt. It is divided by the sight's power as well (kick_pose).
ADS_KICK = dict(view=(0.35, 0, 0), roll=0, shift=(0, 0, 0.4))
# Kick strengths there are poses for (fractions of the full kick). The curve is sampled onto these.
KICK_LEVELS = (1.0, 0.6, 0.3, 0.1)
# Longest kick, in ticks: a slow gun (bolt, pump, heavy pistol) settles in 0.3 s, not over its whole
# cycle. WeaponService uses the same rule (GunSpec.kickTicks).
KICK_MAX_TICKS = 6
# The flash shows for the first tick of a shot, about 50 ms.
FLASH_TICKS = 1.0


def kick_pose(kind, level, strength=1.0, power=1.0):
    """The kick pose at a fraction of full strength, scaled by how hard the gun kicks; aimed, also
    divided by the sight's power (sight_power), which magnifies everything the gun does to the view."""
    base = HIP_KICK if kind == 'hip' else ADS_KICK
    k = level * strength / (1.0 if kind == 'hip' else max(1.0, power))
    return dict(view=tuple(round(v * k, 3) for v in base['view']), roll=0, shift=tuple(round(v * k, 3) for v in base['shift']))


# Iron sights' power by the gun's ads-class (config.yml weapons.ads.iron), for the aimed kick.
IRON_POWER = {'pistol': 1.1, 'shotgun': 1.1}


def sight_power(gun_spec, oid, item_defs):
    """A sight's true power aimed: the optic's magnification (items.yml), or the iron sights' by ads-class."""
    if oid is not None:
        return float(((item_defs.get(oid) or {}).get('optic') or {}).get('magnification', 1.0))
    return IRON_POWER.get(gun_spec.get('ads-class'), 1.25)


def kick_strength(recoil):
    """How hard this gun's kick looks, from its camera recoil per shot (items.yml recoil, degrees)."""
    return max(0.7, min(1.5, 0.55 + 0.25 * recoil))


def kick_ticks(rpm):
    """Ticks one shot's kick lasts: the time between shots, at least 2 and at most KICK_MAX_TICKS."""
    between = max(1, int(math.floor(1200.0 / rpm + 0.5)))
    return max(2, min(KICK_MAX_TICKS, between))


def kick_curve(t, ticks):
    """Kick strength t ticks after a shot: full for the first tick, then easing back to nothing."""
    if t < 1.0:
        return 1.0
    return max(0.0, (ticks - t) / max(1e-6, ticks - 1.0)) ** 1.6


def kick_frames(rpm, step=0.25):
    """(cooldown threshold, kick level index, flash) for each part of a shot, the first part first.

    The client's cooldown runs from 1 down to 0 over kick_ticks; a range dispatch picks the entry with
    the highest threshold at or below it. A part showing no kick is left out: below the last threshold
    the item model falls back to the gun at rest.
    """
    ticks = kick_ticks(rpm)
    out = []
    t = 0.0
    while t < ticks - 1e-9:
        mid = t + step / 2
        k = kick_curve(mid, ticks)
        threshold = max(1e-4, round(1 - (t + step) / ticks, 5))
        if k < 0.05:
            break
        level = min(range(len(KICK_LEVELS)), key=lambda i: abs(KICK_LEVELS[i] - k))
        flash = mid < FLASH_TICKS
        if out and out[-1][1] == level and out[-1][2] == flash:
            out[-1] = (threshold, level, flash)
        else:
            out.append((threshold, level, flash))
        t += step
    return out


def muzzle_point(gid):
    """Model-space centre of the barrel tip (barrel along +X)."""
    el = gun_elements(gid)
    mx = max(e['to'][0] for e in el)
    tip = [e for e in el if e['to'][0] >= mx - 0.8]
    my = sum((e['from'][1] + e['to'][1]) / 2 for e in tip) / len(tip)
    mz = sum((e['from'][2] + e['to'][2]) / 2 for e in tip) / len(tip)
    return mx, my, mz


HIDDEN = {'rotation': [0, 0, 0], 'translation': [0, -80, 0], 'scale': [0, 0, 0]}


def flash_model(gid, display_r, display_l):
    """Muzzle flash posed with the gun: two crossed jets along the barrel and a star facing the camera.

    Shown only for the first tick of a shot the server really fired (see kick_frames).
    """
    mx, my, mz = muzzle_point(gid)
    length = round(min(8.5, 31.7 - mx), 2)
    h = 3.0
    face = lambda tex: {'uv': [0, 0, 16, 16], 'texture': tex}
    x0, x1 = round(mx + 0.2, 2), round(mx + 0.2 + length, 2)
    elements = [
        {'from': [x0, round(my - h, 2), mz], 'to': [x1, round(my + h, 2), mz], 'shade': False,
         'faces': {'north': face('#side'), 'south': face('#side')}},
        {'from': [x0, my, round(mz - h, 2)], 'to': [x1, my, round(mz + h, 2)], 'shade': False,
         'faces': {'up': face('#side'), 'down': face('#side')}},
        {'from': [x0, round(my - h * 1.5, 2), round(mz - h * 1.5, 2)], 'to': [x0, round(my + h * 1.5, 2), round(mz + h * 1.5, 2)],
         'shade': False, 'faces': {'east': face('#front'), 'west': face('#front')}},
    ]
    display = {k: HIDDEN for k in ('thirdperson_righthand', 'thirdperson_lefthand', 'ground', 'fixed', 'head', 'gui')}
    display['firstperson_righthand'] = display_r
    display['firstperson_lefthand'] = display_l
    return {'textures': {'side': 'craftov:item/fx/muzzle_side', 'front': 'craftov:item/fx/muzzle_front',
                         'particle': 'craftov:item/fx/muzzle_front'},
            'elements': elements, 'display': display}


def attachment_boxes(gid, att):
    """Boxes of an attachment in the gun's model space, placed from the gun's own geometry."""
    el = gun_elements(gid)
    mx, my, mz = muzzle_point(gid)
    pistol = gid in PISTOLS
    if att == 'att_suppressor':
        r = 0.72 if pistol else 0.95
        length = min(4.4 if pistol else 6.4, 31.7 - mx)
        x0, x1 = mx - 0.3, mx - 0.3 + length
        return [(x0, my - r, mz - r * 0.62, x1, my + r, mz + r * 0.62, DG),
                (x0, my - r * 0.62, mz - r, x1, my + r * 0.62, mz + r, DG),
                (x1 - 0.5, my - r * 0.66, mz - r * 0.66, x1 + 0.1, my + r * 0.66, mz + r * 0.66, K),
                (x0 + length * 0.45, my - r - 0.05, mz - r * 0.3, x0 + length * 0.55, my + r + 0.05, mz + r * 0.3, K)]
    if att == 'att_compensator':
        r = 0.72
        length = min(2.4, 31.7 - mx)
        x0 = mx - 0.2
        return [(x0, my - r, mz - r, x0 + length, my + r, mz + r, MG),
                (x0 + 0.5, my + r - 0.25, mz - r * 0.5, x0 + 0.9, my + r + 0.02, mz + r * 0.5, K),
                (x0 + 1.4, my + r - 0.25, mz - r * 0.5, x0 + 1.8, my + r + 0.02, mz + r * 0.5, K)]
    if att == 'att_vgrip':
        gx = mx - (8.0 if gid == 'r12' else 6.5)
        under = [e['from'][1] for e in el if e['from'][0] <= gx <= e['to'][0]]
        bottom = min(under) if under else my - 1.5
        return [(gx - 1.0, bottom - 0.35, mz - 0.55, gx + 1.0, bottom + 0.05, mz + 0.55, K),
                (gx - 0.55, bottom - 3.4, mz - 0.55, gx + 0.55, bottom - 0.35, mz + 0.55, DG),
                (gx - 0.65, bottom - 3.6, mz - 0.65, gx + 0.65, bottom - 3.3, mz + 0.65, K)]
    if att == 'att_taclight':
        lx = mx - (2.6 if pistol else 4.5)
        near = [e['from'][2] for e in el if e['from'][0] <= lx <= e['to'][0]]
        side = min(near) if near else mz - 0.6
        ly = my - (0.7 if pistol else 0.1)
        return [(lx - 1.8, ly - 0.55, side - 1.1, lx + 1.5, ly + 0.55, side - 0.05, DG),
                (lx + 1.5, ly - 0.7, side - 1.25, lx + 2.1, ly + 0.7, side + 0.05, K),
                (lx + 2.1, ly - 0.5, side - 1.05, lx + 2.15, ly + 0.5, side - 0.15, WH),
                (lx - 1.0, ly - 0.9, side - 0.8, lx - 0.2, ly - 0.55, side - 0.3, K)]
    if att == 'att_extmag':
        mag = gun_parts(gid).get('mag') or []
        if not mag:
            return []
        x0 = min(e['from'][0] for e in mag)
        x1 = max(e['to'][0] for e in mag)
        y0 = min(e['from'][1] for e in mag)
        y1 = max(e['to'][1] for e in mag)
        z0 = min(e['from'][2] for e in mag)
        z1 = max(e['to'][2] for e in mag)
        ext = max(1.2, (y1 - y0) * 0.5)
        inset = (x1 - x0) * 0.12
        return [(x0 + inset, y0 - ext, z0, x1 - inset, y0 + 0.05, z1, DG),
                (x0 + inset - 0.1, y0 - ext - 0.35, z0 - 0.1, x1 - inset + 0.1, y0 - ext, z1 + 0.1, K)]
    return []


def attachment_model(parent, gid, att):
    """An attachment drawn in a gun model's pose: the parent supplies the display transforms."""
    boxes = [tuple(round(v, 3) if isinstance(v, float) else v for v in b) for b in attachment_boxes(gid, att)]
    return {'parent': parent, 'textures': {'a': 'craftov:item/gun_palette'}, 'elements': [element(b, '#a') for b in boxes]}


def pose_model(parent, base_display, pose):
    """Display-only variant of a gun model in one of the poses above."""
    return {'parent': parent, 'display': {
        'firstperson_righthand': posed(base_display['firstperson_righthand'], **pose),
        'firstperson_lefthand': posed(base_display['firstperson_lefthand'], left=True, **pose)}}


def iron_sights(gid):
    """(sight line height, (rear sight x, blocks from the eye)) of a gun with modelled iron sights, else
    (None, None): aiming then puts the gun's top edge under the crosshair."""
    if meshprim.has_spec(gid) and meshprim.sight_y(gid) is not None:
        eye = meshprim.spec(gid).get('eye')
        return meshprim.sight_y(gid), tuple(eye) if eye else None
    return None, None


def gun_ads_model(gid, scoped=False):
    """Aim-down-sights pose, selected client-side while the use key (right mouse) is held.

    Guns with a built-in scope (items.yml scope) look through the scope overlay instead, so the gun itself is hidden.
    """
    if scoped:
        hidden = {'rotation': [0, 0, 0], 'translation': [0, -80, 0], 'scale': [0, 0, 0]}
        return {'parent': 'craftov:item/gun/' + gid, 'display': {'firstperson_righthand': hidden, 'firstperson_lefthand': hidden}}
    sight, eye = iron_sights(gid)
    fp_r, fp_l = first_person(gid, gun_elements(gid), True, sight_y=sight, eye=eye)
    return {'parent': 'craftov:item/gun/' + gid, 'display': {'firstperson_righthand': fp_r, 'firstperson_lefthand': fp_l}}


def iron_eye(gid):
    """(model point of the eye, model units per block) with the iron sights up: the camera's position in
    the gun's own space, undoing the aimed display (rotation [0, 90, 0], so the barrel +X runs into the
    screen and +Z to the right) through the client's arm offset (0.56, -0.52, -0.72) and -0.5 centring.
    The screen centre, where shots go, is the ray from it along +X."""
    right = gun_ads_model(gid)['display']['firstperson_righthand']
    tx, ty, tz = right['translation']
    s = right['scale'][0]
    return (8 + (tz - 11.52) / s, 8 + (8.32 - ty) / s, 8 - (8.96 + tx) / s), 16 / s


# The sights coming up (WeaponService.startAds): the server runs the gun's cooldown for its ads time with
# the aiming mark on, and the item model steps through these frames while the client counts it down,
# eased in and out (the zoom the server sends alongside eases out a little, and lands with them).
ADS_RISE_FRAMES = 6


def ads_ease(t):
    return t * t * (3 - 2 * t)


# The last ADS_RISE_TAIL of that cooldown holds the final frame: the server runs it two ticks past the
# rest of the ads time (WeaponService.ADS_FRAMES_HOLD), until the client has swapped the aimed mark in,
# so the gun never drops back to the hip in between. A rise of 4 to 6 frames lands on its own tick;
# a shorter one (the quickest guns) a tick late, a longer one a tick early.
ADS_RISE_TAIL = 0.25


def ads_rise_frames(n=ADS_RISE_FRAMES):
    """(cooldown threshold, progress 0..1) per frame, the first first. The cooldown runs from 1 down
    to 0: the frames step through its first 1 - ADS_RISE_TAIL, the last one holds to the end. Once it
    has run out (and before it comes) the model is the first frame, the gun at the hip."""
    span = 1 - ADS_RISE_TAIL
    return [(max(1e-4, round(ADS_RISE_TAIL + span * (1 - (k + 1) / n), 5)) if k < n - 1 else 1e-4, round(ads_ease((k + 0.5) / n), 4))
            for k in range(n)]


def lerp_display(a, b, t):
    """A display transform t of the way from a to b (angles, offset and scale each straight across)."""
    out = {}
    for key, default in (('rotation', [0, 0, 0]), ('translation', [0, 0, 0]), ('scale', [1, 1, 1])):
        va, vb = a.get(key, default), b.get(key, default)
        out[key] = [round(x + (y - x) * t, 3) for x, y in zip(va, vb)]
    return out


def gun_rise_display(gid):
    """Where a gun with a built-in scope rises to before its mask takes over: the top of the scope
    under the crosshair, as iron sights would be."""
    r, l = first_person(gid, gun_elements(gid), True)
    return {'firstperson_righthand': r, 'firstperson_lefthand': l}


def optic_rise_display(gid, oid):
    """Where a gun with this optic rises to: a 1x sight's aimed pose, a scope's eyepiece on the crosshair."""
    gun = gun_elements(gid)
    placed, sight_y = placed_optic(gid, oid)
    if sight_y is not None:
        return gun_with_optic(gid, oid, True)['display']
    sight_y = (min(e['from'][1] for e in placed) + max(e['to'][1] for e in placed)) / 2
    r, l = first_person(gid, gun, True, sight_y=sight_y)
    return {'firstperson_righthand': r, 'firstperson_lefthand': l}


def gun_part_model(gid, part):
    """One moving part of the gun (body, mag or pump) with the gun's textures and display."""
    return {'parent': 'craftov:item/gun/' + gid, 'elements': gun_parts(gid)[part]}


def shell_model():
    boxes = [(lo[0], lo[1], lo[2], hi[0], hi[1], hi[2], RD if mat == 'shell' else BR) for lo, hi, mat in reload.SHELL]
    return {'textures': {'p': 'craftov:item/gun_palette', 'particle': 'craftov:item/gun_palette'},
            'elements': [element(b) for b in boxes]}


def reload_cooldown(reload_ticks):
    """Ticks the client counts the reload frames over, for a reload of `reload_ticks` (items.yml): the
    server starts the cooldown a tick after the reload began (WeaponService.showReload), once the stack
    carries the reload mark, so it runs one tick short. An empty magazine (x1.2), a fracture or an
    attachment stretch it and every frame still shows; the operator's sprint (x0.7) skips some."""
    return max(1, int(reload_ticks) - 1)


def reload_timeline(gid, ticks):
    """[(cooldown threshold, {part: (model, right-hand display)}, left hand)] for the reload, one frame at
    most per tick of a cooldown of `ticks` (reload.timeline, reload_cooldown). The mounted optic is not a
    part: it rides on the body's frame as an attachment. The left hand is (elements, right-hand display)
    or None while it is out of view (reload_hand); the right hand rides on the body."""
    base = gun_model(gid)['display']['firstperson_righthand']
    out = []
    for threshold, frame, progress in reload.timeline(gid, base, ticks, lift=4.0 if gid in PISTOLS else 0.0):
        parts = {}
        for part, right in frame.items():
            if part == 'optic':
                continue
            parts[part] = ('craftov:item/gun_part/shell' if part == 'shell' else part_ref(gid, part), right)
        out.append((threshold, parts, reload_hand(gid, frame, progress, base)))
    return out


def _arm_for(display, base, arm=None):
    """The direction (gun model space) a left sleeve runs in for a part shown with `display`: the one
    that points the way the sleeve does at rest (`arm` under the hip pose `base`) on the screen. A
    sleeve fixed in the gun's own space turns with it, and with the gun canted for a reload (a pump
    gun rolls it by 38 degrees) it ran across the screen and ended in mid-air."""
    arm = arm or LEFT_ARM
    if display is reload.HIDDEN:
        return arm
    rest = reload.euler_matrix(base['rotation'])
    now = reload.euler_matrix(display['rotation'])
    view = reload._apply(rest, list(arm))
    # The inverse of a rotation is its transpose.
    return tuple(sum(now[k][i] * view[k] for k in range(3)) for i in range(3))


def _shifted(elements, d):
    """Elements moved by d (model units), rotation origins too."""
    out = []
    for e in elements:
        moved = dict(e)
        moved['from'] = [round(a + b, 3) for a, b in zip(e['from'], d)]
        moved['to'] = [round(a + b, 3) for a, b in zip(e['to'], d)]
        if 'rotation' in e:
            moved['rotation'] = dict(e['rotation'], origin=[round(a + b, 3) for a, b in zip(e['rotation']['origin'], d)])
        out.append(moved)
    return out


def _centre(elements):
    """Middle of the first element (a hand's back or palm), as the point a hand is moved by."""
    e = elements[0]
    return [(a + b) / 2 for a, b in zip(e['from'], e['to'])]


def reload_hand(gid, frame, progress, base):
    """The left hand in one reload frame (reload.hand_at): (elements, right-hand display), or None while
    it is out of view with the magazine. On the magazine it rides on the magazine's own frame, built
    round the magazine at rest, so it slides out and back in with it; between the handguard and the
    magazine it moves on the body's frame, the handguard's hand for the first half of the way and the
    magazine's for the second. Whatever the gun does, the sleeve runs off the bottom of the screen the
    way it does at rest (`base`, the hip pose; _arm_for)."""
    where = reload.hand_at(gid, progress)
    hidden = reload.HIDDEN
    pistol = gid in PISTOLS and hands_spec(gid).get('fore') is None
    rest_arm = PISTOL_LEFT_ARM if pistol else LEFT_ARM
    if where[0] == 'pump':
        return fore_hand(gid, arm=_arm_for(frame['pump'], base, rest_arm)), frame['pump']
    if where[0] == 'shell':
        shell = reload.SHELL[0]
        x = (shell[0][0] + shell[1][0]) / 2
        y = shell[0][1]
        on = frame['shell'] if frame['shell'] is not hidden else frame['body']
        return hands.cup((x, y, 8.0), 0.5, _arm_for(on, base), length=2.2, thumb=False), on
    if where[0] == 'fore':
        return fore_hand(gid, arm=_arm_for(frame['body'], base, rest_arm)), frame['body']
    if where[0] == 'mag':
        mag = frame.get('mag', hidden)
        return (None if mag is hidden else (mag_hand(gid, arm=_arm_for(mag, base)), mag))
    t, travel = where[1], where[2]
    fore, mag = fore_hand(gid, arm=_arm_for(frame['body'], base, rest_arm)), mag_hand(gid, travel, arm=_arm_for(frame['body'], base))
    delta = [b - a for a, b in zip(_centre(fore), _centre(mag))]
    if t < 0.5:
        return _shifted(fore, [v * t for v in delta]), frame['body']
    return _shifted(mag, [v * (t - 1) for v in delta]), frame['body']


def frame_model(parent, right):
    return {'parent': parent, 'display': {'firstperson_righthand': right, 'firstperson_lefthand': reload.mirrored(right)}}


def gun_ai_model(gid):
    """Variant for zombie soldiers, whose arms are raised about 80 degrees (the low model)."""
    tp_r, tp_l = third_person(gid, 80)
    return {'parent': low_ref(gid), 'display': {'thirdperson_righthand': tp_r, 'thirdperson_lefthand': tp_l}}


# ---------------------------------------------------------------- first-person hands (hands.py)
# Where the sleeves run, in the gun's model space (barrel +X into the screen, +Y up, +Z right): back
# towards the camera, down and out to their side, so they leave the screen at its bottom corners.
RIGHT_ARM = (-0.6, -0.8, 0.5)
LEFT_ARM = (-0.45, -0.9, -0.6)
PISTOL_RIGHT_ARM = (-1.0, -0.42, 0.34)
PISTOL_LEFT_ARM = (-1.0, -0.5, -0.5)


def _near_width(elements, x, y, reach=0.8, default=0.55):
    """Half the gun's width (z) around side-view point (x, y): what a hand closes round there."""
    half = 0.0
    for e in elements:
        (x0, y0, z0), (x1, y1, z1) = e['from'], e['to']
        if x0 - reach <= x <= x1 + reach and y0 - reach <= y <= y1 + reach:
            half = max(half, abs(z0 - 8), abs(z1 - 8))
    return min(1.2, max(0.35, half)) if half else default


def _grip(gid):
    grip = hands_spec(gid).get('grip')
    return tuple(grip[:3]) if grip else tuple(grip_point(gid)[:2]) + (75.0,)


def grip_hand(gid, elements=None):
    """The right fist and sleeve round the pistol grip (hands.grip)."""
    els = elements or gun_elements(gid)
    x, y, angle = _grip(gid)
    arm = PISTOL_RIGHT_ARM if gid in PISTOLS else RIGHT_ARM
    return hands.fist((x, y, 8.0), angle, 0.85, _near_width(els, x, y), 1, arm)


def fore_hand(gid, elements=None, arm=None):
    """The left hand: under the handguard (hands.fore), round a vertical foregrip, or round the right
    fist on a pistol. `arm`: the way its sleeve runs, if not the usual one (a reload frame)."""
    els = elements or gun_elements(gid)
    spec = hands_spec(gid)
    fore = spec.get('fore')
    if fore is None:
        x, y, angle = _grip(gid)
        w = _near_width(els, x, y)
        a = math.radians(angle)
        # The support fist closes round the right one, a little lower and further forward.
        origin = (x + 0.35 * math.sin(a) - 0.5 * math.cos(a), y - 0.5 * math.sin(a) - 0.35 * math.cos(a), 8.0)
        return hands.fist(origin, angle, 0.85 + 0.5, w + 0.95, -1, arm or PISTOL_LEFT_ARM)
    if spec.get('fore_grip') == 'vertical':
        return hands.fist((fore[0], fore[1], 8.0), 90.0, 0.55, _near_width(els, fore[0], fore[1]), -1, arm or LEFT_ARM)
    return hands.cup((fore[0], fore[1], 8.0), _near_width(els, fore[0], fore[1] + 0.6), arm or LEFT_ARM)


def mag_hand(gid, travel=0.0, arm=None):
    """The left hand closed round the magazine's lower end, slid `travel` units out along mag_axis
    (model space of the gun at rest), for the reload; `arm` as for fore_hand."""
    mag = gun_parts(gid).get('mag') or []
    if not mag:
        return fore_hand(gid, arm=arm)
    ax, ay = meshprim.mag_axis(gid) if meshprim.has_spec(gid) else gunvox.mag_axis(gid)
    x0 = min(e['from'][0] for e in mag)
    x1 = max(e['to'][0] for e in mag)
    y0 = min(e['from'][1] for e in mag)
    y1 = max(e['to'][1] for e in mag)
    # A third of the way up the magazine, along its axis (which points out of the well).
    cx = (x0 + x1) / 2 + ax * (y1 - y0) * 0.18 + ax * travel
    cy = y0 + (y1 - y0) * 0.3 + ay * travel
    axis = math.degrees(math.atan2(-ay, -ax))
    half_depth = max(0.5, min(1.4, (x1 - x0) * 0.32))
    return hands.fist((cx, cy, 8.0), axis, half_depth, _near_width(mag, cx, cy, 0.4, 0.5), -1, arm or LEFT_ARM)


def hand_elements(gid):
    """Both hands of a gun at rest: the right fist on the grip and the left hand on the handguard."""
    els = gun_elements(gid)
    return grip_hand(gid, els) + fore_hand(gid, els)


# Aimed, a long gun is pushed out to its eye relief (the gun spec's eye: the rear sight that far in front of
# the eye). The stock and anything else wholly behind the rear sight would then sit in front of the camera,
# just under the sight line, as a slab rising from the bottom of the screen (issue #215): the aimed body
# leaves them out. The gloved hand stays.
ADS_CUT_MARGIN = 0.5


def _element_max_x(e):
    """The largest model x of an element's box after its rotation (one axis, about its origin)."""
    (x0, y0, z0), (x1, y1, z1) = e['from'], e['to']
    corners = [(x, y, z) for x in (x0, x1) for y in (y0, y1) for z in (z0, z1)]
    r = e.get('rotation')
    if r and r.get('angle'):
        a = math.radians(r['angle'])
        ox, oy, oz = r.get('origin', [8, 8, 8])
        c, sn = math.cos(a), math.sin(a)
        out = []
        for x, y, z in corners:
            x, y, z = x - ox, y - oy, z - oz
            if r['axis'] == 'y':
                x, z = x * c + z * sn, -x * sn + z * c
            elif r['axis'] == 'z':
                x, y = x * c - y * sn, x * sn + y * c
            out.append((x + ox, y + oy, z + oz))
        corners = out
    return max(x for x, _, _ in corners)


def ads_cut(gid, model):
    """`model` without the gun parts wholly behind the rear sight (see ADS_CUT_MARGIN), for the aimed body
    of a gun with modelled iron sights. Hands (texture #h) are kept."""
    try:
        spec = meshprim.spec(gid)
    except FileNotFoundError:
        spec = {}
    eye = spec.get('eye')
    if not eye:
        return model
    # ads_cut in the gun spec moves the plane (model x) for a gun whose stock reaches up to the sight.
    cut = spec.get('ads_cut', eye[0] - ADS_CUT_MARGIN)
    kept = []
    for e in model['elements']:
        faces = e.get('faces', {})
        hand = any(f.get('texture') == '#h' for f in faces.values())
        if hand or _element_max_x(e) >= cut:
            # A part the stock butted against has no rear face (meshprim leaves hidden faces out): with
            # the stock gone the eye would look into it. Close it with its front face's picture.
            if not hand and min(e['from'][0], e['to'][0]) < cut + 1 and 'west' not in faces:
                donor = faces.get('east') or faces.get('up') or next(iter(faces.values()), None)
                if donor is not None:
                    e = dict(e, faces=dict(faces, west=dict(donor)))
            kept.append(e)
    return dict(model, elements=kept)


def with_hands(model, elements):
    """A gun model (the fine or mid body, or the mid body's reload part) holding `elements` too: every pose,
    sight, kick, draw and reload frame below it in the item definition carries them, being a model that
    only changes the display of one of these."""
    out = dict(model)
    out['elements'] = list(model['elements']) + list(elements)
    out['textures'] = dict(model.get('textures', {}), h=hands.TEXTURE)
    return out


# A knife's sleeve, in view space (right, up, towards the camera): the fist is low on the right and the
# forearm runs back out of the bottom right corner. It keeps that way through the inspect (the wrist
# turns, the forearm does not), from wherever the fist is.
KNIFE_ARM_VIEW = (0.5, -0.55, 0.75)


def _knife_fist(knife):
    """(centre, handle angle) of the fist on a knife, in the flat knife's model space (the 32 x 32 sprite on
    16 x 16 units, its handle bottom left, knife_inspect.GRIP): a little down the handle from the grip
    point, round the pommel half."""
    import knife_inspect
    (gx, gy), (tx, ty) = knife_inspect.GRIP[knife]
    grip = (gx / 2.0, 16 - gy / 2.0)
    tip = (tx / 2.0, 16 - ty / 2.0)
    axis = math.degrees(math.atan2(tip[1] - grip[1], tip[0] - grip[0]))
    a = math.radians(axis)
    return (grip[0] - 0.6 * math.cos(a), grip[1] - 0.6 * math.sin(a), 8.0), axis


def knife_glove_model(knife):
    """The gloved fist round a knife's handle, posed as the knife is at rest in first person; each inspect
    frame is a child of it with the fist's displays for that frame (knife_hand_frames)."""
    import knife_inspect
    centre, axis = _knife_fist(knife)
    right = knife_inspect.BASE
    return {'textures': {'h': hands.TEXTURE, 'particle': hands.TEXTURE}, 'elements': hands.fist(centre, axis, 0.75, 0.5, 1),
            'display': {'firstperson_righthand': right, 'firstperson_lefthand': reload.mirrored(right)}}


def knife_sleeve_model():
    """A sleeve from (8, 8, 8) along +X, placed per frame by its display (knife_hand_frames)."""
    return {'textures': {'h': hands.TEXTURE, 'particle': hands.TEXTURE},
            'elements': hands.sleeve((8.0, 8.0, 8.0), (1.0, 0.0, 0.0))}


def knife_hand_frames(knife):
    """[(fist display, sleeve display)] at rest and then per inspect frame. The fist follows the knife
    through the inspect but for its spin and twist (the fingers and the wrist turn the knife; the hand
    stays), and the sleeve runs from the fist's wrist along KNIFE_ARM_VIEW whatever the fist does."""
    import knife_inspect
    import numpy as np
    centre, axis = _knife_fist(knife)
    wrist = hands.fist_wrist(centre, axis, 0.75, 0.5, 1)
    d = np.array(KNIFE_ARM_VIEW, float)
    d /= np.linalg.norm(d)
    side = np.cross(d, [0.0, 1.0, 0.0])
    sleeve_r = hands.frame(d, np.cross(side / np.linalg.norm(side), d))
    rotation = reload.to_euler(sleeve_r.tolist())
    rest = [0.0] * 8
    values = [rest] + [knife_inspect.sample(knife_inspect.KEYS[knife], (k + 1) / knife_inspect.FRAMES)
                       for k in range(knife_inspect.FRAMES)]
    out = []
    for v in values:
        fist = knife_inspect.pose(knife, [v[0], v[1], v[2], 0.0, 0.0, v[5], v[6], v[7]])
        r = np.array(reload.euler_matrix(fist['rotation']))
        s = fist['scale'][0]
        at = np.array(fist['translation']) / 16 + r @ (s * (wrist / 16 - 0.5))
        sleeve = {'rotation': rotation, 'translation': [round(float(x) * 16, 3) for x in at], 'scale': fist['scale']}
        out.append((fist, sleeve))
    return out


def reload_hand_model(elements, right):
    """The left hand of one reload frame, posed as the frame's part it holds."""
    return {'textures': {'h': hands.TEXTURE, 'particle': hands.TEXTURE}, 'elements': elements,
            'display': {'firstperson_righthand': right, 'firstperson_lefthand': reload.mirrored(right)}}


# ---------------------------------------------------------------- levels of detail
# Guns built by meshprim.py come in three levels (see there): the fine model (gun/<id>) for first
# person at rest, aiming and kicking; the mid model (gun_mid/<id>, per part gun_mid/<id>_<part>) for
# the reload and draw frames, which bake a copy each; the low model (gun_low/<id>) for third person,
# the ground, item frames and the AI. Voxel guns use their one model for all three.

def has_lods(gid):
    return meshprim.has_spec(gid)


def gun_low_model(gid):
    data = voxel_gun(gid)
    texture = gun_texture(gid)
    return {'textures': {'p': texture, 'particle': texture},
            'elements': [e for part in data['low'].values() for e in part], 'display': gun_model(gid)['display']}


def gun_mid_model(gid, part=None):
    """The mid model, whole or one moving part, with the fine model's textures and displays."""
    parts = voxel_gun(gid)['mid']
    elements = parts.get(part, []) if part else [e for p in parts.values() for e in p]
    return {'parent': 'craftov:item/gun/' + gid, 'elements': elements}


def low_ref(gid):
    return 'craftov:item/gun_low/' + gid if has_lods(gid) else 'craftov:item/gun/' + gid


def mid_ref(gid):
    return 'craftov:item/gun_mid/' + gid if has_lods(gid) else 'craftov:item/gun/' + gid


def part_ref(gid, part):
    return 'craftov:item/gun_mid/%s_%s' % (gid, part) if has_lods(gid) else 'craftov:item/gun_part/%s_%s' % (gid, part)


# ---------------------------------------------------------------- drawing the gun
# The gun coming up after a switch (WeaponService.bind): the server marks it drawing and runs its
# cooldown for the draw time, and the item model steps through these frames as the client counts it
# down, one a tick. A gun out of the hand carries the holster mark, which shows the first frame, so
# a switch shows the gun low at once, before the server has answered. The frames are baked for the
# gun's own draw time: its handling in items.yml through weapons.handling.draw in config.yml, as
# Handling.drawTicks works it out (issue #117). A sight or a part that changes the handling, or a
# server with other times, plays the same frames a little faster or slower: the cooldown property is
# a share of the whole.
DRAW_SLOW, DRAW_QUICK = 0.85, 0.25  # seconds at handling 0 and 100: weapons.handling.draw's defaults
# Where the draw starts: muzzle down and canted, swung in from the right, below the hip pose.
HOLSTER = dict(pitch=-32.0, roll=35.0, yaw=-12.0, drop=2.5, back=1.0)
DRAW_OVERSHOOT = 1.2      # easeOutBack: the muzzle comes up about 3 degrees past level, then settles


def draw_ticks(gun_spec):
    """Ticks a gun (its items.yml gun section) takes to come up: Handling.drawTicks at its handling,
    rounded half up as Java's Math.round does."""
    handling = max(0.0, min(100.0, float(gun_spec.get('handling', 65))))
    seconds = DRAW_SLOW + (DRAW_QUICK - DRAW_SLOW) * handling / 100.0
    return max(1, int(math.floor(max(0.0, seconds) * 20 + 0.5)))


def draw_pose(p):
    """The pose at progress p (0 holstered, 1 up) as posed() takes it."""
    ease = 1 - (1 - p) ** 3
    c1 = DRAW_OVERSHOOT
    back = 1 + (c1 + 1) * (p - 1) ** 3 + c1 * (p - 1) ** 2
    h = HOLSTER
    return dict(view=(round(h['pitch'] * (1 - back), 3), round(h['yaw'] * (1 - ease), 3), 0),
                roll=round(h['roll'] * (1 - ease), 3),
                shift=(0, round(-h['drop'] * (1 - ease), 3), round(h['back'] * (1 - ease), 3)))


def draw_frames(gid, ticks):
    """[(cooldown threshold, right, left)]: frame k shows during tick k of the draw (frame 0 is the
    holster pose); once the cooldown runs out the gun is at rest.

    On tick t of a cooldown of `ticks` the client reads exactly (ticks - t) / ticks and shows the entry
    with the largest threshold at or under it, so each threshold sits halfway between two ticks' values:
    a threshold on a tick's value would leave the side it falls on to float rounding, and frames would
    be skipped or shown twice (cooldown_frames checks this)."""
    base = gun_model(gid)['display']
    out = []
    for k in range(ticks):
        pose = draw_pose(k / ticks)
        out.append((round(1 - (k + 0.5) / ticks, 5), posed(base['firstperson_righthand'], **pose),
                    posed(base['firstperson_lefthand'], left=True, **pose)))
    return out


def cooldown_frames(thresholds, ticks):
    """The entry (index into `thresholds`, None for the fallback) the client shows on each tick of a
    cooldown of `ticks` ticks, worked out as it does: ItemCooldowns.getCooldownPercent in float at
    partial tick 0, then the range dispatch's largest threshold at or under that, in float too."""
    import numpy as np
    order = sorted(range(len(thresholds)), key=lambda i: np.float32(thresholds[i]))
    out = []
    for t in range(ticks):
        value = np.float32(ticks - t) / np.float32(ticks)
        shown = None
        for i in order:
            if np.float32(thresholds[i]) <= value:
                shown = i
        out.append(shown)
    return out


# ---------------------------------------------------------------- optics as attachments

def ads_display(gid, oid=None):
    """First-person displays with the sights up: iron sights (oid None), a 1x sight's window close to the
    eye; None for a magnified optic, whose mask shows instead of the gun."""
    if oid is None:
        return gun_ads_model(gid)['display']
    if optic_data(oid)[2] is None:
        return None
    return {k: v for k, v in gun_with_optic(gid, oid, True)['display'].items() if k.startswith('firstperson')}


def optic_attachment_model(parent, gid, oid):
    """The mounted optic drawn in a gun model's pose (the parent supplies the displays): its housing and,
    for a 1x sight, the glowing reticle just behind the glass."""
    placed, _ = placed_optic(gid, oid)
    model = {'parent': parent, 'textures': {'o': optic_texture(oid)}, 'elements': placed}
    if oid in RETICLE:
        model['textures']['r'] = reticle_texture(oid)
        model['elements'] = placed + [reticle_element(gid, oid)]
    return model


def gun_icon(gid):
    """Side-view 2D icon rendered from the box geometry (z horizontal, y vertical)."""
    if meshprim.has_spec(gid):
        import gunpaint
        data = meshprim.build(gid)
        return side_icon(gunpaint.side_image([e for part in data['parts'].values() for e in part], data['texture'], 4))
    if voxel_gun(gid):
        return side_icon(gunvox.side_image(gid, 4))
    boxes = GUNS[gid]()
    zs = [b[2] for b in boxes] + [b[5] for b in boxes]
    ys = [b[1] for b in boxes] + [b[4] for b in boxes]
    span_z = max(zs) - min(zs)
    span_y = max(ys) - min(ys)
    scale = min(30 / span_z, 26 / max(1, span_y))
    c = Canvas()
    oz = (32 - span_z * scale) / 2
    oy = (32 - span_y * scale) / 2
    for b in sorted(boxes, key=lambda b: -(b[3] - b[0])):
        col = rgb(GUN_PALETTE[b[6]])
        x0 = oz + (b[2] - min(zs)) * scale
        x1 = oz + (b[5] - min(zs)) * scale
        y0 = oy + (max(ys) - b[4]) * scale
        y1 = oy + (max(ys) - b[1]) * scale
        if len(b) > 7 and b[7]:
            sk = 2 if b[7][1] > 0 else -2
            c.poly([(x0, y0), (x1, y0), (x1 + sk, y1), (x0 + sk, y1)], col)
        else:
            c.box(int(round(x0)), int(round(y0)), max(int(round(x0)), int(round(x1)) - 1),
                  max(int(round(y0)), int(round(y1)) - 1), col)
    return c.outline().img


def voxel_icon(data, size=32, margin=1, tilt=30):
    """Inventory icon of a converted gun: side view (x right, y up) tilted so long guns fill the slot."""
    els = data['elements']
    x0 = min(e['from'][0] for e in els); x1 = max(e['to'][0] for e in els)
    y0 = min(e['from'][1] for e in els); y1 = max(e['to'][1] for e in els)
    big = 16
    px_per_unit = 12
    w = int((x1 - x0) * px_per_unit) + 4
    h = int((y1 - y0) * px_per_unit) + 4
    img = Image.new('RGBA', (w, h), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    for e in sorted(els, key=lambda e: e['to'][2]):
        col = shade(rgb(data['palette'][e['c']]), 1.35)
        a = (2 + (e['from'][0] - x0) * px_per_unit, 2 + (y1 - e['to'][1]) * px_per_unit)
        b = (2 + (e['to'][0] - x0) * px_per_unit - 1, 2 + (y1 - e['from'][1]) * px_per_unit - 1)
        if b[0] >= a[0] and b[1] >= a[1]:
            d.rectangle([a, b], fill=col)
    angle = tilt if (x1 - x0) / max(1e-6, y1 - y0) > 1.8 else 0
    img = img.rotate(angle, resample=Image.BICUBIC, expand=True)
    bbox = img.getbbox()
    img = img.crop(bbox)
    fit = (size - 2 * margin) / max(img.size)
    small = img.resize((max(1, round(img.size[0] * fit)), max(1, round(img.size[1] * fit))), Image.LANCZOS)
    px = small.load()
    for yy in range(small.size[1]):
        for xx in range(small.size[0]):
            r, g, b_, a = px[xx, yy]
            px[xx, yy] = (r, g, b_, 255) if a > 100 else (0, 0, 0, 0)
    c = Canvas()
    c.img.alpha_composite(small, ((size - small.size[0]) // 2, (size - small.size[1]) // 2))
    return c.outline().img


def side_icon(img, size=32, margin=1, tilt=30):
    """Inventory icon from a painted side view, tilted so long guns fill the slot."""
    w, h = img.size
    angle = tilt if w / max(1, h) > 1.8 else 0
    img = img.rotate(angle, resample=Image.BICUBIC, expand=True)
    img = img.crop(img.getbbox())
    fit = (size - 2 * margin) / max(img.size)
    small = img.resize((max(1, round(img.size[0] * fit)), max(1, round(img.size[1] * fit))), Image.LANCZOS)
    px = small.load()
    for yy in range(small.size[1]):
        for xx in range(small.size[0]):
            r, g, b_, a = px[xx, yy]
            px[xx, yy] = (min(255, int(r * 1.15) + 8), min(255, int(g * 1.15) + 8), min(255, int(b_ * 1.15) + 8), 255) if a > 100 else (0, 0, 0, 0)
    c = Canvas()
    c.img.alpha_composite(small, ((size - small.size[0]) // 2, (size - small.size[1]) // 2))
    return c.outline().img


# ---------------------------------------------------------------- containers
CONTAINERS = {
    'crate': [(1, 0, 2, 15, 9, 14, 2), (1, 9, 2, 15, 10, 14, 3), (0.8, 2, 1.8, 15.2, 3, 14.2, 3), (0.8, 6, 1.8, 15.2, 7, 14.2, 3)],
    'parcel': [(3, 0, 4, 13, 7, 12, 2), (2.95, 6.8, 7.4, 13.05, 7.2, 8.6, 9), (6, 3, 3.9, 10, 5, 4, 8)],
    'weapon_case': [(0, 0, 4, 16, 5, 12, 0), (0, 5, 4, 16, 6, 12, 1), (7, 2, 3.6, 9, 4, 4, 9), (1, 2, 3.6, 3, 4, 4, 6), (13, 2, 3.6, 15, 4, 4, 6)],
    'ammo_box': [(3, 0, 4, 13, 7, 12, 0), (2.8, 7, 3.8, 13.2, 8, 12.2, 1), (6.5, 8, 7, 9.5, 9, 9, 6), (5, 3, 3.9, 11, 5, 4, 9)],
    'med_box': [(2, 0, 4, 14, 9, 12, 8), (2, 9, 4, 14, 10, 12, 4), (7, 3, 3.9, 9, 7, 4, 7), (6, 4, 3.9, 10, 6, 4, 7), (6, 10, 7, 10, 11, 9, 6)],
    'toolbox': [(1, 0, 5, 15, 7, 11, 7), (1, 7, 5, 15, 8, 11, 6), (5, 8, 7.5, 11, 10, 8.5, 6), (1, 4, 4.9, 15, 4.5, 5, 6)],
    'computer': [(4, 0, 2, 12, 15, 14, 4), (4.5, 10, 1.9, 11.5, 13, 2, 6), (5, 5, 1.9, 7, 6, 2, 13), (3.95, 0, 1.95, 12.05, 0.5, 14.05, 6)],
    'filing_cabinet': [(2, 0, 3, 14, 22, 13, 5), (2.5, 1, 2.9, 13.5, 7, 3, 11), (2.5, 8, 2.9, 13.5, 14, 3, 11), (2.5, 15, 2.9, 13.5, 21, 3, 11),
                       (6, 4, 2.6, 10, 5, 2.9, 6), (6, 11, 2.6, 10, 12, 2.9, 6), (6, 18, 2.6, 10, 19, 2.9, 6)],
    'locker': [(2, 0, 3, 14, 30, 13, 10), (2.2, 2, 2.9, 7.8, 28, 3, 13), (8.2, 2, 2.9, 13.8, 28, 3, 13), (6.5, 14, 2.7, 7.5, 18, 2.9, 5),
               (8.5, 14, 2.7, 9.5, 18, 2.9, 5), (3, 24, 2.8, 7, 25, 2.9, 6), (9, 24, 2.8, 13, 25, 2.9, 6)],
    'safe': [(2, 0, 2, 14, 14, 14, 6), (3, 1, 1.9, 13, 13, 2, 11), (6, 5, 1.6, 10, 9, 1.9, 5), (11, 6, 1.6, 12, 8, 1.9, 9)],
    'vault': [(0.5, 0, 1, 15.5, 18, 15, 14), (1.5, 1, 0.9, 14.5, 17, 1, 12), (5, 6, 0.5, 11, 12, 0.9, 5), (7.5, 8.5, 0.2, 8.5, 9.5, 0.5, 9)],
    # The bands stop just short of the box's top and bottom: level with them, their faces fought the
    # lid's for the same pixels and the top flickered.
    'airdrop': [(0, 0, 0, 16, 14, 16, 13), (-0.2, 0.1, -0.2, 16.2, 2, 16.2, 6), (-0.2, 12, -0.2, 16.2, 13.9, 16.2, 6),
                (4, 14, 4, 12, 15, 12, 7), (6, 6, -0.4, 10, 9, -0.2, 8)],
    'body_bag': [(1, 0, 2, 15, 4, 14, 1), (2, 4, 3, 14, 5, 13, 0), (3, 2, 1.9, 13, 2.5, 2, 6)],
}


def container_model(cid):
    boxes = CONTAINERS[cid]
    return {
        'textures': {'p': 'craftov:item/box_palette', 'particle': 'craftov:item/box_palette'},
        'elements': [element(b) for b in boxes],
        'display': {
            'fixed': {'rotation': [0, 0, 0], 'translation': [0, 0, 0], 'scale': [1, 1, 1]},
            'gui': {'rotation': [30, 225, 0], 'scale': [0.55, 0.55, 0.55]},
            'ground': {'scale': [0.4, 0.4, 0.4]},
        },
    }


def dump(obj):
    return json.dumps(obj, ensure_ascii=False, separators=(',', ':'))


# ---------------------------------------------------------------- optics (attachments)
# Procedural sights are authored with the base at y=0, centred on x=0 and z=0, in model units.
# Palette for procedural optics: black, dark metal, tinted glass (translucent), emissive red.
OPTIC_PALETTE = ['#1E2023', '#3A3E44', '#5A88B033', '#FF3B30']


def _optic_box(x0, y0, z0, x1, y1, z1, c, glow=False):
    e = {'from': [x0, y0, z0], 'to': [x1, y1, z1], 'c': c}
    if glow:
        e['glow'] = True
    return e


# The window of a 1x sight seen from the eye: the far end of its housing (x), the height of the sight
# line (y) and the clear opening around it (half width and half height). When aimed, the eye is put so
# the window spans SIGHT_WINDOW of the screen's width (the issue #5 target: 18-25%), and the reticle,
# a glowing picture just behind the glass, is RETICLE_PX pixels across on a 1080-pixel-high screen.
SIGHT_WINDOW = 0.21
WINDOW_ASPECT = 1000 / 584      # fpview's window, the owner's 2000x1168
RETICLE = {'optic_reddot': dict(x=0.5, y=1.3, half_w=0.75, half_h=0.75, kind='dot', px=4),
           'optic_holo': dict(x=1.3, y=1.55, half_w=0.95, half_h=0.65, kind='holo', px=64)}
HAND_TAN = math.tan(math.radians(35))


def _reddot():
    """A compact sight: a short square hood over a low mount, the dot just behind the glass."""
    w, top, bottom, t = 0.75, 2.05, 0.55, 0.1
    return [_optic_box(-1.0, 0, -0.55, 1.0, 0.45, 0.55, 1),
            _optic_box(0.0, 0.45, -w - t, 0.5, bottom, w + t, 0),
            _optic_box(0.0, bottom, -w - t, 0.5, top + t, -w, 0), _optic_box(0.0, bottom, w, 0.5, top + t, w + t, 0),
            _optic_box(0.0, top, -w, 0.5, top + t, w, 0),
            _optic_box(0.1, 1.0, w + t, 0.4, 1.4, w + t + 0.15, 1),
            _optic_box(0.46, bottom, -w, 0.5, top, w, 2)]


def _holo():
    """A holographic sight: a flat battery box behind a short, wide hood; a ring-and-dot reticle in the glass."""
    w, top, bottom, t = 0.95, 2.2, 0.9, 0.12
    return [_optic_box(-1.6, 0, -0.8, 1.6, 0.6, 0.8, 1), _optic_box(-1.6, 0.6, -0.7, 0.5, 0.82, 0.7, 0),
            _optic_box(0.6, 0.6, -w - t, 1.3, bottom, w + t, 0),
            _optic_box(0.6, bottom, -w - t, 1.3, top + t, -w, 0), _optic_box(0.6, bottom, w, 1.3, top + t, w + t, 0),
            _optic_box(0.6, top, -w, 1.3, top + t, w, 0),
            _optic_box(1.26, bottom, -w, 1.3, top, w, 2)]


def reticle_image(kind, size=64):
    """The reticle picture of a 1x sight, red on clear: a round dot, or a ring around a dot."""
    from PIL import ImageDraw as _Draw
    big = size * 4
    img = Image.new('RGBA', (big, big), (0, 0, 0, 0))
    d = _Draw.Draw(img)
    red = (255, 52, 40, 255)
    if kind == 'dot':
        d.ellipse([0, 0, big - 1, big - 1], fill=red)
    else:
        ring = big * 3 // 64
        d.ellipse([0, 0, big - 1, big - 1], outline=red, width=ring)
        c, r = big // 2, big * 2 // 64
        d.ellipse([c - r, c - r, c + r, c + r], fill=red)
        for k in range(4):  # short ticks inside the ring, top, bottom and both sides
            if k % 2 == 0:
                x = c
                y0, y1 = (ring, ring + big // 12) if k == 0 else (big - ring - big // 12, big - ring)
                d.rectangle([x - ring // 2, y0, x + ring // 2, y1], fill=red)
    small = img.resize((size, size), Image.LANCZOS)
    px = small.load()
    for yy in range(size):
        for xx in range(size):
            r, g, b, a = px[xx, yy]
            px[xx, yy] = (255, 52, 40, 255) if a >= 110 else (0, 0, 0, 0)
    return small


def reticle_texture(oid):
    return 'craftov:item/optic/reticle_' + RETICLE[oid]['kind']


def _prism3x():
    return [_optic_box(-1.6, 0, -0.6, 1.6, 0.5, 0.6, 1), _optic_box(-1.8, 0.5, -0.75, 1.8, 2.0, 0.75, 0),
            _optic_box(1.8, 0.7, -0.85, 2.6, 2.05, 0.85, 1), _optic_box(2.55, 0.8, -0.7, 2.62, 1.95, 0.7, 2),
            _optic_box(-2.6, 0.8, -0.65, -1.8, 1.9, 0.65, 0), _optic_box(-1.0, 2.0, -0.4, 1.0, 2.3, 0.4, 1),
            _optic_box(0.2, 2.3, -0.15, 0.5, 2.45, 0.15, 3, True)]


def _shift(elements, dx, dy, dz):
    out = []
    for e in elements:
        moved = dict(e)
        moved['from'] = [round(e['from'][0] + dx, 4), round(e['from'][1] + dy, 4), round(e['from'][2] + dz, 4)]
        moved['to'] = [round(e['to'][0] + dx, 4), round(e['to'][1] + dy, 4), round(e['to'][2] + dz, 4)]
        out.append(moved)
    return out


# id -> (textured elements on '#o' with the base at y=0 centred on x=z=0, texture image,
#        sight height above the base for 1x sights or None for overlay scopes)
def optic_data(oid):
    procedural = {'optic_reddot': (_reddot, RETICLE['optic_reddot']['y']), 'optic_holo': (_holo, RETICLE['optic_holo']['y']),
                  'optic_3x': (_prism3x, None)}
    if oid in procedural:
        build, sight = procedural[oid]
        return _textured(build(), '#o'), palette_texture(OPTIC_PALETTE), sight
    if meshprim.has_spec(oid):
        data = meshprim.build(oid, '#o')
    elif os.path.exists(os.path.join(gunvox.VOXGUNS, oid + '.json')):
        data = gunvox.build(oid, '#o')
    else:
        return None
    els = data['parts']['body']
    x0 = min(e['from'][0] for e in els); x1 = max(e['to'][0] for e in els)
    y0 = min(e['from'][1] for e in els)
    cz = (min(e['from'][2] for e in els) + max(e['to'][2] for e in els)) / 2
    return _shift(els, -(x0 + x1) / 2, -y0, -cz), data['texture'], None


OPTICS = ['optic_reddot', 'optic_holo', 'optic_3x', 'optic_4x', 'optic_8x']
PISTOL_OPTICS = ['optic_reddot']
BUILTIN_SCOPES = {'dm14', 'awr'}


def optics_for(gid):
    if gid in BUILTIN_SCOPES:
        return []
    return PISTOL_OPTICS if gid in PISTOLS else OPTICS


def rail_mount(elements):
    """Top of the receiver: the most common top height over the middle of the gun, and the middle of that run."""
    x0 = min(e['from'][0] for e in elements); x1 = max(e['to'][0] for e in elements)
    length = x1 - x0
    tops = {}
    step = 0.25
    x = x0 + length * 0.25
    while x <= x0 + length * 0.62:
        top = None
        for e in elements:
            if e['from'][0] <= x < e['to'][0] and e['from'][2] <= 8.0 <= e['to'][2]:
                top = e['to'][1] if top is None else max(top, e['to'][1])
        if top is not None:
            tops[round(x, 2)] = round(top, 2)
        x += step
    if not tops:
        return (x0 + x1) / 2, 12.0
    counts = {}
    for t in tops.values():
        counts[t] = counts.get(t, 0) + 1
    best = max(counts, key=lambda t: (counts[t], -t))
    xs = sorted(k for k, t in tops.items() if t == best)
    runs, run = [], [xs[0]]
    for a, b in zip(xs, xs[1:]):
        if b - a <= step + 1e-6:
            run.append(b)
        else:
            runs.append(run)
            run = [b]
    runs.append(run)
    longest = max(runs, key=len)
    return (longest[0] + longest[-1]) / 2, best


def _textured(elements, tex):
    out = []
    for e in elements:
        el = {'from': [round(v, 3) for v in e['from']], 'to': [round(v, 3) for v in e['to']],
              'faces': {f: {'uv': uv(e['c']), 'texture': tex} for f in ('north', 'south', 'east', 'west', 'up', 'down')}}
        if e.get('glow'):
            el['light_emission'] = 15
        out.append(el)
    return out


def optic_texture(oid):
    return 'craftov:item/optic/' + oid + '_skin'


def optic_skin_image(oid):
    return optic_data(oid)[1]


def placed_optic(gid, oid):
    """The optic's elements sitting on the gun's top rail, plus its sight line height (None for scopes)."""
    optic, _, sight = optic_data(oid)
    mx, my = gun_rail(gid)
    return _shift(optic, mx, my, 8), (None if sight is None else my + sight)


def gun_rail(gid):
    """Where an optic's base sits: the gun spec's rail, else the flattest stretch of the top."""
    if meshprim.has_spec(gid) and meshprim.rail(gid):
        return meshprim.rail(gid)
    return rail_mount(gun_elements(gid))


def _gun_scale(gid):
    return {'rifle': 0.6, 'smg': 0.66, 'pistol': 0.72}[_gun_class(gid)]


def sight_window(gid, oid):
    """A 1x sight's window on this gun, in the gun's model units: the far end of the housing (x), the
    sight line (y) and the opening (y0..y1 high, z0..z1 wide)."""
    r = RETICLE[oid]
    mx, my = gun_rail(gid)
    return {'x': mx + r['x'], 'y': my + r['y'], 'y0': my + r['y'] - r['half_h'], 'y1': my + r['y'] + r['half_h'],
            'z0': 8 - r['half_w'], 'z1': 8 + r['half_w']}


def sight_eye(gid, oid):
    """(model x, blocks): how far in front of the eye the window's far end goes when aimed, so the window
    spans SIGHT_WINDOW of the screen's width (the hand is drawn at a fixed 70 degree field of view)."""
    win = sight_window(gid, oid)
    width = (win['z1'] - win['z0']) * _gun_scale(gid) / 16
    return win['x'], width / (SIGHT_WINDOW * 2 * HAND_TAN * WINDOW_ASPECT)


def reticle_element(gid, oid):
    """The reticle: a glowing picture just in front of the glass, centred on the sight line, sized so it
    is RETICLE px pixels across on a 1080-pixel-high screen at the distance the sight is aimed at."""
    r = RETICLE[oid]
    win = sight_window(gid, oid)
    x_at, front = sight_eye(gid, oid)
    x = win['x'] - 0.06
    dist = front - (x_at - x) * _gun_scale(gid) / 16
    side = r['px'] / 1080 * 2 * HAND_TAN * dist * 16 / _gun_scale(gid)
    h = side / 2
    face = {'uv': [0, 0, 16, 16], 'texture': '#r'}
    return {'from': [round(x, 4), round(win['y'] - h, 5), round(8 - h, 5)], 'to': [round(x, 4), round(win['y'] + h, 5), round(8 + h, 5)],
            'shade': False, 'light_emission': 15, 'faces': {'west': face, 'east': face}}


def gun_with_optic(gid, oid, ads):
    """Gun plus mounted optic. Hip pose uses the bare gun's bounds so the gun stays put; ADS lines up the
    sight, a 1x sight close to the eye (see sight_eye) with its reticle just behind the glass."""
    gun = gun_elements(gid)
    placed, sight_y = placed_optic(gid, oid)
    texture = gun_texture(gid)
    model = {'textures': {'p': texture, 'o': optic_texture(oid), 'particle': texture}, 'elements': gun + placed}
    if oid in RETICLE:
        model['textures']['r'] = reticle_texture(oid)
        model['elements'] = gun + placed + [reticle_element(gid, oid)]
    display = dict(gun_model(gid)['display'])
    if ads:
        if sight_y is None:
            hidden = {'rotation': [0, 0, 0], 'translation': [0, -80, 0], 'scale': [0, 0, 0]}
            display['firstperson_righthand'] = hidden
            display['firstperson_lefthand'] = hidden
        else:
            r, l = first_person(gid, gun, True, sight_y=sight_y, eye=sight_eye(gid, oid) if oid in RETICLE else None)
            display['firstperson_righthand'] = r
            display['firstperson_lefthand'] = l
    model['display'] = display
    return model


def optic_item_model(oid):
    """The optic as a loose item (held or on the ground)."""
    optic, _, _ = optic_data(oid)
    return {'textures': {'o': optic_texture(oid), 'particle': optic_texture(oid)}, 'elements': _shift(optic, 8, 6, 8),
            'display': {'firstperson_righthand': {'rotation': [0, 90, 0], 'translation': [0, 2, 0], 'scale': [1.4, 1.4, 1.4]},
                        'thirdperson_righthand': {'rotation': [0, 90, 90], 'translation': [0, 2, 1], 'scale': [1.2, 1.2, 1.2]},
                        'ground': {'translation': [0, 2, 0], 'scale': [1, 1, 1]},
                        'fixed': {'rotation': [0, 180, 0], 'scale': [1.5, 1.5, 1.5]}}}


# The dark ring around a magnified scope's view: a square picture with a round hole, drawn with the
# hand. The hand is projected at a fixed 70 degree field of view with the window's own aspect, so the
# hole stays round at any window shape (the camera overlay, stretched over the window, would not) and
# the same size at any zoom. The quad is MASK_DIST blocks in front of the eye and covers windows up to
# 2.5:1; the hole's radius is MASK_HOLE of the screen height, as the reticles assume (ui.SCOPE_HOLE).
MASK_DIST = 0.45
MASK_HALF = 14.0          # model units either side of the centre: the quad is 28 units across
MASK_SIZE = 1024
MASK_BASE = 0.45
MASK_HOLE = {'optic_3x': 0.47, 'optic_4x': 0.45, 'optic_8x': 0.43}
MASK_TEXTURE = 'craftov:item/scope/mask'


def mask_hole_fraction():
    """The hole's radius as a share of the quad's half side, at the base size (MASK_BASE)."""
    quad = MASK_HALF / 16 / MASK_DIST
    hole = 2 * MASK_BASE * math.tan(math.radians(35))
    return hole / quad


def mask_image(size=MASK_SIZE):
    """Black, with a clear round hole and a soft dark edge just inside it, like looking down a tube."""
    import numpy as np
    yy, xx = np.mgrid[0:size, 0:size] + 0.5
    r = np.hypot(xx - size / 2, yy - size / 2) / (size / 2)
    hole = mask_hole_fraction()
    edge = 0.035 * hole
    a = np.clip((r - (hole - edge)) / edge, 0, 1) ** 1.6
    alpha = np.where(r >= hole, 255, (a * 235).astype(np.uint8)).astype(np.uint8)
    rgba = np.zeros((size, size, 4), np.uint8)
    rgba[..., 3] = alpha
    return Image.fromarray(rgba, 'RGBA')


def scope_mask_model(oid):
    """The mask posed straight ahead in first person only (both hands: it sits on the view axis)."""
    scale = round(MASK_HOLE[oid] / MASK_BASE, 4)
    lo, hi = 8 - MASK_HALF, 8 + MASK_HALF
    face = {'uv': [0, 0, 16, 16], 'texture': '#m'}
    fp = {'rotation': [0, 0, 0], 'translation': [-8.96, 8.32, round(16 * (0.72 - MASK_DIST), 3)], 'scale': [scale] * 3}
    display = {k: HIDDEN for k in ('thirdperson_righthand', 'thirdperson_lefthand', 'ground', 'fixed', 'head', 'gui')}
    display['firstperson_righthand'] = fp
    display['firstperson_lefthand'] = fp
    return {'textures': {'m': MASK_TEXTURE, 'particle': MASK_TEXTURE},
            'elements': [{'from': [lo, lo, 8], 'to': [hi, hi, 8], 'shade': False, 'faces': {'south': face, 'north': face}}],
            'display': display}


def optic_icon(oid):
    if meshprim.has_spec(oid):
        import gunpaint
        data = meshprim.build(oid)
        return side_icon(gunpaint.side_image(data['parts']['body'], data['texture'], 4), tilt=0)
    if os.path.exists(os.path.join(gunvox.VOXGUNS, oid + '.json')):
        return side_icon(gunvox.side_image(oid, 4), tilt=0)
    procedural = {'optic_reddot': _reddot, 'optic_holo': _holo, 'optic_3x': _prism3x}[oid]()
    return voxel_icon({'elements': procedural, 'palette': [p[:7] for p in OPTIC_PALETTE]}, tilt=0)
