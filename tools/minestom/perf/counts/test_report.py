"""Run on the published pair, or on a completed leg's record.json and paired-ticks.bin."""
import copy
import hashlib
import json
import sys
import unittest
from pathlib import Path
from zipfile import ZipFile

import report


class CountsTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        source = Path(sys.argv[1])
        if source.is_dir():
            cls.record = json.loads((source / 'record.json').read_text())
            cls.trace = (source / 'paired-ticks.bin').read_bytes()
        else:
            cls.record = report.verify(source)['records'][0]
            with ZipFile(source.with_suffix('.zip')) as archive:
                cls.trace = archive.read('1.bin')
        cls.rows = list(report.ROW.iter_unpack(cls.trace))
        start, end = cls.record['windows']['raid']
        cls.raid = [list(row) for row in cls.rows if start <= row[0] < end]

    def test_every_viewer_must_have_both_graphic_layers(self):
        record = copy.deepcopy(self.record)
        record.pop('graphicWindows', None)
        frames = [dict(titles=60, panels=57, reticles=45) for _ in range(8)]
        record['graphicFrames'] = frames
        report.paired['check_run'](record)
        for key in ('panels', 'reticles'):
            for invalid in (0, -1, True, 61, 1.5, '60'):
                broken = copy.deepcopy(record)
                broken['graphicFrames'][7][key] = invalid
                with self.assertRaisesRegex(ValueError, 'Missing graphic HUD'):
                    report.paired['check_run'](broken)
        for invalid in (None, frames[:7], frames + frames[:1]):
            with self.assertRaisesRegex(ValueError, 'Missing HUD viewers'):
                report.paired['check_run'](dict(record, graphicFrames=invalid))

    def test_no_mixed_graphic_and_legacy_legs(self):
        records = [dict(self.record, target=target) for target in report.paired['ORDER']]
        records[0].pop('graphicFrames', None)
        records[1]['graphicFrames'] = [dict(titles=12, panels=10, reticles=10)] * 8
        with self.assertRaisesRegex(ValueError, 'Mixed graphics measurements'):
            report.paired['summarize'](records)

    def test_hud_mode_cannot_accept_six_text_runs_or_a_partial_window(self):
        record = copy.deepcopy(self.record)
        record.pop('graphicFrames', None)
        record.pop('graphicWindows', None)
        with self.assertRaisesRegex(ValueError, 'Expected six segmented HUD runs'):
            report.paired['check_graphics']([record] * 6)
        record['graphicFrames'] = [dict(titles=30, panels=30, reticles=30)] * 8
        record['graphicWindows'] = [[9, 10, 11] for _ in range(8)]
        report.paired['check_graphics']([record] * 6)
        for invalid in ([1], [15, 0, 15], [10, False, 19], [1, 1, 1], [31, 1, 1]):
            broken = copy.deepcopy(record)
            broken['graphicWindows'][7] = invalid
            with self.assertRaisesRegex(ValueError, 'HUD'):
                report.paired['check_graphics']([record] * 5 + [broken])

    def test_bad_inputs(self):
        r = copy.deepcopy(self.record)
        r['inputs'][3][1] = 'forward'
        with self.assertRaisesRegex(ValueError, 'input sequence'):
            report.inspect(r, self.trace)

    def test_mismatched_trace_or_clock(self):
        with self.assertRaisesRegex(ValueError, 'fingerprint'):
            report.inspect(self.record, self.trace[:-report.ROW.size])
        changed = bytearray(self.trace)
        report.ROW.pack_into(changed, 0, self.rows[0][0]-500, *self.rows[0][1:])
        with self.assertRaisesRegex(ValueError, 'clock discontinuity'):
            report.inspect(dict(self.record, trace=hashlib.sha256(changed).hexdigest()), changed)

    def test_no_world_switch_or_partial_roster(self):
        for col, value, error in [(2, 7, 'Online'), (4, 0, 'inactive'), (4, 999, 'Changed world')]:
            rows = copy.deepcopy(self.raid)
            rows[5][col] = value
            with self.assertRaisesRegex(ValueError, error):
                report.phase(self.record, 'raid', [self.rows[0], *rows, self.rows[-1]])

    def test_no_stationary_player(self):
        rows = copy.deepcopy(self.raid)
        for row in rows:
            row[5:8] = rows[0][5:8]
        with self.assertRaisesRegex(ValueError, 'Stationary server'):
            report.phase(self.record, 'raid', [self.rows[0], *rows, self.rows[-1]])

    def test_horizontal_cutoffs(self):
        rows = [[0] * 36 for _ in range(5)]
        for row, x in zip(rows, (0, 9, 19, 1019, 2020)):
            row[5], row[6] = x, x * 5
        result = report.motion(rows)
        self.assertEqual(result['blocks'][0], 1.01)
        self.assertEqual(result['movementTicks'][0], 2)
        self.assertEqual((result['tiny'], result['jumps']), (1, 1))


if __name__ == '__main__':
    unittest.main(argv=[sys.argv[0]])
