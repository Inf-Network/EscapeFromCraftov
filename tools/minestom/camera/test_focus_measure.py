"""Synthetic frames only. Run from this directory with python3 -B -m unittest test_focus_measure."""
import unittest

from focus_measure import RECORD, measure


class FocusTest(unittest.TestCase):
    def setUp(self):
        self.edges = [(1 - i % 2, (200 + i * 1200) * 1_000_000) for i in range(6)]

    def trace(self, *, missing=None, extra=None, interval=10, flat=False):
        data = bytearray()
        for ms in range(0, 7300, interval):
            t = ms * 1_000_000
            phase = (ms - 200) % 2400
            # Model moves in one frame, FOV takes 100 ms. Release has the opposite sign.
            p = float(100 <= phase < 1300)
            fov = min(1, phase / 100, max(0, (1300 - phase) / 100))
            data += RECORD.pack(b'F', t, 70 - 14 * fov)
            if ms != missing:
                data += RECORD.pack(b'X', t + 1000, -.075 if flat else -.075 - .485 * p)
            if ms == extra:
                data += RECORD.pack(b'X', t + 2000, .1)
            data += RECORD.pack(b'E', t + 3000, 2)
        return data

    def test_measure_both_directions_at_the_same_frame_time(self):
        result = measure(self.trace(), self.edges, 3)
        self.assertEqual(len(result['steps']), 6)
        for step in result['steps']:
            self.assertEqual(step['x']['maxStep'], 1)
            self.assertEqual(step['x']['intermediateFrames'], 0)
            self.assertEqual(step['xMinusFov90Ms'], 10)
            self.assertEqual(step['x']['before90Ms'], 90)
            self.assertEqual(step['curve'][0][3:], [.001, 2])
            self.assertEqual(step['extraLayerFrames'], 101)

    def test_final_frame_in_measurement_window_must_close(self):
        # The last release is at 6200 ms. Cut right before the E marker at 7200 ms.
        with self.assertRaisesRegex(ValueError, 'Unclosed final world frame'):
            measure(self.trace()[:(720 * 3 + 2) * RECORD.size], self.edges, 3)

    def test_never_borrow_a_neighbouring_transform(self):
        for kwargs in [dict(missing=300), dict(extra=300), dict(missing=300, extra=310)]:
            with self.subTest(**kwargs), self.assertRaisesRegex(ValueError, 'exactly one'):
                measure(self.trace(**kwargs), self.edges, 3)

    def test_reject_incomplete_or_insufficient_sampling(self):
        for trace, edges in [(self.trace()[:-1], self.edges), (self.trace(), self.edges[:-1]),
                             (self.trace(interval=40), self.edges), (self.trace(flat=True), self.edges)]:
            with self.assertRaises(ValueError):
                measure(trace, edges, 3)


if __name__ == '__main__':
    unittest.main()
