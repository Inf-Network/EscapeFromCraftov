"""Exercise versioned shader export without building the full CraftEngine archive."""
import io
import json
import unittest
import zipfile

import pack


class CompatiblePackTest(unittest.TestCase):
    shader = 'assets/minecraft/shaders/core/rendertype_lines.fsh'

    def source(self, overlays=None, shader=True):
        output = io.BytesIO()
        with zipfile.ZipFile(output, 'w') as src:
            src.writestr('pack.mcmeta', json.dumps({
                'pack': {'min_format': [75, 0], 'max_format': [97, 1]},
                'overlays': {'entries': overlays or []}}))
            src.writestr('assets/craftov/font/panel.json', b'unchanged')
            if shader:
                src.writestr(self.shader, b'old lines')
        return output.getvalue()

    def test_compact_font_requires_every_sheet(self):
        root = pack.ROOT / 'src/main/resources'
        manifest = json.loads((root / 'ui/reward-panels.json').read_bytes())
        sheets = [name for name in manifest if '/compact_' in name]
        self.assertTrue(sheets)
        for skip in (None, sheets[0]):
            output = io.BytesIO()
            with zipfile.ZipFile(output, 'w') as archive:
                for name in manifest:
                    if name != skip:
                        archive.write(root / 'pack/craftov/resourcepack' / name, name)
            with zipfile.ZipFile(io.BytesIO(output.getvalue())) as archive:
                self.assertEqual(skip is None, pack.has_reward_panels(archive))

    def test_responsive_hud_is_idempotent_and_scoped_to_betterhud(self):
        out = io.BytesIO()
        target = 'betterhud_1_21_6/assets/minecraft/shaders/core/rendertype_text.vsh'
        other = target.replace('betterhud_1_21_6', 'other')
        shader = b'pos.x += xGui;pos.y += yGui;'
        with zipfile.ZipFile(out, 'w') as archive:
            for name in (target, other):
                archive.writestr(name, shader)
        converted = pack.responsive_hud(out.getvalue())
        self.assertEqual(converted, pack.responsive_hud(converted))
        with zipfile.ZipFile(io.BytesIO(converted)) as archive:
            self.assertEqual(shader, archive.read(other))
            self.assertIn(b'pos.y -= 24.0;', archive.read(target))
            self.assertIn(b'id == 6', archive.read(target))
            self.assertIn(b'id == 7 && pos.y < -15.0', archive.read(target))
            self.assertEqual(1, archive.read(target).count(b'pos.y -= 24.0'))
        # Re-exporting a ZIP from before the badge must not shift the lower panels twice.
        earlier = io.BytesIO()
        with zipfile.ZipFile(io.BytesIO(converted)) as archive, zipfile.ZipFile(earlier, 'w') as old:
            for name in archive.namelist():
                value = archive.read(name)
                if name == target:
                    value = value[:value.index(b'if (id == 7')] + shader
                old.writestr(name, value)
        with zipfile.ZipFile(io.BytesIO(pack.responsive_hud(earlier.getvalue()))) as upgraded:
            self.assertEqual(1, upgraded.read(target).count(b'pos.y -= 24.0'))
            self.assertEqual(1, upgraded.read(target).count(b'id == 7 && pos.y < -15.0'))

    def test_clock_export_only_aligns_the_medical_bar_and_is_repeatable(self):
        data = io.BytesIO()
        path = 'assets/betterhud/font/hud_craftov_hud_image.json'
        providers = [dict(type='bitmap', file=f'betterhud:image_image_craftov_{kind}_bar_left_32_{frame}.png',
                          ascent=y) for frame in range(1, 33) for kind, y in [('med', -20), ('downed', -5), ('extract', -6)]]
        with zipfile.ZipFile(data, 'w') as archive:
            archive.writestr(path, json.dumps(dict(providers=providers)))
            archive.writestr('untouched.png', b'asset')
        output = pack.action_clock_font(data.getvalue())
        self.assertEqual(output, pack.action_clock_font(output))
        with zipfile.ZipFile(io.BytesIO(output)) as archive:
            self.assertEqual(archive.read('untouched.png'), b'asset')
            rows = json.loads(archive.read(path))['providers']
            self.assertEqual(len(providers), len(rows))
            for original, result in zip(providers, rows):
                if '_med_bar_' in original['file']:
                    original['ascent'] = -5
                self.assertEqual(original, result)

    def test_versioned_shader(self):
        original = self.source([{'directory': 'existing'}])
        converted = pack.compatible(original)
        self.assertEqual(converted, pack.compatible(original))
        self.assertEqual(converted, pack.compatible(converted))
        with zipfile.ZipFile(io.BytesIO(converted)) as dest:
            metadata = json.loads(dest.read('pack.mcmeta'))
            self.assertEqual([104, 0], metadata['pack']['max_format'])
            existing, layer = metadata['overlays']['entries']
            self.assertEqual('existing', existing['directory'])
            self.assertEqual(b'unchanged', dest.read('assets/craftov/font/panel.json'))
            self.assertNotIn(self.shader, dest.namelist())
            self.assertEqual(b'old lines', dest.read(layer['directory'] + '/' + self.shader))
            for version in (75, 84, 88, 97, 104):
                self.assertEqual(version < 97, layer['min_format'] <= [version, 0] <= layer['max_format'])

    def test_preserve_unrelated_archives_and_reject_a_conflicting_layer(self):
        unrelated = self.source(shader=False)
        self.assertEqual(unrelated, pack.compatible(unrelated))
        with self.assertRaises(ValueError):
            pack.compatible(self.source([{'directory': 'craftov_lines_75_96'}]))


if __name__ == '__main__':
    unittest.main()
