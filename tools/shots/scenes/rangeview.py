"""The private range's buildings (#223), the GUI hidden.

Shots: rangeview-spawn (where the range puts you: down the silhouette lane to the 50 m calibration
target in its frame), rangeview-gallery (the firing gallery along its length from the east: the rail,
the weapon rack and the gun wall), rangeview-lanes (the three lanes from over the gallery roof, the
baffles over them), rangeview-west (the moving lane from its west end), rangeview-far (from the far end
of the long lanes back to the gallery), rangeview-scope (the calibration target through the 4x scope).
"""

import math
import pathlib
import re

# The range helpers of the optics scene (scenes are run as plain files, not imported as a package).
_optics = {'__file__': str(pathlib.Path(__file__).with_name('optics.py'))}
exec(compile(pathlib.Path(_optics['__file__']).read_text(encoding='utf-8'), _optics['__file__'], 'exec'), _optics)
enter_range = _optics['enter_range']
arm = _optics['arm']

EYE = 1.62


def place(s, x, y, z, at):
    """Stands the camera's feet at (x, y, z) on the range looking at the point `at`."""
    dx, dy, dz = at[0] - x, at[1] - (y + EYE), at[2] - z
    yaw = -math.degrees(math.atan2(dx, dz))
    pitch = -math.degrees(math.atan2(dy, math.hypot(dx, dz)))
    s.rcon(f'execute in minecraft:craftov_range run tp {s.name} {x} {y} {z} {yaw:.2f} {pitch:.2f}')


def run(s):
    enter_range(s)
    pos = re.findall(r'(-?[\d.]+)d', s.data('Pos') or '')
    dx = round(float(pos[0]) - 14.5) if pos else 0
    s.select(2)  # the knife: nothing big in the hand
    s.wait(1)
    s.clear_chat()
    s.key('F1')
    try:
        place(s, dx + 14.5, 65, -5.5, (dx + 14.5, 65 + EYE, -55.5))
        s.wait(3)
        s.shot('rangeview-spawn')
        place(s, dx + 23.0, 65, -2.0, (dx - 20, 65.5, -6))
        s.wait(2)
        s.shot('rangeview-gallery')
        s.rcon(f'gamemode spectator {s.name}')
        s.wait(0.5)
        place(s, dx + 2.0, 74, 1.0, (dx - 4, 64, -30))
        s.wait(3)
        s.shot('rangeview-lanes')
        place(s, dx - 34.0, 69, -8.0, (dx - 12, 65, -38))
        s.wait(2)
        s.shot('rangeview-west')
        place(s, dx + 6.0, 70, -60.0, (dx + 6, 66, -10))
        s.wait(3)
        s.shot('rangeview-far')
        s.rcon(f'gamemode adventure {s.name}')
        s.wait(0.5)
    finally:
        s.key('F1')
    # Through the 4x scope at the calibration target, with the field of view the reticles are drawn for.
    s.cmd('cv fov 70 100')
    s.wait(0.5)
    arm(s, 'm4c', 'optic_4x')
    place(s, dx + 14.5, 65, -5.5, (dx + 14.5, 65 + EYE, -55.5))
    s.wait(1.5)
    s.clear_chat()
    with s.mouse(3):
        s.wait(1.5)
        s.shot('rangeview-scope')
    s.lobby()
