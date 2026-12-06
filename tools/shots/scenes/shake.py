"""Camera motion frame by frame (issue #211: "aiming and firing stutter, running too"), macOS only.

Grabs a grey band across the middle of every frame the client draws (the agent's strip command)
while it fires full auto with the sights up, fires from the hip standing, and sprints, then measures
how far the picture moved between frames (phase correlation; screen pixels at the strip's 1/4 scale)
and writes them to tools/shots/out/shake-<phase>.strips. Measure them with the system python3
(numpy): python3 tools/shots/shakeview.py tools/shots/out/shake-*.strips

A smooth camera moves by similar amounts frame to frame; a camera turned by the server 20 times a
second jumps on one frame and stands still on the next two or three. Run with SHOTS_JOIN through
tools/shots/lagrelay.py to see the same with network delay. Arg: the gun (default m4c).
"""
import re
import time

from pathlib import Path


def _pos(s, selector):
    out = s.rcon(f'execute as {s.name} at @s run data get entity {selector} Pos')
    m = re.search(r'\[(-?[\d.]+)d, (-?[\d.]+)d, (-?[\d.]+)d\]', out)
    return tuple(float(v) for v in m.groups()) if m else None


def _tp(s, x, y, z, yaw, pitch):
    s.rcon(f'execute as {s.name} at @s run tp @s {x:.3f} {y:.3f} {z:.3f} {yaw} {pitch}')
    time.sleep(0.8)


def _phase(s, label, act, seconds, out_dir):
    path = out_dir / f'shake-{label}.strips'
    s.strip_start()
    act(seconds)
    n = s.strip_stop(path)
    print(f'[shake] {label} {n} frames -> {path}', flush=True)


def run(s):
    gun = s.arg or 'm4c'
    out_dir = Path(s.cfg.server_dir).parent.parent / 'tools' / 'shots' / 'out'
    out_dir.mkdir(parents=True, exist_ok=True)
    s.lobby()
    s.rcon(f'execute as {s.name} at @s run tp @s 9.5 65 -6 0 0')
    time.sleep(1.5)
    station = _pos(s, '@e[type=interaction,sort=nearest,limit=1]')
    if station is None:
        raise RuntimeError('no range station near the lobby spawn')
    _tp(s, station[0], station[1], station[2] - 2.5, 0, 10)
    with s.mouse(3):
        time.sleep(0.2)
    s.wait_until(lambda: 'craftov_range' in s.dimension(), 20, 'the range')
    time.sleep(2)
    me = _pos(s, '@s')
    s.give(gun)
    time.sleep(0.8)
    s.hold(gun)
    time.sleep(0.8)
    s.key('q')
    time.sleep(4)

    def ads_fire(t):
        with s.mouse(3):
            time.sleep(0.7)
            with s.mouse(1):
                time.sleep(t)
            time.sleep(0.8)  # the return after the burst

    def hip_fire(t):
        with s.mouse(1):
            time.sleep(t)
        time.sleep(0.8)

    def sprint(t):
        s.down('w')
        time.sleep(0.06)
        s.up('w')
        time.sleep(0.06)
        s.down('w')
        time.sleep(t)
        s.up('w')

    _tp(s, me[0], me[1], me[2], 180, 0)
    _phase(s, 'ads-fire', ads_fire, 1.0, out_dir)
    s.key('q')
    time.sleep(3.5)
    _tp(s, me[0], me[1], me[2], 180, 0)
    _phase(s, 'hip-fire', hip_fire, 1.0, out_dir)
    _tp(s, me[0] + 6, me[1], me[2] - 1, 90, 0)
    _phase(s, 'sprint', sprint, 2.0, out_dir)
