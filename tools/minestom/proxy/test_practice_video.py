"""Offline tests for recording time bases and missing practice events."""
import unittest

import numpy as np

from practice_video import ACTIONS, FPS, RATE, SECONDS, align, check_events
from test_client_audio import HEADER


class Timeline(unittest.TestCase):
    def setUp(self):
        self.frames = [dict(end=i / 20, byte=len(HEADER) + 4 * (RATE + i * RATE // 20))
                       for i in range(1, SECONDS * 20 + 3)]
        self.raw = HEADER + np.arange(2 * RATE * (SECONDS + 2)).astype('<i2').tobytes()

    def test_use_clock_and_preserve_stereo_pcm(self):
        del self.frames[20:23]
        pcm, indices, report = align(self.frames, self.raw)
        self.assertEqual(len(indices), SECONDS * FPS)
        self.assertEqual(indices[1 * FPS], 19)
        self.assertEqual(indices[3 * FPS], 56)
        self.assertEqual(report['first_byte'], len(HEADER) + 4 * RATE)
        self.assertEqual(pcm.tobytes(), self.raw[len(HEADER) + 4 * RATE:-4 * RATE])

    def test_reject_gaps_restarts_stalls_or_missing_pcm(self):
        for frames, raw in [(self.frames[10:], self.raw), (self.frames[:-5], self.raw),
                            (self.frames[:10] + self.frames[16:], self.raw), (self.frames, self.raw[:-4 * RATE]),
                            (self.frames, b'NOPE' + self.raw[4:])]:
            with self.assertRaises(ValueError):
                align(frames, raw)
        for delta in (2, -RATE * 4, RATE * 2):
            frames = [dict(f) for f in self.frames]
            for frame in frames[12:]:
                frame['byte'] += delta
            with self.assertRaises(ValueError):
                align(frames, self.raw)

    def test_actions_and_separate_pcm_confirmations(self):
        rng = np.random.default_rng(707)
        refs = [{'sound': rng.standard_normal(2400)} for _ in range(2)]
        actions = [dict(command=c, value=v, begin=t, end=t + .03) for t, c, v in ACTIONS]
        pcm = np.zeros((RATE * SECONDS, 2))
        receipts = []
        for n, t in enumerate((.8, 1.9, 2.0, 2.1), 1):
            start = round(t * RATE)
            receipts.append(dict(number=n, time=t, byte=len(HEADER) + 4 * start))
            for group in refs:
                pcm[start:start + 2400] += group['sound'][:, None] * 3000
        timeline = dict(actions=actions, receipts=receipts)
        self.assertEqual(check_events(timeline, pcm, len(HEADER), refs), [800., 1900., 2000., 2100.])
        for bad in [dict(timeline, actions=actions[:-1]), dict(timeline, receipts=receipts[1:]),
                    dict(timeline, receipts=receipts[:-1]),
                    dict(timeline, receipts=receipts[:-1] + [dict(receipts[-1], time=4.)])]:
            with self.assertRaises(ValueError):
                check_events(bad, pcm, len(HEADER), refs)
        pcm[2 * RATE:2 * RATE + 2400] = 0
        with self.assertRaises(ValueError):
            check_events(timeline, pcm, len(HEADER), refs)
