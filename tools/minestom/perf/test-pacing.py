"""Synthetic tick-end observations for the optional scheduler metrics in report.py."""
import unittest

from report import check_schedulers, pacing_metrics


class PacingTest(unittest.TestCase):
    @staticmethod
    def rows():
        # Work varies by 1 ms per tick. The start of each tick is still exactly 50 ms apart.
        return [['tick', 0, i + 1, *([0] * 8), 1_000_000 * (51 * i + 1), 1_000_000 * (i + 3)]
                for i in range(101)]

    def test_same_jar_and_only_the_override_may_differ(self):
        flags = ['-Dcraftov.paced-tick-scheduler=true']
        stock = dict(jar='a', label='before', scheduler='stock', jvm=flags + ['-Dcraftov.stock-tick-scheduler=true'])
        paced = dict(jar='a', label='after', scheduler='paced', jvm=flags)
        check_schedulers([stock, paced])
        for edit in [dict(jar='b'), dict(scheduler='stock'), dict(jvm=flags + ['-Xmx1g']), dict(jvm=stock['jvm'])]:
            with self.assertRaises(AssertionError):
                check_schedulers([stock, dict(paced, **edit)])

    def test_cadence_excludes_work_and_uses_cpu_deltas(self):
        record = dict(processCpuSec=.2, schedulerCpuSec=.1)
        pacing_metrics(record, self.rows())
        self.assertEqual(50, record['estimatedStartP01'])
        self.assertEqual(50, record['estimatedStartP99'])
        self.assertEqual(0, record['estimatedStartsOver55ms'])
        self.assertEqual(2, record['cpuMsPerTick'])
        self.assertEqual(1, record['schedulerMsPerTick'])

    def test_delayed_tick_remains_in_tail(self):
        rows = self.rows()
        rows[5][11] += 7_000_000
        record = dict(processCpuSec=.2, schedulerCpuSec=.1)
        pacing_metrics(record, rows)
        self.assertEqual(57, record['estimatedStartMax'])
        self.assertEqual(1, record['estimatedStartsOver55ms'])
        self.assertEqual(43, record['estimatedStartP01'])

    def test_rejects_missing_or_inconsistent_samples(self):
        for field, value in [(12, 1), (11, 1)]:
            rows = self.rows()
            rows[-1][field] = value
            with self.assertRaises(AssertionError):
                pacing_metrics(dict(processCpuSec=.2, schedulerCpuSec=.1), rows)
        with self.assertRaises(AssertionError):
            pacing_metrics(dict(processCpuSec=.2, schedulerCpuSec=.1), [row[:-1] for row in self.rows()])


if __name__ == '__main__':
    unittest.main()
