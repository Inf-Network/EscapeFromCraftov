"""The hard map 赤渊地热站 (#222), seen from around the map in a 机密 raid.

The player queues for it at 机密 (an armour vest brings the gear value up to the 机密 bar), lands,
and is turned into a spectator to fly between viewpoints with the GUI hidden. Shots: chiyuan-overview
(from over the south cliffs: the whole caldera at dusk), chiyuan-rift (the lava rift and the road
bridge), chiyuan-spire (the control spire from its plaza), chiyuan-turbines (inside the turbine hall),
chiyuan-towers (the cooling towers across the rift), chiyuan-vault (the vault and its lava window),
chiyuan-depot (the rail depot and the tunnel portal), chiyuan-slag (the slag yard), chiyuan-logistics
(the warehouse and the truck yard), chiyuan-pump (the settling basin and the pump house). Then back
into the raid as a player, out through the north tunnel.

The arg picks a single viewpoint by its name (without the chiyuan- prefix).
"""

import math
import time

EYE = 1.62
VIEWS = [
    # name, camera (x, y, z), looking at (x, y, z)
    ('overview', (92, 132, 168), (92, 62, 70)),
    ('rift', (104, 71, 76), (88, 63, 52)),
    ('spire', (76, 67, 132), (92, 78, 96)),
    ('turbines', (37.5, 74, 99.5), (46, 66, 80)),
    ('towers', (118, 76, 62), (148, 80, 26)),
    ('vault', (93.5, 61, 101.5), (92.5, 60.5, 108)),
    ('depot', (46, 74, 44), (26, 68, 8)),
    ('slag', (104, 78, 124), (132, 66, 156)),
    ('logistics', (72, 74, 176), (40, 68, 142)),
    ('pump', (120, 74, 102), (142, 64, 82)),
]


def place(s, cam, at):
    """Puts the (spectating) camera's eye at `cam`, looking at the point `at`."""
    x, y, z = cam
    dx, dy, dz = at[0] - x, at[1] - y, at[2] - z
    yaw = -math.degrees(math.atan2(dx, dz))
    pitch = -math.degrees(math.atan2(dy, math.hypot(dx, dz)))
    s.rcon(f'execute as {s.name} at @s run tp @s {x} {y - EYE:.2f} {z} {yaw:.2f} {pitch:.2f}')


def run(s):
    before = s.raids()
    if not s.in_raid():
        s.lobby()
        s.rcon(f'cv give {s.name} armor_4 1')
        s.wait(1.5)
        # Typed again if the chat key was swallowed (a screen that was still closing).
        for _ in range(3):
            s.cmd('cv queue chiyuan CONFIDENTIAL SOLO')
            deadline = time.time() + 40
            while time.time() < deadline and not s.in_raid():
                time.sleep(1)
            if s.in_raid():
                break
        s.wait_until(s.in_raid, 60, 'the 赤渊地热站 raid to start')
    mine = s.raids() - before or s.raids()
    try:
        s.wait(9)  # the insertion camera is over
        s.rcon(f'gamemode spectator {s.name}')
        s.wait(1)
        s.key('F1')
        for name, cam, at in VIEWS:
            if s.arg and s.arg != name:
                continue
            place(s, cam, at)
            s.wait(10 if name == 'overview' else 4)  # chunks load and light settles
            s.shot('chiyuan-' + name)
        s.key('F1')
    finally:
        s.rcon(f'gamemode adventure {s.name}')
        s.wait(1)
        s.extract('chiyuan', mine)
