"""Offline tests for recording time bases and missing practice events."""
import io
from pathlib import Path
import unittest
import zipfile

import numpy as np

from audio_pcm import references
from practice_video import (ACTIONS, FPS, LATE, OLD_ACTIONS, RATE, SAMPLES, SECONDS, align,
                            check_events, post_roll)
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

    def test_post_roll_must_be_recorded_and_stays_out_of_clip(self):
        guard = 5291
        raw = self.raw[:len(HEADER) + 4 * (RATE + SAMPLES + guard)]
        extended, _, _ = align(self.frames, raw, guard)
        self.assertEqual(len(extended), SAMPLES + guard)
        self.assertEqual(extended[:SAMPLES].tobytes(), self.raw[len(HEADER) + 4 * RATE:-4 * RATE])
        with self.assertRaisesRegex(ValueError, 'post-roll'):
            align(self.frames, raw[:-1], guard)


class PracticeAudio(unittest.TestCase):
    def setUp(self):
        rng = np.random.default_rng(707)
        self.refs = [{'sound': rng.standard_normal(n)} for n in (12000, 5292, 6615, 3528)]
        self.pcm = np.zeros((SAMPLES + post_roll(self.refs), 2))
        receipts = []
        for n, t in enumerate((.8, 1.9, 2.0, 2.1), 1):
            start = round(t * RATE)
            receipts.append(dict(number=n, time=t, byte=len(HEADER) + 4 * start))
            self.add(self.pcm, 0, start)
            self.add(self.pcm, 1, start)
        self.focus = round(3.3 * RATE)
        self.restored = round(7.65 * RATE)
        self.add(self.pcm, 2, self.focus)
        self.add(self.pcm, 3, self.restored)
        self.timeline = dict(actions=self.actions(ACTIONS), receipts=receipts)

    @staticmethod
    def actions(plan):
        return [dict(command=c, value=v, begin=t, end=t + .03) for t, c, v in plan]

    def add(self, pcm, cue, start, gain=3000, asset='sound'):
        signal = self.refs[cue][asset]
        window = pcm[start:start + len(signal)]
        window += signal[:len(window), None] * gain

    def check(self, pcm, **changes):
        return check_events(dict(self.timeline, **changes), pcm, len(HEADER), self.refs)

    def test_actions_and_separate_pcm_confirmations(self):
        for plan in (ACTIONS, OLD_ACTIONS):
            report = self.check(self.pcm, actions=self.actions(plan))
            self.assertEqual(report['confirmation_ms'], [800., 1900., 2000., 2100.])
            self.assertEqual(report['focus']['offset_frames'], self.focus)
            self.assertEqual(report['restored']['offset_frames'], self.restored)
        receipts = self.timeline['receipts']
        for bad in [dict(actions=self.timeline['actions'][:-1]), dict(receipts=receipts[1:]),
                    dict(receipts=receipts[:-1]), dict(receipts=receipts[:-1] + [dict(receipts[-1], time=4.)])]:
            with self.assertRaises(ValueError):
                self.check(self.pcm, **bad)
        self.pcm[2 * RATE:2 * RATE + 5292] = 0
        with self.assertRaises(ValueError):
            self.check(self.pcm)

    def test_server_receipts_on_opposite_sides_of_a_mixer_block(self):
        receipts = [dict(r, source='server', byte=r['byte'] - 4 * round(.105 * RATE))
                    for r in self.timeline['receipts']]
        report = self.check(self.pcm, receipts=receipts)
        self.assertEqual(report['confirmation_ms'], [800., 1900., 2000., 2100.])
        self.pcm[2 * RATE:2 * RATE + 5292] = 0
        with self.assertRaises(ValueError):
            self.check(self.pcm, receipts=receipts)

    @staticmethod
    def server_receipts(anchors_ms):
        receipts = []
        for number, anchor in enumerate(anchors_ms, 1):
            frame = round(anchor * RATE / 1000) - RATE // 20
            receipts.append(dict(number=number, source='server', time=frame / RATE, byte=len(HEADER) + 4 * frame))
        return receipts

    def overlap(self, starts, gains):
        # Receipts 3 and 4 can both see the 2090 ms event. Move the peaks of the two
        # cues apart slightly to check that each is measured from its own waveform.
        mix = self.pcm.copy()
        mix[:LATE] = 0
        for cue in (0, 1):
            self.refs[cue]['sound'][2048:] = 0
        for start, amplitudes in zip(starts, gains):
            for cue, amplitude in enumerate(amplitudes):
                self.add(mix, cue, round((start + cue * 2) * RATE / 1000), amplitude)
        return mix, self.server_receipts((800, 1900, 2025, 2125))

    def test_louder_neighbour_cannot_steal_either_onset(self):
        for starts, loud in [([800, 1900, 2000, 2090], 3), ([800, 1900, 2070, 2150], 2)]:
            for gain in ((5000, 3000), (3000, 5000), (5000, 5000)):
                with self.subTest(starts=starts, gain=gain):
                    gains = [(3000, 3000)] * 4
                    gains[loud] = gain
                    mix, receipts = self.overlap(starts, gains)
                    original = mix.copy()
                    result = self.check(mix, receipts=receipts)
                    self.assertEqual(result['primary_ms'], starts)
                    self.assertEqual(result['confirmation_ms'], [t + 2 for t in starts])
                    np.testing.assert_array_equal(mix, original)

    def test_shared_peak_cannot_replace_missing_or_quiet_event(self):
        for missing in (2, 3):
            for gain in ((0, 0), (0, 3000), (3000, 0), (1, 1)):
                with self.subTest(missing=missing, gain=gain):
                    gains = [(3000, 3000)] * 4
                    gains[missing] = gain
                    starts = [800, 1900, 2000, 2090] if missing == 2 else [800, 1900, 2070, 2150]
                    mix, receipts = self.overlap(starts, gains)
                    with self.assertRaises(ValueError):
                        self.check(mix, receipts=receipts)

    def test_previous_input_tail_cannot_supply_the_fourth_onset(self):
        # Use the checked-in sounds without a built pack or a local recording.
        root = Path(__file__).resolve().parents[3] / 'src/main/resources/pack/craftov/resourcepack'
        pack = io.BytesIO()
        with zipfile.ZipFile(pack, 'w') as archive:
            for name in ['sounds.json', 'sounds/hit/body.ogg'] + [f'sounds/gun/k47/fp_{i}.ogg' for i in range(4)]:
                path = 'assets/craftov/' + name
                archive.write(root / path, path)
        self.refs[:2] = references(None, pack)

        # Rounded INF receipt centres. A different variant matches the tail at
        # 2334.9 ms, within 100 ms of the genuine fourth confirmation.
        starts = [860, 2020, 2140, 2240]
        receipts = self.server_receipts((890, 2028, 2144, 2260))
        mix = self.pcm.copy()
        mix[:LATE] = 0
        frames = [round(ms * RATE / 1000) for ms in starts]
        for start in frames:
            self.add(mix[:LATE], 1, start, .20 * 32768, 'craftov:hit/body')
        for start in frames[:-1]:
            self.add(mix[:LATE], 0, start, .30 * 32768, 'craftov:gun/k47/fp_1')
        with self.assertRaisesRegex(ValueError, 'Missing independent practice input'):
            self.check(mix, receipts=receipts)
        self.add(mix[:LATE], 0, frames[-1], .30 * 32768, 'craftov:gun/k47/fp_1')
        self.assertEqual(self.check(mix, receipts=receipts)['primary_ms'], starts)

    def test_server_pairing_keeps_window_limits_and_full_residual_check(self):
        gains = [(3000, 3000)] * 4
        for outside in (730, 890):
            mix, receipts = self.overlap([outside, 1900, 2000, 2090], gains)
            with self.subTest(outside=outside), self.assertRaises(ValueError):
                self.check(mix, receipts=receipts)
        mix, receipts = self.overlap([800, 1900, 2000, 2090], gains)
        for frame in (0, round(2.045 * RATE), SAMPLES - 1):
            bad = mix.copy()
            self.add(bad, 1, frame)
            with self.subTest(frame=frame), self.assertRaises(ValueError):
                self.check(bad, receipts=receipts)

    def test_extra_confirmation_masked_by_a_loud_following_sound(self):
        mix, receipts = self.overlap([800, 1900, 2000, 2090], [(3000, 3000)] * 4)
        start = 6 * RATE
        self.add(mix, 1, start, 1500)
        noise = np.random.default_rng(720).standard_normal((1800, 1))
        mix[start + 3200:start + 5000] += noise * 7000
        with self.assertRaisesRegex(ValueError, 'Additional confirmation'):
            self.check(mix, receipts=receipts)

    def test_extra_confirmations_anywhere_including_last_possible_onset(self):
        for start in (0, RATE, LATE, 5 * RATE, SAMPLES - 1):
            bad = self.pcm.copy()
            self.add(bad, 1, start)
            with self.subTest(start=start), self.assertRaisesRegex(ValueError, 'Additional confirmation'):
                self.check(bad)
        with self.assertRaisesRegex(ValueError, 'post-roll'):
            self.check(self.pcm[:-1])

    def test_unexpected_late_input_even_without_confirmation(self):
        for start in (LATE, 6 * RATE, SAMPLES - 1):
            bad = self.pcm.copy()
            self.add(bad, 0, start)
            with self.subTest(start=start), self.assertRaisesRegex(ValueError, 'Unexpected input'):
                self.check(bad)

    def test_quiet_copy_muted_tail_and_guard_cannot_substitute_for_clip(self):
        almost_silent = self.pcm * .001
        almost_silent[SAMPLES:] = 30000
        with self.assertRaisesRegex(ValueError, 'Low stereo RMS in practice clip'):
            self.check(almost_silent)
        muted = self.pcm.copy()
        muted[round(2.9 * RATE):SAMPLES] = 0
        muted[SAMPLES:] = 30000
        with self.assertRaisesRegex(ValueError, 'Low stereo RMS after'):
            self.check(muted)

    def test_later_cues_cannot_hide_a_quiet_click_or_series(self):
        for begin, end in ((0, LATE), (0, RATE), (round(1.85 * RATE), LATE)):
            muted = self.pcm.copy()
            muted[begin:end] /= 500
            with self.subTest(start=begin), self.assertRaisesRegex(ValueError, 'Low stereo RMS in practice event'):
                self.check(muted)

    def test_focus_and_completion_must_be_audible_and_in_their_own_windows(self):
        for cue, start, label in [(2, self.focus, 'focus'), (3, self.restored, 'restored')]:
            for gain in (0, 1):
                bad = self.pcm.copy()
                self.add(bad, cue, start, gain - 3000)
                self.add(bad, cue, 6 * RATE)
                with self.subTest(cue=label, gain=gain), self.assertRaisesRegex(ValueError, 'Missing ' + label):
                    self.check(bad)


if __name__ == '__main__':
    unittest.main()
