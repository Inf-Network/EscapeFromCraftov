"""Every gun aimed, on the private range (issue #215: a gun's own body filling the view when aimed).

Shots ads-<gun> (right mouse held, sights up) and ads-<gun>-fire (a round fired while aimed, the
frame after) for each gun. Run it at the fields of view players use: SHOTS_FOV=85 (or 70, 100, 110).
Arg: guns separated by commas (default every gun).
"""
import re
import time

GUNS = 'p18,d50,sv9,v57,k47,m4c,scr,kl7,r12,dm14,awr'


def _pos(s, selector):
    out = s.rcon(f'execute as {s.name} at @s run data get entity {selector} Pos')
    m = re.search(r'\[(-?[\d.]+)d, (-?[\d.]+)d, (-?[\d.]+)d\]', out)
    return tuple(float(v) for v in m.groups()) if m else None


def run(s):
    guns = (s.arg or GUNS).split(',')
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
    for gun in guns:
        s.give(gun)
        time.sleep(0.6)
        s.hold(gun)
        time.sleep(0.6)
        s.key('q')
        time.sleep(4)
        s.rcon(f'execute as {s.name} at @s run tp @s {me[0]:.3f} {me[1]:.3f} {me[2]:.3f} 180 0')
        time.sleep(1.0)
        s.clear_chat()
        with s.mouse(3):
            time.sleep(1.3)
            s.shot(f'ads-{gun}')
            with s.mouse(1):
                time.sleep(0.12)
                s.shot(f'ads-{gun}-fire', quick=True)
            time.sleep(0.5)
        time.sleep(0.6)
