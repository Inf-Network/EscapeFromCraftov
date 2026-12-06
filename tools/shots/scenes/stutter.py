"""Frame pacing with a real client (issue #211: "aiming and firing stutter, running too"), macOS only.

Times every frame the client draws while it stands still, sprints, sprints firing from the hip, and
fires full auto with the sights up, on the private range. Arg: the gun (default m4c). Prints one line
per phase:

  [stutter] <phase> frames=<n> mean=<ms> p50 p95 p99 max over33=<frames> over50=<frames>

and the trigger's capture-cell resends over the same time if the server logs them (debug).
Compare two builds by running the scene on each.
"""
import re
import time


def _pos(s, selector):
    out = s.rcon(f'execute as {s.name} at @s run data get entity {selector} Pos')
    m = re.search(r'\[(-?[\d.]+)d, (-?[\d.]+)d, (-?[\d.]+)d\]', out)
    return tuple(float(v) for v in m.groups()) if m else None


def _tp(s, x, y, z, yaw, pitch):
    s.rcon(f'execute as {s.name} at @s run tp @s {x:.3f} {y:.3f} {z:.3f} {yaw} {pitch}')
    time.sleep(0.8)


def _log(s):
    return s.cfg.server_dir / 'logs' / 'latest.log'


def _shot_ticks(s, since):
    """Server ticks of the rounds fired since a log offset (needs debug: true)."""
    with open(_log(s), 'rb') as f:
        f.seek(since)
        text = f.read().decode('utf-8', 'replace')
    return [int(m.group(1)) for m in re.finditer(rf'\[debug\] {s.name} shot .* tick=(\d+)', text)]


def _phase(s, label, act, seconds):
    since = _log(s).stat().st_size
    s.frames_start()
    act(seconds)
    f = s.frames_stop()
    time.sleep(0.5)
    ticks = _shot_ticks(s, since)
    gaps = [b - a for a, b in zip(ticks, ticks[1:])]
    print(f'[stutter] {label:<12} frames={f["count"]:<4} mean={f["mean"]:.1f} p99={f["p99"]:.1f} max={f["max"]:.1f} '
          f'over33={f["over33"]} | rounds={len(ticks)} gaps={sorted(set(gaps))} longest={max(gaps) if gaps else 0}',
          flush=True)
    return f


def run(s):
    gun = s.arg or 'm4c'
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
    if not me:
        raise RuntimeError('no position on the range')
    s.give(gun)
    time.sleep(0.8)
    s.hold(gun)
    time.sleep(0.8)
    s.key('q')
    time.sleep(5)
    runway = (me[0] + 6, me[1], me[2] - 1, 90, 0)

    def still(t):
        time.sleep(t)

    # Sprint by tapping W twice, not with left Ctrl: on macOS the vanilla client turns Ctrl + left
    # click into a right click (MouseHandler's fake right mouse), so Ctrl-sprinting Mac players aim
    # instead of firing.
    def sprint_down():
        s.down('w')
        time.sleep(0.06)
        s.up('w')
        time.sleep(0.06)
        s.down('w')

    def sprint(t):
        sprint_down()
        time.sleep(t)
        s.up('w')

    def sprint_fire(t):
        sprint_down()
        with s.mouse(1):
            time.sleep(t)
        s.up('w')

    def ads_fire(t):
        with s.mouse(3):
            time.sleep(0.6)
            with s.mouse(1):
                time.sleep(t)

    def sprint_then_fire(t):
        sprint_down()
        time.sleep(0.5)
        with s.mouse(1):
            time.sleep(t)
        s.up('w')

    def walk_fire(t):
        s.down('w')
        with s.mouse(1):
            time.sleep(t)
        s.up('w')

    phases = (s.arg2 if hasattr(s, 'arg2') else None) or 'still,sprint,sprint-fire,sprint-then-fire,walk-fire,ads-fire'
    acts = {'still': still, 'sprint': sprint, 'sprint-fire': sprint_fire, 'sprint-then-fire': sprint_then_fire,
            'walk-fire': walk_fire, 'ads-fire': ads_fire}
    for name in phases.split(','):
        if name == 'ads-fire':
            _tp(s, me[0], me[1], me[2], 180, 0)
        else:
            _tp(s, *runway)
        if 'fire' in name:
            s.key('q')
            time.sleep(3)
        _phase(s, name, acts[name], 1.5)
