"""Synthetic guardrails and an offline release wrapper check. No sockets or live profiles."""
import json
import os
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

from heap_report import SAMPLES, gc_metrics, sample_check
from report import check_heap, collect


class HeapTest(unittest.TestCase):
    flags = ['-Djava.awt.headless=true', '-Dminestom.chunk-view-distance=6', '-Xms128m',
             '-Xmx1024m', '-XX:+UseG1GC']

    def test_release_wrapper_uses_the_control_settings(self):
        root = Path(__file__).resolve().parents[3]
        with tempfile.TemporaryDirectory(dir=root) as tmp:
            home = Path(tmp)
            launcher = home / 'current/bin/craftov'
            launcher.parent.mkdir(parents=True)
            launcher.write_text('#!/bin/sh\nprintf "%s\\n" "$JAVA_OPTS"\n')
            launcher.chmod(0o700)
            (home / 'current/content/maps').mkdir(parents=True)
            (home / 'current/content/maps/proving.yml').write_text('fixture')
            (home / 'current/craftov.zip').write_bytes(b'fixture')
            wrapper = shutil.copy(root / 'distribution/minestom/start.sh', home)
            output = subprocess.check_output(['bash', wrapper], cwd=home, text=True,
                                             env={'PATH': os.environ['PATH'], 'HOME': tmp})
            self.assertEqual(output.split(), self.flags)

    def test_reject_mixed_runtime_workload_and_flags(self):
        flags = self.flags + ['-Dcraftov.pacingProbe=true', '-Xlog:gc:file=gc.log']
        control = dict(jar='a', label='before', inputs='b', java='25', node='25', os='mac',
                       heapScheduler='paced', spawnSeed='96488', heapTicks=1300, checkAdmission=False,
                       settlements=[8, 8, 8], jvm=flags)
        candidate = dict(control, label='after', jvm=flags[:2] + ['-Xms64m'] + flags[3:])
        check_heap([control, candidate])
        for edit in [dict(jvm=flags), dict(jar='c'), dict(inputs='d'), dict(java='26'),
                     dict(spawnSeed='0'), dict(heapScheduler='stock'), dict(settlements=[8, 8, 7])]:
            with self.subTest(edit=edit), self.assertRaises(AssertionError):
                check_heap([control, dict(candidate, **edit)])
        # #371 data from before the cadence probe remains readable.
        check_heap([dict(label='before', jar='a', jvm=self.flags),
                    dict(label='after', jar='a', jvm=candidate['jvm'][:5])])

    def test_final_list_reply_cannot_add_a_late_tick_to_the_window(self):
        ready = '在线 8 · 活动对局 0 · 保留席位 0\n'
        header = ('Craftov tick scheduler=paced tps=20\n' + 'open x\n' * 9 + 'spawn x\n' * 24
                  + ready * 3 + 'close x\n' * 9)
        lines = [f'tick {50*i} 1 8 0 0 0 371 0 {i * 1048576} {i * 2000000} {i * 50000000} {i * 1000000}\n'
                 for i in range(301)]
        report = dict(heapTicks=301, totalAllocatedMiB=300, processCpuSec=.6, schedulerCpuSec=.3,
                      phases=[dict(chunks=371)])
        with tempfile.TemporaryDirectory(dir=Path(__file__).resolve().parents[3]) as tmp:
            directory = Path(tmp)
            (directory / 'report.json').write_text(json.dumps(report))
            extra = 'tick 15100 100 8 0 0 0 371 0 0 0 0 0\n'
            content = header + ''.join(lines) + extra + ready + 'stopped successfully'
            (directory / 'server.log').write_text(content)
            result = collect(directory, heap_trial=True)
            self.assertEqual(result['measuredTicks'], 301)
            self.assertEqual(result['monotonicTps'], 20)
            self.assertEqual(result['slowTicks'], [])
            (directory / 'server.log').write_text(content.replace(lines[-1], lines[-1].replace('371', '420')))
            with self.assertRaises(AssertionError):
                collect(directory, heap_trial=True)

    def test_forced_gc_and_shutdown_do_not_inflate_pauses(self):
        log = ('Using G1\nGC(1) Pause Young (Normal) 46M->20M(66M) 2.125ms\n'
               'GC(2) Pause Remark 52M->50M(120M) 1.000ms\n'
               'GC(2) Concurrent Mark Cycle 20.012ms\n'
               'GC(3) Pause Full (Diagnostic Command) 71M->30M(95M) 11.999ms\n'
               'GC(4) Pause Young (Normal) 43M->32M(95M) 1.111ms\n')
        info = gc_metrics(log)
        self.assertEqual(info['gcLastCapacityMiB'], 120)
        self.assertEqual(info['gcPauses'], 2)
        self.assertEqual(info['gcPauseMs'], 3.125)
        self.assertEqual(info['gcFull'], 0)
        with self.assertRaises(AssertionError):
            gc_metrics(log.split('Pause Full')[0])

    def test_missing_rss_and_guards_cannot_enter_medians(self):
        run = dict(rss={name: [322] * n for name, n in SAMPLES.items()}, phases=[
            dict(name=name, raids=n, online=8, visibleGuards=1, markerUpdates=0, nights=0, rssMiB=322)
            for name, n in zip(SAMPLES, [0, 1, 4, 4, 0])])
        sample_check(run)
        run['phases'][2]['visibleGuards'] = 0
        with self.assertRaises(AssertionError):
            sample_check(run)
        run['phases'][2]['visibleGuards'] = 1
        run['rss']['repeat'].pop()
        with self.assertRaises(AssertionError):
            sample_check(run)


if __name__ == '__main__':
    unittest.main()
