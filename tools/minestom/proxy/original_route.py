"""Walk the original Proving Ground terrain using normal controls and read-only telemetry."""
import hashlib
import math
import re
import shutil
import time


def first_bay(source, target):
    # Pin the exact export. Remove only the remaining groups and keep the first three
    # complete spawn records, all other YAML bytes and every region file intact.
    relative = 'maps/proving.yml'
    data = (source / relative).read_bytes()
    if hashlib.sha256(data).hexdigest() != '9bb735367c0079e7077aa2fbe3b5a36d1521096e0396ed3b63c56a9b7d3dd023':
        raise RuntimeError('Unexpected Proving Ground export')
    start = data.index(b'- x: 43.5\n', data.index(b'spawns:\n'))
    end = data.index(b'extracts:\n', start)
    restricted = data[:start] + data[end:]
    if hashlib.sha256(restricted).hexdigest() != '13a1ffbcd1835a2bd4b1acb0d6a9779da2762924876b6efdfe0bc920a01c74cc':
        raise RuntimeError('Unexpected first bay fixture')
    if any(p.is_symlink() for p in source.rglob('*')):
        raise RuntimeError('Expected local map files')
    shutil.copytree(source, target)
    (target / relative).write_bytes(restricted)
    files = [p.relative_to(source) for p in source.rglob('*') if p.is_file()]
    for path in files:
        expected = restricted if str(path) == relative else (source / path).read_bytes()
        if (target / path).read_bytes() != expected:
            raise RuntimeError('Unexpected change in the first bay copy')
    print('PASS original terrain and', len(files), 'files checked, first bay fixture SHA-256',
          hashlib.sha256(restricted).hexdigest(), flush=True)


def facing_north(yaw):
    return math.isfinite(yaw) and abs(abs(yaw) - 180) <= .2


def check_heading(y, yaw):
    if not math.isfinite(y) or abs(y - 65) > .25 or not facing_north(yaw):
        raise RuntimeError(f'Unexpected route elevation or heading {y} {yaw}')


def latest(client, after=0):
    with (client.run / 'game/console.log').open('rb') as records:
        records.seek(0, 2)
        records.seek(max(after, records.tell() - 16384))
        # The last printf can be in progress when the observer reads the log.
        row = rb'^ROUTE ' + re.escape(client.name.encode()) + rb' ((?:-?\d+\.\d+ ){3}-?\d+\.\d+)\r?\n'
        rows = re.findall(row, records.read(), re.M)
    if not rows:
        raise RuntimeError('No position for this disposable client')
    x, y, z, yaw = map(float, rows[-1].split())
    check_heading(y, yaw)
    return x, z


def check_stationary(client, expected, offset):
    # Read the entire interval. A transient turn can disappear from the tail by the time
    # the leader has relaunched. Only the seated teammate must stay still throughout.
    with (client.run / 'game/console.log').open('rb') as records:
        records.seek(offset)
        data = records.read().rpartition(b'\n')[0].splitlines()
    prefix = b'ROUTE ' + client.name.encode() + b' '
    samples = incoming = outgoing = 0
    for line in data:
        if line.startswith(prefix):
            x, y, z, yaw = map(float, line[len(prefix):].split())
            check_heading(y, yaw)
            if (x, z) != expected:
                raise RuntimeError(f'Stationary teammate moved to {x}, {z}')
            samples += 1
        elif line.startswith(b'HEADING B '):
            _, _, kind, yaw, pitch = line.split()
            if kind in (b'move', b'turn'):
                incoming += 1
                if not facing_north(float(yaw)):
                    raise RuntimeError(f'Stationary teammate sent heading {float(yaw)} pitch {float(pitch)}')
            else:
                outgoing += 1
    if not samples:
        raise RuntimeError('No stationary teammate observations during reconnect')
    print('PASS original stationary teammate samples', samples, 'incoming looks', incoming, 'outgoing corrections', outgoing, flush=True)


def check_bays(a, b, after=0):
    left, right = latest(a, after), latest(b, after)
    for group in range(4):
        if (left, right) == ((13.5 + 30 * group, 95.5), (15.5 + 30 * group, 96.5)):
            print('PASS original Proving Ground group', group + 1, left, right, flush=True)
            return left, right
    raise RuntimeError(f'Unexpected original-map squad starts {left}, {right}')


def walk(client):
    # Pass the spawn partitions, walk east between the two rows of props and
    # use the open eastern aisle to avoid accidentally activating a paid exit.
    for axis, target, key, direction in [(1, 82, 'w', -1), (0, 118.3, 'd', 1), (1, 8.5, 'w', -1), (0, 106.5, 'a', -1)]:
        client.check_owner()
        last = latest(client)
        deadline = time.monotonic() + 40
        stalled = time.monotonic() + 3
        client.session.down(key)
        try:
            while (target - last[axis]) * direction > .6:
                time.sleep(.05)
                now = time.monotonic()
                pos = latest(client)
                if (pos[axis] - last[axis]) * direction > .01:
                    stalled = now + 3
                if now > min(deadline, stalled):
                    raise RuntimeError(f'Original route stalled at {pos} on {key}')
                last = pos
        finally:
            client.session.up(key)
        time.sleep(.4)
        x, z = latest(client)
        if abs((x, z)[axis] - target) > 1.5:
            raise RuntimeError(f'Missed waypoint at {x}, {z}')
        print('PASS walking leg', key, x, z, flush=True)
    if math.hypot(x - 106.5, z - 8.5) > 2.5:
        raise RuntimeError('Missed the permanent exit')
