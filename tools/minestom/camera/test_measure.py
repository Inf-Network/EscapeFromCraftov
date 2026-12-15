"""Synthetic checks for first rendered crossing, signed return and invalid captures."""
import unittest

from measure import sample


def stream():
    events = [(b'A', 0, .1)]
    for ms in range(800, 1000, 20):
        events.append((b'F', ms, 70.))
    for ms, speed, base, goal in [(1000, .2, 70., 52.5), (2500, .1, 52.5, 70.)]:
        events.append((b'A', ms, speed))
        for t in range(10, 1200, 50):
            events.append((b'T', ms+t, goal/70))
        for t in range(0, 1500, 20):
            events.append((b'F', ms+t, base + (goal-base)*min(1., t/100)))
    return sorted(((kind, ms * 1000000, value) for kind, ms, value in events), key=lambda row: row[1])


class CameraTest(unittest.TestCase):
    def test_both_directions(self):
        steps = sample(stream(), 1)
        self.assertEqual([52.5, 70.], [s['finalDegrees'] for s in steps])
        for row in steps:
            self.assertEqual(100, row['fromPacketMs'])
            self.assertEqual(90, row['fromTickMs'])
            self.assertEqual(70, row['precedingMs'])

    def test_missing_input_or_duplicate_packet(self):
        rows = stream()
        for data in [rows[1:], rows + [(b'A', rows[-1][1], .1)],
                     [row for row in rows if row[0] != b'T']]:
            with self.assertRaises(ValueError):
                sample(data, 1)

    def test_invalid_frames(self):
        for value in [float('nan'), 52., 70.]:
            rows = [(k, t, value if t == 1140000000 and k == b'F' else x) for k, t, x in stream()]
            with self.assertRaises(ValueError):
                sample(rows, 1)
        with self.assertRaises(ValueError):
            sample([row for row in stream() if row[1] < 2800000000], 1)


if __name__ == '__main__':
    unittest.main()
