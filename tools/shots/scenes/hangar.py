"""The operations hangar the lobby is in (#223), from around the hall with the GUI hidden.

Shots: hangar-spawn (where players land: the pad in front of the hangar door, looking up the hall
at the briefing table and the command wall), hangar-overview (from high in the south-west corner),
hangar-command (the command wall's map screen and the deploy station under it), hangar-west (the
logistics wing: stash, trader with guns on its wall, market), hangar-east (the personnel wing:
escort, operator lockers, the collection's pedestals), hangar-range (the range entrance's gun cage
east of the table), hangar-rank (the podium and the leaderboard by the door), hangar-roof (the
copper vault, its ribs, skylights and lanterns, looking up).

The arg picks a single shot by its name (without the hangar- prefix).
"""

import math

EYE = 1.62
VIEWS = [
    ('spawn', (0.5, 66.62, 18.5), (0.5, 67, 0)),
    ('overview', (-22, 78, 21), (2, 65, -6)),
    ('command', (0.5, 67.5, 0), (0.5, 70, -22)),
    ('west', (2, 67.5, 1), (-20, 66, 1)),
    ('east', (-1, 67.5, 1), (20, 66, 1)),
    ('range', (2, 67, -1), (12, 66, -5)),
    ('trader', (-13, 67, 1.5), (-21, 67.5, 1)),
    ('rank', (0, 67, 8), (7.5, 67, 19)),
    ('roof', (0.5, 66, 4), (0.5, 82, -8)),
    ('relics', (15.5, 67.6, 11.5), (20, 67.4, 11.5)),
    ('stations', (-11, 67.6, 1.5), (-15.5, 67, 1.5)),
    ('stations2', (10, 67.6, 1.5), (15.5, 67, 1.5)),
    ('podium', (4, 67.4, 12), (7.5, 66.8, 16.5)),
    ('rack', (6, 67.2, -2), (9.5, 66.6, -4.5)),
    ('stairs', (-11.5, 68, 16.5), (-22, 67.5, 20.5)),
]


def place(s, cam, at):
    """Puts the camera's eye at `cam` (the player made a spectator), looking at the point `at`."""
    x, y, z = cam
    dx, dy, dz = at[0] - x, at[1] - y, at[2] - z
    yaw = -math.degrees(math.atan2(dx, dz))
    pitch = -math.degrees(math.atan2(dy, math.hypot(dx, dz)))
    s.rcon(f'execute in minecraft:craftov_lobby run tp {s.name} {x} {y - EYE:.2f} {z} {yaw:.2f} {pitch:.2f}')


def run(s):
    s.lobby()
    s.rcon(f'gamemode spectator {s.name}')
    s.wait(1)
    s.clear_chat()
    s.key('F1')
    try:
        for name, cam, at in VIEWS:
            if s.arg and s.arg != name:
                continue
            place(s, cam, at)
            s.wait(2.5)
            s.shot('hangar-' + name)
    finally:
        s.key('F1')
        s.rcon(f'gamemode adventure {s.name}')
        s.lobby()
