"""The kill feed (issue #217), on the private range under a bright sky: sample lines with long names
(/cv feed <player> sample), shot right away. Shot: killfeed."""
import re
import time


def _pos(s, selector):
    out = s.rcon(f'execute as {s.name} at @s run data get entity {selector} Pos')
    m = re.search(r'\[(-?[\d.]+)d, (-?[\d.]+)d, (-?[\d.]+)d\]', out)
    return tuple(float(v) for v in m.groups()) if m else None


def run(s):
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
    s.rcon(f'execute as {s.name} at @s run tp @s {me[0]:.3f} {me[1]:.3f} {me[2]:.3f} 180 -35')
    time.sleep(1)
    s.clear_chat()
    s.rcon(f'cv feed {s.name} sample')
    time.sleep(0.6)
    s.shot('killfeed')
