"""Offline audit of the memory parsers. No process enumeration or diagnostic attachment."""
import contextlib
import io
import json
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

import memory_report
from guard_report import summarize

from memory_report import histogram, native


class MemoryEvidenceTest(unittest.TestCase):
    def test_live_bytes_and_counts_must_match_the_histogram_total(self):
        source = '''42:
  1: 3 160 [B (java.base@25)
  2: 2 112 net.infnetwork.snowball.craftov.minestom.Game$Raid
Total 5 272
'''
        parsed = histogram(source)
        self.assertEqual(272, parsed['liveBytes'])
        self.assertEqual(2, parsed['instances']['Game$Raid'])
        self.assertEqual(0, parsed['instances']['Game$Seat'])
        self.assertEqual(('[B', 3, 160), parsed['top15'][0])
        for broken in ('Total 4 272', 'Total 5 271'):
            with self.assertRaises(AssertionError):
                histogram(source.replace('Total 5 272', broken))

    def test_nmt_counts_only_top_level_committed_categories(self):
        source = '''Total: reserved=800000KB, committed=170024KB
- Java Heap (reserved=524288KB, committed=131072KB)
- GC (reserved=40000KB, committed=30000KB)
    (mmap: reserved=1000KB, committed=50KB)
- Thread (reserved=44000KB, committed=2000KB)
- Code (reserved=44000KB, committed=2500KB)
- Metaspace (reserved=22000KB, committed=4200KB)
- Native Memory Tracking (reserved=252KB, committed=252KB)
'''
        data = native(source)
        self.assertEqual(38952, data['nonHeapCommittedKiB'])
        self.assertEqual(30000, data['committedKiB']['GC'])
        with self.assertRaises(AssertionError):
            native(source.replace('170024KB', '180024KB'))
        with self.assertRaises(AssertionError):
            native(source.replace('- Code', '- Unrecognized category'))


class GuardEvidenceTest(unittest.TestCase):
    def test_natural_samples_keep_the_night_rejection_and_first_observation(self):
        folder = Path(__file__).with_name('guards-639')
        day, night = (json.loads((folder / name).read_text()) for name in ('day.json', 'night.json'))
        for key in ('jar', 'inputs', 'seed'):
            self.assertEqual(day[key], night[key])
        self.assertEqual('96488', night['seed'])
        for trace in (day, night):
            self.assertEqual((8, 1, 200), tuple(trace['same'][k] for k in ('online', 'raids', 'ticks')))
        good, rejected = map(summarize, (day, night))
        self.assertEqual(good['groups'], rejected['groups'])
        self.assertEqual(good['viewDistances'], rejected['viewDistances'])
        self.assertFalse(good['night'])
        self.assertEqual(8, good['visibleGuards'])
        self.assertEqual(2, good['ticksFromFirstSpawn']['client'])
        self.assertEqual(6, good['guardsBeforeMovement'])
        self.assertTrue(good['sameClientDeliveries'])
        self.assertTrue(rejected['night'])
        self.assertEqual('same had no visible guards', night['result'])
        self.assertIsNone(rejected['ticksFromFirstSpawn']['client'])
        self.assertTrue(all(d > r for d, r in zip(rejected['minDistance'], rejected['activationRadius'])))
        for field in ('ticksInRange', 'serverBodies', 'spawnPackets', 'clientEvents', 'visibleGuards'):
            self.assertEqual(0, rejected[field])

    def trace(self):
        spawns = [[10, 'spawn', str(i // 2 + 1), '6', '7', '5'] for i in range(8)]
        sample = [232, 'sample', '220', '219', '18000', '20', '29.71', '37.5', '70.03', '0', '0', '0', '0']
        return dict(begin=5, moving=42, end=242, server=spawns + [sample], packets=[], events=[], visible=0)

    def test_out_of_range_and_missing_client_events_are_distinct(self):
        trace = self.trace()
        night = summarize(trace)
        self.assertEqual([1, 1, 2, 2, 3, 3, 4, 4], night['groups'])
        self.assertEqual(0, night['serverBodies'])
        self.assertEqual(0, night['ticksInRange'])
        trace['server'].insert(-1, [33, 'body', '25'])
        trace['server'][-1][-2:] = ['1', '2']
        self.assertEqual(1, summarize(trace)['bodiesWithoutPacket'])
        trace['packets'].append([39, 0, 25])
        self.assertFalse(summarize(trace)['sameClientDeliveries'])
        trace.update(events=[[39, 0, 25]], visible=1)
        self.assertTrue(summarize(trace)['sameClientDeliveries'])
        self.assertEqual(1, summarize(trace)['guardsBeforeMovement'])

    def test_incomplete_trace_cannot_report_zero_visibility(self):
        for change in (dict(end=300), dict(visible=1), dict(server=self.trace()['server'][1:])):
            with self.assertRaises(AssertionError):
                summarize({**self.trace(), **change})


class CleanupTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name).resolve()
        self.folder = self.root / 'raid-baseline-X1'
        self.folder.mkdir()
        self.marker = self.folder / 'sample.txt'
        self.marker.write_text('synthetic')
        self.output = (f'MEMORY_TRIAL_DIR {self.folder}\n{self.folder} 1234\n'
                       f'MEMORY_TRIAL_STOPPED {self.folder} 1234\n')
        override = patch.object(memory_report, 'BUILD', self.root)
        override.start()
        self.addCleanup(override.stop)

    def result(self, text=None, status=0):
        return subprocess.CompletedProcess(['node'], status, self.output if text is None else text)

    def test_guard_diagnostics_never_enter_the_normal_series(self):
        (self.folder / 'guards.json').write_text('{}')
        with self.assertRaisesRegex(AssertionError, 'Guard diagnostics'):
            memory_report.attempt(self.output, 'baseline')

    def test_matching_receipt_removes_only_this_run(self):
        sibling = self.root / 'raid-baseline-Y2'
        sibling.mkdir()
        with patch.object(memory_report, 'attempt', return_value=(self.folder, {'mode': 'baseline'})):
            memory_report.finish_trial(self.result(), 'baseline', set())
        self.assertFalse(self.folder.exists())
        self.assertTrue(sibling.is_dir())

    def test_missing_or_wrong_receipts_preserve_the_trial(self):
        for text in (self.output.split('MEMORY_TRIAL_STOPPED')[0], self.output.replace('1234', '5678', 1),
                     self.output + self.output, self.output.replace('raid-baseline', 'raid-diagnostic')):
            with self.subTest(text=text), contextlib.redirect_stderr(io.StringIO()), self.assertRaises(RuntimeError):
                memory_report.finish_trial(self.result(text), 'baseline', set())
            self.assertEqual(self.marker.read_text(), 'synthetic')

    def test_changed_directory_is_never_removed(self):
        def replace_folder(output, mode):
            self.folder.rename(self.root / 'original')
            self.folder.mkdir()
            self.marker.write_text('replacement')
            return self.folder, {}

        errors = io.StringIO()
        with patch.object(memory_report, 'attempt', side_effect=replace_folder), contextlib.redirect_stderr(errors):
            with self.assertRaisesRegex(RuntimeError, 'directory changed'):
                memory_report.finish_trial(self.result(), 'baseline', set())
        self.assertIn(str(self.folder), errors.getvalue())
        self.assertEqual(self.marker.read_text(), 'replacement')
        self.assertEqual((self.root / 'original/sample.txt').read_text(), 'synthetic')

    def test_invalid_report_is_retained_and_identified(self):
        errors = io.StringIO()
        with patch.object(memory_report, 'attempt', side_effect=ValueError('invalid')), contextlib.redirect_stderr(errors):
            with self.assertRaises(ValueError):
                memory_report.finish_trial(self.result(), 'baseline', set())
        self.assertIn(str(self.folder), errors.getvalue())
        self.assertTrue(self.marker.exists())

    def test_rejected_sample_needs_consistent_exit_status(self):
        with patch.object(memory_report, 'attempt', return_value=(self.folder, {'rejected': 'no guards'})):
            with contextlib.redirect_stderr(io.StringIO()), self.assertRaisesRegex(RuntimeError, 'completed child'):
                memory_report.finish_trial(self.result(), 'baseline', set())
            self.assertTrue(self.marker.exists())
            memory_report.finish_trial(self.result(status=1), 'baseline', set())
            self.assertFalse(self.folder.exists())


if __name__ == '__main__':
    unittest.main()
