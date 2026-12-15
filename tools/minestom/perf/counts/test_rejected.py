"""A rejected timing sample must still match the workload and published rejection reason."""
import contextlib
import io
import json
from pathlib import Path
import shutil
import tempfile
import unittest

from check_rejected import check


class RejectedPairTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        source = Path(__file__).resolve().parents[4] / 'docs/benchmarks'
        for suffix in ('.json', '.zip', '-rejected.json', '-rejected.zip'):
            shutil.copyfile(source / ('paired-653' + suffix), Path(temp.name) / ('sample' + suffix))
        self.file = Path(temp.name) / 'sample-rejected.json'
        self.data = json.loads(self.file.read_text())
        self.paper = self.data['records'][1]

    def reject(self, reason):
        self.file.write_text(json.dumps(self.data))
        with self.assertRaisesRegex(ValueError, reason), contextlib.redirect_stdout(io.StringIO()):
            check(self.file)

    def test_timing_magnitude_is_not_just_an_error_label(self):
        self.paper['inputs'][42][0] += 100
        self.reject('Rejection record')

    def test_secondary_late_inputs_are_verified(self):
        self.paper['inputs'][43][0] -= 40
        self.reject('Rejection record')

    def test_bad_seats_still_fail_on_rejected_leg(self):
        self.paper['raidKeys'] = ['wrong'] * 8
        self.reject('Mismatch with saved seats')

    def test_pair_order_must_match_the_accepted_trial(self):
        self.data['records'].reverse()
        self.reject('Different target')

    def test_rejected_pair_cannot_reuse_an_accepted_tag(self):
        tag = json.loads(self.file.with_name('sample.json').read_text())['records'][0]['tag']
        for record in self.data['records']:
            record['tag'] = tag
        self.reject('Reused pair')


if __name__ == '__main__':
    unittest.main()
