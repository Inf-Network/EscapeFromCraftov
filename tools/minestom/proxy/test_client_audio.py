"""Offline controls for the mixer regression. Never load an audio driver or launch a client."""
import os
from pathlib import Path
import tempfile
import unittest
import wave

import numpy as np

import audio_pcm as pcm
import client_audio as client


BACKEND = '''Supported backends: core, null, wave
Initialized backend "wave"
Added "wave" for playback
No capture backend available!
'''
DEVICE = '''Opening playback device "Wave File Writer"
Created device 0x1234, "Wave File Writer"
Post-reset: Stereo, Int16, 44100hz, 882 / 2646 buffer
'''
HEADER = bytes.fromhex('52494646 ffffffff 57415645 666d7420 28000000 feff0200 44ac0000 10b10200 '
                       '04001000 16001000 03000000 01000000 00001000 800000aa 00389b71 64617461 ffffffff')


class PrivateFiles(unittest.TestCase):
    def setUp(self):
        build = client.ROOT / 'build'
        build.mkdir(exist_ok=True)
        temp = tempfile.TemporaryDirectory(dir=build)
        self.addCleanup(temp.cleanup)
        self.folder = Path(temp.name)

    def test_only_child_gets_wave_and_private_paths(self):
        before = dict(os.environ)
        env = client.wave_env(self.folder)
        self.assertEqual(dict(os.environ), before)
        self.assertEqual(env['ALSOFT_DRIVERS'], 'wave')
        self.assertEqual(env['HOME'], str(self.folder))
        self.assertEqual(Path(env['ALSOFT_LOGFILE']), self.folder / 'openal.log')
        settings = Path(env['ALSOFT_CONF']).read_text().splitlines()
        self.assertIn('drivers = wave', settings)
        self.assertIn('file = ' + str(self.folder / 'mix.wav'), settings)
        with self.assertRaises(FileExistsError):
            client.wave_env(self.folder)

    def test_reject_existing_or_redirected_output(self):
        for name in ['mix.wav', 'openal.log']:
            target = self.folder / name
            target.write_bytes(b'keep')
            with self.assertRaises(RuntimeError):
                client.wave_env(self.folder)
            self.assertEqual(target.read_bytes(), b'keep')
            target.unlink()
            target.symlink_to(self.folder / 'absent')
            with self.assertRaises(RuntimeError):
                client.wave_env(self.folder)
            target.unlink()
        alias = self.folder / 'alias'
        alias.symlink_to(self.folder)
        with self.assertRaises(RuntimeError):
            client.wave_env(alias)

    def test_export_retains_each_channel_and_every_frame(self):
        raw, marks = fixture()
        clips = pcm.segments(raw, marks)
        for name, clip in clips.items():
            path = self.folder / (name + '.wav')
            pcm.write_clip(path, clip)
            with wave.open(str(path), 'rb') as audio:
                self.assertEqual(audio.getparams()[:4], (2, 2, 44100, 101430))
                self.assertEqual(audio.readframes(pcm.FRAMES), raw[marks[name]:marks[name] + 4 * pcm.FRAMES])


class Audit(unittest.TestCase):
    def test_preflight_does_not_open_and_reload_only_reopens_wave(self):
        self.assertEqual(client.audit(BACKEND), 0)
        self.assertEqual(client.audit(BACKEND + DEVICE * 2, active=True), 2)
        with self.assertRaises(RuntimeError):
            client.audit(BACKEND + DEVICE)

    def test_refuse_fallback_capture_missing_or_inconsistent_logs(self):
        valid = BACKEND + DEVICE
        for text in ['', BACKEND, valid + 'Initialized backend "core"', valid + 'Added "null" for playback',
                     valid + 'Added "core" for capture', valid + 'Opening capture device "other"',
                     valid.replace('No capture backend available!', ''), valid + 'Post-reset: Stereo, Int16, 48000hz,',
                     valid + DEVICE.replace('Wave File Writer', 'other'), valid + 'Opening playback device "other"',
                     valid.replace('Created device', 'Failed device'), valid.replace('44100hz', '48000hz')]:
            with self.subTest(text=text), self.assertRaises(RuntimeError):
                client.audit(text, active=True)


def fixture():
    marks = {key: len(HEADER) + n * 4 * pcm.FRAMES for n, key in enumerate(('quiet', 'confirmed', 'input', 'end'))}
    raw = HEADER + np.arange(6 * pcm.FRAMES, dtype='<i2').tobytes()
    return raw, marks


class Analysis(unittest.TestCase):
    def test_reject_wrong_header_truncation_and_overlap(self):
        raw, marks = fixture()
        for data, offsets in [(raw[:20], marks), (raw[:24] + bytes(4) + raw[28:], marks), (raw[:-1], marks),
                              (raw, dict(marks, quiet=0)), (raw, dict(marks, quiet=len(HEADER) + 1)),
                              (raw, dict(marks, confirmed=marks['confirmed'] - 4)), (raw, dict(marks, end=0))]:
            with self.subTest(size=len(data), offsets=offsets), self.assertRaises(ValueError):
                pcm.segments(data, offsets)

    def setUp(self):
        rng = np.random.default_rng(697)
        a, b = rng.integers(-4000, 4000, (2, 2048), dtype=np.int16)
        self.refs = ({'other': rng.standard_normal(len(a)), 'chosen': a}, {'confirm': b})
        self.zero = np.zeros((pcm.RATE, 2), dtype=np.int16)
        self.single, self.cue = self.zero.copy(), self.zero.copy()
        self.single[1200:1200 + len(a)] = a[:, None]
        self.cue[1240:1240 + len(b)] = b[:, None]
        self.both = self.single + self.cue
        self.noise = rng.integers(-1000, 1000, self.zero.shape, dtype=np.int16)

    def measure(self, **changes):
        spans = dict(quiet=self.zero, input=self.single, confirmed=self.both)
        spans.update(changes)
        return pcm.measure(spans, self.refs)

    def test_detect_variant_and_coincident_confirmation(self):
        scores = self.measure()
        pcm.verify(scores)
        self.assertEqual(scores['input']['primary']['asset'], 'chosen')
        self.assertEqual(scores['confirmed']['primary']['offset_frames'], 1200)
        self.assertEqual(scores['confirmed']['confirm']['offset_frames'], 1240)

    def test_require_both_cues_and_independent_negative_controls(self):
        for key, segment in [('quiet', self.noise), ('input', self.zero), ('input', self.both),
                             ('confirmed', self.single), ('confirmed', self.cue), ('confirmed', self.noise),
                             ('confirmed', self.single + np.roll(self.cue, pcm.RATE // 10, axis=0))]:
            with self.subTest(key=key), self.assertRaises(ValueError):
                pcm.verify(self.measure(**{key: segment}))

    def test_antiphase_is_not_silence(self):
        anti = np.tile(np.array([1000, -1000], dtype=np.int16), (pcm.RATE, 1))
        levels = self.measure(quiet=anti)
        self.assertAlmostEqual(levels['quiet']['rms'], 1000 / 32768.)
        self.assertAlmostEqual(levels['quiet']['peak'], 1000 / 32768.)
        with self.assertRaisesRegex(ValueError, 'not quiet'):
            pcm.verify(levels)

    def test_late_quieter_confirmation_cannot_hide_behind_input(self):
        late = np.roll(self.cue // 32, 31000, axis=0)
        scores = self.measure(input=self.single + late)
        self.assertEqual(scores['input']['confirm']['offset_frames'], 32240)
        with self.assertRaisesRegex(ValueError, 'input-only'):
            pcm.verify(scores)

    def test_reject_duplicate_early_or_delayed_confirmation(self):
        for delay in [4800, 31000]:
            with self.subTest(delay=delay):
                duplicate = np.roll(self.cue // 2, delay, axis=0)
                levels = self.measure(confirmed=self.both + duplicate)
                self.assertEqual(levels['confirmed']['extra']['offset_frames'], 1240 + delay)
                with self.assertRaisesRegex(ValueError, 'additional confirmation'):
                    pcm.verify(levels)
        with self.assertRaises(ValueError):
            pcm.verify(self.measure(confirmed=self.single + np.roll(self.cue, 31000, axis=0)))

    def test_scan_last_onset_with_real_post_roll(self):
        # A cue starting at frame 101429 has only one sample in the exported clip.
        for key, source in [('input', self.single), ('confirmed', self.both)]:
            extended = np.zeros((pcm.FRAMES + 2047, 2), dtype=np.int16)
            extended[:len(source)] = source
            extended[pcm.FRAMES - 1:] = self.cue[1240:1240 + 2048]
            levels = self.measure(**{key: extended})
            score = levels[key]['extra' if key == 'confirmed' else 'confirm']
            self.assertEqual(score['offset_frames'], pcm.FRAMES - 1)
            with self.assertRaises(ValueError):
                pcm.verify(levels)
        raw, marks = fixture()
        with self.assertRaisesRegex(ValueError, 'independent PCM'):
            pcm.segments(raw, marks, guard=1)

    def test_series_requires_distinct_sound_for_every_receipt(self):
        offsets = [0, 6000, 12000]
        anchors = [1200 + n for n in offsets]
        mix = sum(np.roll(self.both, n, axis=0) for n in offsets)

        def analyse(series, receipts=anchors):
            spans = dict(quiet=self.zero, input=self.single, confirmed=self.both, series=series)
            result = pcm.measure(spans, self.refs, receipts)
            pcm.verify(result)
            return result['series']['events']

        events = analyse(mix)
        self.assertEqual([e['primary']['offset_frames'] for e in events], anchors)
        self.assertEqual([e['confirm']['offset_frames'] for e in events], [1240 + n for n in offsets])
        for bad in [mix - np.roll(self.cue, 6000, axis=0), mix - np.roll(self.single, 6000, axis=0),
                    mix + np.roll(self.cue, 31000, axis=0)]:
            with self.assertRaises(ValueError):
                analyse(bad)
        for receipts in [[], [1200], [1200, 1200], [7200, 1200], [1200, 13200]]:
            with self.subTest(receipts=receipts), self.assertRaises(ValueError):
                analyse(mix, receipts)

    def test_reject_empty_or_corrupt_reference(self):
        for ref in [np.zeros(0), np.zeros(64), np.array([0., np.nan])]:
            with self.assertRaises(ValueError):
                pcm.match(self.zero[:, 0], {'ref': ref})


class PracticeTrace(unittest.TestCase):
    def test_server_search_window_leaves_recorded_positions_intact(self):
        row = dict(byte=68 + 4000)
        self.assertEqual(pcm.receipt_frame(row, 68), 1000)
        row['source'] = 'server'
        self.assertEqual(pcm.receipt_frame(row, 68), 1000 + pcm.RATE // 20)
        self.assertEqual(row['byte'], 4068)


if __name__ == '__main__':
    unittest.main()
