"""Block outlines (issue #213): nothing the crosshair rests on may show the vanilla selection box.

On the private range: empty-handed facing a block at arm's length (a real block), then holding a gun
(the trigger's invisible capture cells in front of the crosshair). Shots: outline-block, outline-gun.
Arg: the gun (default m4c).
"""
import re
import time


def _pos(s, selector):
    out = s.rcon(f'execute as {s.name} at @s run data get entity {selector} Pos')
    m = re.search(r'\[(-?[\d.]+)d, (-?[\d.]+)d, (-?[\d.]+)d\]', out)
    return tuple(float(v) for v in m.groups()) if m else None


def run(s):
    gun = s.arg or 'm4c'
    s.lobby()
    s.rcon(f'execute as {s.name} at @s run tp @s 9.5 65 -6 0 0')
    time.sleep(1.5)
    station = _pos(s, '@e[type=interaction,sort=nearest,limit=1]')
    s.rcon(f'execute as {s.name} at @s run tp @s {station[0]:.3f} {station[1]:.3f} {station[2] - 2.5:.3f} 0 10')
    time.sleep(0.8)
    with s.mouse(3):
        time.sleep(0.2)
    s.wait_until(lambda: 'craftov_range' in s.dimension(), 20, 'the range')
    time.sleep(2)
    me = _pos(s, '@s')
    # Empty hand, looking down at the floor a block and a half ahead: the floor block gets the box.
    s.key('8')
    s.rcon(f'execute as {s.name} at @s run tp @s {me[0]:.3f} {me[1]:.3f} {me[2]:.3f} 180 55')
    time.sleep(1.5)
    s.clear_chat()
    s.shot('outline-block')
    s.give(gun)
    time.sleep(0.8)
    s.hold(gun)
    time.sleep(1.0)
    s.rcon(f'execute as {s.name} at @s run tp @s {me[0]:.3f} {me[1]:.3f} {me[2]:.3f} 180 0')
    time.sleep(1.5)
    s.shot('outline-gun')
