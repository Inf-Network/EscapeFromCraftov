"""Only generated inputs, inside this checkout's build directory. No running server needed."""
import hashlib
import json
import os
from pathlib import Path
import stat
import tempfile
import unittest
from unittest.mock import patch

import import_paper as tool

SELLER = 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa'
BUYER = 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb'
UID = 'cccccccc-cccc-4ccc-8ccc-cccccccccccc'
ORDER_UID = 'dddddddd-dddd-4ddd-8ddd-dddddddddddd'
OPAQUE = {'future': [None, 123456789012345678901234567890, {'value': '扩展'}]}


def write(path, value):
    path.write_text(json.dumps(value, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')


def contents(directory):
    return {p.relative_to(directory).as_posix(): p.read_bytes() for p in directory.rglob('*') if p.is_file()}


def digest(files):
    result = hashlib.sha256()
    for key in sorted(files, key=lambda name: (name == 'market.json', name)):
        result.update(key.encode('ascii') + b'\0' + hashlib.sha256(files[key]).digest())
    return result.hexdigest()


class OfflineImportTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        (tool.ROOT / 'build').mkdir(exist_ok=True)
        classes = tempfile.TemporaryDirectory(prefix='offline-classes-', dir=tool.ROOT / 'build')
        cls.addClassCleanup(classes.cleanup)
        cls.cp = tool.compile_checker(classes.name)

    def setUp(self):
        scratch = tempfile.TemporaryDirectory(prefix='offline-case-', dir=tool.ROOT / 'build')
        self.addCleanup(scratch.cleanup)
        self.root = Path(scratch.name)
        self.paper = self.root / 'paper'
        self.players = self.paper / 'players'
        self.players.mkdir(parents=True)
        self.seller = self.players / (SELLER + '.json')
        self.buyer = self.players / (BUYER + '.json')
        self.market = self.paper / 'market.json'
        self.target = self.root / 'new run'
        self.asset = dict(id='pack_1', amount=1, uid=UID, contents=[dict(id='gold_bar', amount=2)], **OPAQUE)
        self.profile = dict(uuid=SELLER, name='测试甲', money=101, points=4, receivedStarter=True,
                            stash=[self.asset], mail=[dict(id='old', claimed=True, items=[self.asset])], **OPAQUE)
        self.other = dict(uuid=BUYER, name='Buyer', money=50_000, receivedStarter=True,
                          secure=[dict(id='gold_bar', amount=1)], mailbox=[], loadout={})
        self.row = dict(id='ff1', seller=SELLER, sellerName='测试甲', created=1, expires=2, price=50000,
                        item=dict(id='gold_bar', amount=1, uid=ORDER_UID, **OPAQUE), **OPAQUE)
        self.book = dict(version=1, listings=[self.row], history={'gold_bar': [0, 55000, 53000]},
                         reference={'gold_bar': 54000.5}, virtualDay=19000, virtualSales={SELLER + ':gold_bar': 2}, **OPAQUE)
        write(self.seller, self.profile)
        write(self.buyer, self.other)
        write(self.market, self.book)

    def migrate(self, *args, target=None, players=None, market=None):
        return tool.convert(tool.arguments(['--players', str(players or self.players), '--market', str(market or self.market),
                                           '--target', str(target or self.target), *args]), self.cp)

    def rejected(self, *args, reason=None, **kwargs):
        original = contents(self.paper)
        with self.assertRaises((ValueError, OSError)) as error:
            self.migrate('--publish', *args, **kwargs)
        if reason is not None:
            self.assertIn(reason, str(error.exception))
        self.assertFalse(os.path.lexists(self.target))
        self.assertEqual(original, contents(self.paper))
        self.assertFalse(list(self.root.rglob('.craftov-import-*')))

    def test_preview_publish_replay_and_expired_listing(self):
        original = contents(self.paper)
        preview = self.migrate()
        self.assertFalse(self.target.exists())
        self.assertEqual(preview['sourceSha256'], digest(original))
        self.assertEqual((2, 4, 2, 1, 1), tuple(preview[k] for k in ('players', 'items', 'uniqueItems', 'listings', 'expired')))
        self.assertEqual(preview, self.migrate('--publish', '--expect-sha256', preview['sourceSha256']))
        data = self.target / 'minestom-data'
        self.assertEqual(stat.S_IMODE(self.target.stat().st_mode), 0o700)
        self.assertEqual(contents(self.players), contents(data / 'players'))
        self.assertEqual(preview, json.loads((self.target / 'import-report.json').read_text()))
        self.assertEqual(preview['outputSha256'], digest(contents(data)))
        expected = dict(self.book, listings={'ff1': self.row}, revision=1)
        expected.pop('version')
        self.assertEqual(expected, json.loads((data / 'market.json').read_text()))
        first = contents(self.target)
        with self.assertRaises(ValueError):
            self.migrate('--publish')
        again = self.root / 'again'
        self.assertEqual(preview, self.migrate('--publish', target=again))
        self.assertEqual(first, contents(self.target))
        self.assertEqual(first, contents(again))
        self.assertEqual(original, contents(self.paper))

    def test_settled_claim_and_empty_market(self):
        write(self.buyer, dict(self.other, claims=[{'readyAt': 123, 'item': self.row['item']}]))
        write(self.market, {'version': 1, 'listings': []})
        report = self.migrate('--check')
        self.assertEqual((2, 0), (report['uniqueItems'], report['listings']))
        self.assertFalse(self.target.exists())

    def test_each_claim_requires_an_explicit_deadline(self):
        claim = dict(item=dict(id='gold_bar', amount=1))
        due = dict(claim, readyAt=123)
        pending = dict(claim, readyAt=4102444800000)
        for fields in ({}, {'readyAt': None}, {'readyAt': -1}, {'readyAt': 123, 'waitingFor': 'open'}):
            with self.subTest(fields=fields):
                write(self.buyer, dict(self.other, claims=[due, dict(claim, **fields)]))
                self.rejected(reason='readyAt' if not fields else None)
        write(self.buyer, dict(self.other, claims=[due, pending]))
        self.migrate('--publish')
        self.assertEqual(contents(self.players), contents(self.target / 'minestom-data/players'))

    def test_invalid_production_cannot_block_a_facility(self):
        job = dict(recipe='m_bandage', endsAt=123)
        levels = dict(generator=1, medstation=1)
        for facility, craft in [('unknown', job), ('generator', job), ('workbench', job),
                                ('medstation', dict(job, recipe='old')), ('medstation', dict(endsAt=123)),
                                ('medstation', dict(recipe='m_bandage')), ('medstation', dict(job, endsAt=0)),
                                ('medstation', dict(job, endsAt=-1))]:
            with self.subTest(facility=facility, craft=craft):
                write(self.buyer, dict(self.other, hideout=levels, crafts={facility: craft}))
                self.rejected(reason='生产')

    def test_completed_and_running_production_stay_intact(self):
        for name, ends_at in [('complete', 123), ('running', 4102444800000)]:
            with self.subTest(name=name):
                job = dict(recipe='m_bandage', endsAt=ends_at, **OPAQUE)
                write(self.buyer, dict(self.other, hideout=dict(generator=1, medstation=1), crafts={'medstation': job}))
                self.migrate('--publish', target=self.root / name)
                self.assertEqual(contents(self.players), contents(self.root / name / 'minestom-data/players'))

    def test_identity_shape_and_unsettled_state(self):
        for change in [dict(uuid=BUYER), dict(uuid=None), dict(uuid=SELLER.upper()), dict(name=''), dict(money='1'),
                       dict(money=-1), dict(money=2**63), dict(level=0), dict(version=1), dict(schemaVersion=2),
                       dict(stashCapacity=-1), dict(secureTier=5), dict(marketIncome=-1),
                       dict(activeRaid='key'), dict(deployment={}), dict(escortEscrow=1), dict(luck={'deployed': {}}),
                       dict(luck={'raids': [{'open': True}]}), dict(luck={'raids': [{'pending': {}}]}),
                       dict(claims=[{'item': self.asset, 'waitingFor': 'open'}]), dict(claims=[{}])]:
            with self.subTest(change=change):
                write(self.seller, dict(self.profile, **change))
                self.rejected()

    def test_items_and_unique_ownership(self):
        gold = dict(id='gold_bar', amount=1)
        for change in [dict(stash=[None]), dict(stash=[{'id': 'gold_bar'}]), dict(secure=[dict(gold, amount=3)]),
                       dict(mailbox=[dict(gold, test=True)]), dict(stash=[dict(gold, insured='raid')]),
                       dict(loadout={'40': gold}), dict(stash=[dict(gold, contents=[gold])]),
                       dict(stash=[dict(id='pack_1', amount=1, contents=[dict(gold, id='unknown')])]),
                       dict(stash=[dict(gold, uid='bad')]), dict(stash=[dict(gold, uid=UID)]),
                       dict(stash=[dict(gold, uid=ORDER_UID)]), dict(mail=[dict(id='new', items=[self.asset])]),
                       dict(presets=[dict(slots={'1': 'gold_bar'}, amounts={'1': -1})])]:
            with self.subTest(change=change):
                write(self.buyer, dict(self.other, **change))
                self.rejected()

    def test_packed_container_cannot_be_withdrawn_from_secure_storage(self):
        # No shared UID or invalid item should mask the withdrawal failure.
        packed = dict(id='pack_1', amount=1, contents=[dict(id='gold_bar', amount=1)])
        write(self.buyer, dict(self.other, secure=[packed]))
        self.rejected(reason='安全箱')
        write(self.buyer, dict(self.other, stash=[packed]))
        self.migrate('--publish')
        self.assertEqual(contents(self.players), contents(self.target / 'minestom-data/players'))

    def test_backup_limit_applies_to_converted_market_bytes(self):
        self.assertEqual(128 * 1024 * 1024, tool.OUTPUT_MARKET_LIMIT)
        # Scale down the boundary, not the conversion. Include UTF-8 and the final newline.
        limit = len('{"note":"界","revision":1,"listings":{}}\n'.encode('utf-8'))
        with patch.object(tool, 'OUTPUT_MARKET_LIMIT', limit):
            write(self.market, dict(version=1, listings=[], note='界x'))
            with self.assertRaisesRegex(ValueError, 'market.json'):
                self.migrate('--check')
            self.rejected(reason='market.json')
            write(self.market, dict(version=1, listings=[], note='界'))
            self.assertGreater(self.market.stat().st_size, limit)
            self.assertEqual(self.migrate('--check'), self.migrate('--publish'))
            self.assertEqual(limit, (self.target / 'minestom-data/market.json').stat().st_size)

    def test_market_header_and_prices(self):
        for change in [dict(version=0), dict(version=2), dict(version='1'), dict(revision=1), dict(listings={}),
                       dict(listings=[self.row, self.row]), dict(history={'gold_bar': [-1]}),
                       dict(reference={'gold_bar': -1}), dict(virtualSales={SELLER + ':gold_bar': -1})]:
            with self.subTest(change=change):
                write(self.market, dict(self.book, **change))
                self.rejected()
        write(self.market, {'listings': []})
        self.rejected()

    def test_market_rows(self):
        for change in [dict(id='???'), dict(seller=UID), dict(seller='1-1-1-1-1'), dict(sellerName=''),
                       dict(created=-1), dict(expires=1), dict(price=0), dict(price=10**9), dict(price='5'),
                       dict(item=None), dict(item=dict(self.row['item'], kit=True)), dict(item=self.asset)]:
            with self.subTest(change=change):
                write(self.market, dict(self.book, listings=[dict(self.row, **change)]))
                self.rejected()

    def test_broken_documents_and_duplicate_keys(self):
        for invalid in (b'', b'\xff', b'{', self.market.read_bytes() + b'{}', b'{"version":1,"version":1,"listings":[]}'):
            self.market.write_bytes(invalid)
            self.rejected()
        write(self.market, self.book)
        self.seller.write_bytes(b'{"money":100,' + self.seller.read_bytes()[1:])
        self.rejected()

    def test_only_the_committed_market_filename_is_an_input(self):
        for name in ('market.json.abc.tmp', 'market.json.tmp', 'market.json.unsaved', 'market.pending', 'copy.json'):
            with self.subTest(name=name):
                candidate = self.market.rename(self.paper / name)
                try:
                    self.rejected(market=candidate, reason='文件名必须是 market.json')
                    with self.assertRaisesRegex(ValueError, '文件名必须是 market.json'):
                        self.migrate('--check', market=candidate)
                finally:
                    candidate.rename(self.market)

    def test_wrong_names_markers_and_links(self):
        for path in (self.players / 'invalid.json', self.players / (SELLER + '.json.unsaved'),
                     self.paper / 'market.pending', self.paper / 'market.json.a23.tmp',
                     self.paper / 'market.json.tmp', self.paper / 'market.json.unsaved'):
            path.touch()
            self.rejected()
            path.unlink()
        self.rejected(target=self.players / 'run')
        self.rejected(target=self.root / 'missing' / 'run')
        alias = self.root / 'alias'
        alias.symlink_to(self.paper, target_is_directory=True)
        self.rejected(players=alias / 'players')
        self.rejected(market=alias / 'market.json')
        link = self.players / (UID + '.json')
        link.symlink_to(self.seller)
        self.rejected()
        link.unlink()
        os.link(self.market, self.root / 'hardlink')
        self.rejected()

    def test_digest_pins_the_preview(self):
        preview = self.migrate('--check')
        write(self.buyer, dict(self.other, money=1))
        self.rejected('--expect-sha256', preview['sourceSha256'])

    def test_source_changes_before_commit(self):
        real_snapshot = tool.snapshot

        def changing(players, market, dest=None, **kwargs):
            if players == self.players and dest is None:
                write(self.seller, dict(self.profile, money=91))
            return real_snapshot(players, market, dest, **kwargs)

        with patch.object(tool, 'snapshot', changing), self.assertRaisesRegex(ValueError, '源文件发生变化'):
            self.migrate('--publish')
        self.assertFalse(self.target.exists())
        self.assertFalse(list(self.root.rglob('.craftov-import-*')))

    def test_competing_publisher_wins_even_with_empty_directory(self):
        move = tool.exclusive_move
        winner = []

        def compete(source, target):
            if target == self.target:
                target.mkdir()
                winner.append(target.stat())
            move(source, target)

        with patch.object(tool, 'exclusive_move', compete), self.assertRaises(OSError):
            self.migrate('--publish')
        self.assertTrue(os.path.samestat(winner[0], self.target.stat()))
        self.assertEqual([], list(self.target.iterdir()))
        self.assertFalse(list(self.root.rglob('.craftov-import-*')))

    def test_sync_failure_leaves_no_partial_target(self):
        with patch.object(tool, 'sync', side_effect=OSError('simulated write failure')):
            self.rejected()
        self.migrate('--publish')
        self.assertTrue((self.target / 'import-report.json').is_file())

    def test_sync_failure_after_rename_keeps_complete_target(self):
        real_sync = tool.sync

        def fail_parent(path):
            if path == self.root:
                raise OSError('simulated directory sync failure')
            real_sync(path)

        with patch.object(tool, 'sync', fail_parent), self.assertRaisesRegex(OSError, '目标已发布'):
            self.migrate('--publish')
        report = json.loads((self.target / 'import-report.json').read_text())
        self.assertEqual(report['outputSha256'], digest(contents(self.target / 'minestom-data')))
        with self.assertRaises(ValueError):
            self.migrate('--publish')


if __name__ == '__main__':
    unittest.main()
