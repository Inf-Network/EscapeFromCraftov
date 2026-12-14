"""Walk the unmodified Proving Ground using normal controls and read-only test telemetry."""
import math
import re
import time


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
    if abs(y - 65) > .25 or abs(abs(yaw) - 180) > .2:
        raise RuntimeError(f'Unexpected route elevation or heading {y} {yaw}')
    return x, z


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
