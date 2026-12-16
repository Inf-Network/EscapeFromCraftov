"""Offline controls for independent distance-band contributions."""
import unittest
import numpy as np

from peer_mix import RATE, fit


class PeerMixTest(unittest.TestCase):
    def setUp(self):
        rng = np.random.default_rng(722)
        self.first, self.second = rng.standard_normal((2, RATE // 2))
        self.groups = [{'a': self.first}, {'b': self.second}]

    def test_each_band_is_required_at_the_same_onset_and_level(self):
        pcm = np.zeros(2 * RATE)
        clip = pcm[500:500 + RATE // 2]
        clip[:] = .01 * (self.first + self.second)
        result = fit(pcm, self.groups)
        self.assertEqual(result['offset'], 500)
        self.assertLess(result['relative_error'], .0001)
        np.testing.assert_allclose(result['coefficients'], [.01, .01])
        for multiplier in (0., .1, -1., 2.):
            clip[:] = .01 * (self.first + multiplier * self.second)
            with self.subTest(multiplier=multiplier), self.assertRaises(ValueError):
                fit(pcm, self.groups)
        clip[:] = .01 * (self.first + np.roll(self.second, 80))
        with self.assertRaises(ValueError):
            fit(pcm, self.groups)

    def test_silence_and_duplicate_sources_are_not_a_blend(self):
        pcm = np.zeros(2 * RATE)
        with self.assertRaises(ValueError):
            fit(pcm, self.groups)
        pcm[:RATE // 2] = .01 * self.first
        with self.assertRaises(ValueError):
            fit(pcm, [self.groups[0], self.groups[0]])
        self.assertEqual(fit(pcm, [self.groups[0]])['names'], ('a',))
