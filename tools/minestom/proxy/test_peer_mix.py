"""Offline controls for independent distance-band contributions."""
import unittest
import subprocess
from unittest.mock import Mock, patch
from pathlib import Path
import tempfile
import numpy as np

from peer_mix import RATE, fit, capture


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


class PeerCleanupTest(unittest.TestCase):
    def test_unresponsive_sources_are_reaped_after_capture_failure(self):
        child = Mock()
        child.poll.return_value = None
        child.wait.side_effect = [subprocess.TimeoutExpired('node', 5), 1]
        with tempfile.TemporaryDirectory() as root, patch('peer_mix.subprocess.Popen', return_value=child):
            run = Path(root)
            (run / 'mix.wav').touch()
            with self.assertRaisesRegex(RuntimeError, 'bot login failed'):
                capture(run, Mock(pid=1), Mock(), Mock(side_effect=RuntimeError('bot login failed')), Mock())
        child.terminate.assert_called_once()
        child.kill.assert_called_once()
        self.assertEqual(child.wait.call_count, 2)
