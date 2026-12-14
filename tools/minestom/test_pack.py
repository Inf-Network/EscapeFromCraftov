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
