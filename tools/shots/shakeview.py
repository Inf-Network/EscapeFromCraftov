#!/usr/bin/env python3
"""Measures camera motion frame by frame in strips written by tools/shots/scenes/shake.py.

    python3 tools/shots/shakeview.py tools/shots/out/shake-*.strips

For each file: how far the middle of the picture moved between frames (phase correlation, pixels at
the strip's quarter scale), as a series, plus how jerky it is: the mean change of the vertical move
from one frame to the next, and how many frames did not move at all. Needs numpy (system python3).
"""
import sys
from pathlib import Path

import numpy as np


def _read(path):
    data = Path(path).read_bytes()
    head, _, rest = data.partition(b'\n')
    w, h, n = (int(v) for v in head.split())
    frames, times = [], []
    step = 8 + w * h
    for i in range(n):
        chunk = rest[i * step:(i + 1) * step]
        times.append(int.from_bytes(chunk[:8], 'big') / 1e6)
        frames.append(np.frombuffer(chunk[8:], dtype=np.uint8).reshape(h, w).astype(np.float32))
    return times, frames


def _shift(a, b):
    """(dx, dy) that moves a onto b, by phase correlation (integer pixels)."""
    fa = np.fft.fft2(a - a.mean())
    fb = np.fft.fft2(b - b.mean())
    r = fa * np.conj(fb)
    r /= np.abs(r) + 1e-9
    c = np.fft.ifft2(r).real
    y, x = np.unravel_index(np.argmax(c), c.shape)
    h, w = a.shape
    if y > h // 2:
        y -= h
    if x > w // 2:
        x -= w
    return -x, -y



def main():
    for arg in sys.argv[1:]:
        times, frames = _read(arg)
        moves = []
        for a, b in zip(frames, frames[1:]):
            h, w = a.shape
            moves.append(_shift(a[:, w // 4: 3 * w // 4], b[:, w // 4: 3 * w // 4]))
        dy = [int(m[1]) for m in moves]
        dx = [int(m[0]) for m in moves]
        dt = [round(b - a, 1) for a, b in zip(times, times[1:])]
        jerk = float(np.mean(np.abs(np.diff(dy)))) if len(dy) > 2 else 0
        still = sum(1 for v in dy if v == 0)
        name = Path(arg).stem
        print(f'{name}: {len(frames)} frames, jerk {jerk:.2f}, still {still}/{len(dy)}, max |dy| {max((abs(v) for v in dy), default=0)}')
        print('  dy', dy)
        print('  dx', dx)
        print('  ms', dt)


if __name__ == '__main__':
    main()
