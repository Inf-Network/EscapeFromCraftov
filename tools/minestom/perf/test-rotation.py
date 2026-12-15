"""Test trace reconciliation and Anvil payload accounting without starting a server."""
from collections import defaultdict
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from compare_rotation import matched
from rotation_report import describe, input_digest, lifecycle, payload, trace, window


class RotationTest(unittest.TestCase):
    def setUp(self):
        tmp = TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.region = Path(tmp.name)
        self.events = defaultdict(dict)
        for row in ('initial a 0 0 1', 'warm a 2 3 2', 'load a 4 5 11', 'loaded a 4 5 13',
                    'load a -2 7 21', 'loaded a -2 7 22', 'load a 1 1 32', 'loaded a 1 1 33',
                    'begin b 0 0 50', 'load b 2 3 51', 'loaded b 2 3 53', 'unload a 4 5 60',
                    'unload a 2 3 61', 'unload a -2 7 62', 'unload a 1 1 62', 'end a 0 0 63'):
            event, uid, x, z, t = row.split()
            self.events[event][uid, (int(x), int(z))] = (int(t), int(t) + (event == 'load'))

    def summary(self):
        return describe(self.events, self.region, [10, 20, 21, 22, 23, 30, 31, 32, 33], 40)

    def test_phases_and_replacement_use_different_generations(self):
        counts, bounds = self.summary()
        self.assertEqual((50, 53, 63), bounds)
        self.assertEqual(1, counts['warm'])
        self.assertEqual(4, counts['unloaded'])
        for phase in ('same', 'parallel', 'repeat', 'replacement'):
            self.assertEqual(1, counts['phases'][phase]['loads'])
            self.assertEqual(1, counts['phases'][phase]['missingRegion'])

    def test_unloading_a_different_chunk_fails_even_if_count_is_equal(self):
        unloading = self.events['unload']
        unloading['a', (5, 4)] = unloading.pop(('a', (4, 5)))
        with self.assertRaises(AssertionError):
            self.summary()

    def test_replacement_cannot_miss_a_warm_chunk(self):
        for event in ('load', 'loaded'):
            del self.events[event]['b', (2, 3)]
        with self.assertRaises(AssertionError):
            self.summary()

    def test_retirement_cannot_precede_registration(self):
        self.events['unload']['a', (2, 3)] = (52, 52)
        with self.assertRaises(AssertionError):
            self.summary()

    def test_load_without_delivery_is_rejected(self):
        del self.events['loaded']['a', (4, 5)]
        with self.assertRaises(AssertionError):
            self.summary()

    def test_truncated_and_duplicate_traces_are_rejected(self):
        rows = ''.join(f'initial craftov_tpl_{name} a 0 0 1 1\n' for name in ('chiyuan', 'proving', 'rustport'))
        self.assertEqual(3, len(trace(rows + 'records 3\n')))
        for source in (rows, rows + 'records 2\n', rows + rows + 'records 6\n'):
            with self.assertRaises(AssertionError):
                trace(source)

    def test_negative_region_and_empty_location(self):
        raw = bytearray(12288)
        raw[4092:4096] = (513).to_bytes(4, 'big')
        raw[8192:8200] = b'\0\0\0\4\2abc'
        path = self.region / 'r.-1.-2.mca'
        path.write_bytes(raw)
        self.assertEqual(3, payload(self.region, -1, -33))
        self.assertEqual(0, payload(self.region, -2, -33))
        self.assertIsNone(payload(self.region, 0, 0))
        for bad in (raw[:8198], raw[:8196] + b'\4abc', raw[:8192] + b'\0\0\x10\0\2abc'):
            path.write_bytes(bad)
            with self.assertRaises(AssertionError):
                payload(self.region, -1, -33)

    def test_compare_keeps_other_lobbies_out_of_timing_medians(self):
        small = dict(arm='candidate', warmChunks=371, chunkCounts=[371, 835, 1249, 1249, 371], mode='rotation')
        large = dict(small, warmChunks=587, chunkCounts=[587, 1051, 1465, 1465, 587])
        controls = [dict(small, mode='diagnostic'), dict(small, allocationSamples={'other': 1}), large]
        self.assertEqual([small]*3, matched(controls + [small]*3, 'candidate', 371))
        with self.assertRaises(AssertionError):
            matched(controls + [small]*2, 'candidate', 371)
        with self.assertRaises(AssertionError):
            matched(controls + [small]*4, 'candidate', 371)
        with self.assertRaises(AssertionError):
            matched(controls + [small]*2 + [dict(small, chunkCounts=[371, 835, 1210, 1249, 371])], 'candidate', 371)

    def test_copy_must_match_a_replacement_load_before_delivery(self):
        self.events['copied']['b', (2, 3)] = (52, 52)
        self.assertEqual(1, self.summary()[0]['copied'])
        for key, observed in [(('a', (4, 5)), 12), (('b', (2, 3)), 55), (('b', (5, 6)), 52)]:
            self.events['copied'] = {key: (observed, observed)}
            with self.assertRaises(AssertionError):
                self.summary()

    def test_changed_maps_or_libraries_invalidate_inputs(self):
        lib = self.region / 'lib'
        content = self.region / 'content'
        lib.mkdir()
        content.mkdir()
        jar, region = lib / 'host.jar', content / 'r.0.0.mca'
        jar.write_bytes(b'aaa')
        region.write_bytes(b'bbb')
        expected = input_digest(lib, content)
        region.write_bytes(b'bbc')
        self.assertNotEqual(expected, input_digest(lib, content))
        region.write_bytes(b'bbb')
        jar.unlink()
        self.assertNotEqual(expected, input_digest(lib, content))

    def test_per_raid_spawns_and_retirement(self):
        events = []
        for start, group in enumerate(((0,), range(1, 5), range(5, 9)), 1):
            for i in group:
                events.append(f'open raid{i} {start*100+i} 0')
                events.extend([f'spawn raid{i} {start*100+i+1} 0'] * (8 if i == 0 else 2))
            for i in group:
                events.append(f'close raid{i} {start*100+i+20} 0')
        log = '\n'.join(events)
        self.assertEqual(9, len(lifecycle(log)[0]))
        for event in ('spawn', 'close', 'open'):
            with self.assertRaises(AssertionError):
                lifecycle(log.replace(event + ' raid7', event + ' raid6', 1))

    def test_process_counters_bracket_the_whole_window_once(self):
        ticks = [f'tick 0 0 8 0 0 0 0 0 {i*4} {i*2} {i*10}'.split() for i in range(5)]
        self.assertEqual(12, window(ticks, 10, 25)['allocatedBytes'])
        for bounds in ((0, 25), (1, 41), (5, 3)):
            with self.assertRaises(AssertionError):
                window(ticks, *bounds)
        ticks[1][4] = '1'
        with self.assertRaises(AssertionError):
            window(ticks, 10, 25)


if __name__ == '__main__':
    unittest.main()
