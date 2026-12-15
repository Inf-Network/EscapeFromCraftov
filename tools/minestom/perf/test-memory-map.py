"""Offline audit of the memory parsers. No process enumeration or diagnostic attachment."""
import unittest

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


if __name__ == '__main__':
    unittest.main()
