"""Exercise pack export without building the full CraftEngine archive."""
import io
import itertools
import json
import unittest
import zipfile

import pack


class PointerPackTest(unittest.TestCase):
    state = 'assets/minecraft/blockstates/sculk_vein.json'
    model = 'assets/craftov/models/block/pointer_surface.json'
    particle = 'assets/minecraft/textures/block/sculk_vein.png'

    def source(self, extra=None, particle=True):
        data = io.BytesIO()
        with zipfile.ZipFile(data, 'w') as archive:
            if particle:
                archive.writestr(self.particle, (pack.ROOT / 'src/main/resources/pack/craftov/resourcepack'
                                                / self.particle).read_bytes())
            for stage in range(10):
                archive.writestr(f'assets/minecraft/textures/block/destroy_stage_{stage}.png', bytes([stage]))
            archive.writestr('assets/minecraft/models/block/sculk_vein.json', b'original geometry')
            for path, value in (extra or {}).items():
                archive.writestr(path, value)
        return data.getvalue()

    def test_only_dry_six_face_state_has_no_geometry(self):
        with zipfile.ZipFile(io.BytesIO(pack.clear_pointer(self.source()))) as archive:
            parts = json.loads(archive.read(self.state))['multipart']
            model = json.loads(archive.read(self.model))
        self.assertEqual({'textures': {'particle': 'minecraft:block/sculk_vein'}, 'elements': []}, model)
        faces = ['north', 'east', 'south', 'west', 'up', 'down']
        rotations = [{}, {'y': 90}, {'y': 180}, {'y': 270}, {'x': 270}, {'x': 90}]
        vanilla = [{'model': 'minecraft:block/sculk_vein', 'uvlock': True, **rotation} if rotation else
                   {'model': 'minecraft:block/sculk_vein'} for rotation in rotations]
        for values in itertools.product(('true', 'false'), repeat=7):
            state = dict(zip(faces + ['waterlogged'], values))
            with self.subTest(state=state):
                actual = []
                for part in parts:
                    when = part['when']
                    if any(condition.items() <= state.items() for condition in when.get('OR', [when])):
                        actual.append(part['apply'])
                expected = [model for face, model in zip(faces, vanilla) if state[face] == 'true']
                if len(expected) == 6 and state['waterlogged'] == 'false':
                    expected = [{'model': 'craftov:block/pointer_surface'}]
                self.assertEqual(expected or vanilla, actual)

    def test_pointer_export_is_additive_and_idempotent(self):
        source = self.source()
        result = pack.clear_pointer(source)
        self.assertEqual(result, pack.clear_pointer(source))
        self.assertEqual(result, pack.clear_pointer(result))
        with zipfile.ZipFile(io.BytesIO(source)) as original, zipfile.ZipFile(io.BytesIO(result)) as converted:
            self.assertEqual(original.namelist() + [self.state, self.model], converted.namelist())
            for path in original.namelist():
                self.assertEqual(original.read(path), converted.read(path), path)

    def test_pointer_rejects_missing_particle_and_conflicting_assets(self):
        with self.assertRaisesRegex(ValueError, '粒子'):
            pack.clear_pointer(self.source(particle=False))
        for name in (self.model, self.state, 'overlay/' + self.state, 'overlay/' + self.particle):
            with self.subTest(name=name), self.assertRaises(ValueError):
                pack.clear_pointer(self.source({name: b'{}'}))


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
        # Upgrade both the original lower-panel fix and the later right-shifted badge.
        shifted = (b'if (id == 7 && pos.y < -15.0 && ui.y < 220.0) {'
                   b'pos.y += min(20.0, (220.0 - ui.y) * 0.5);pos.x += 58.0;}')
        for previous in (b'', shifted):
            earlier = io.BytesIO()
            with zipfile.ZipFile(io.BytesIO(converted)) as archive, zipfile.ZipFile(earlier, 'w') as old:
                expected = archive.read(target)
                old.writestr(target, expected[:expected.index(b'if (id == 7')] + previous + shader)
            with zipfile.ZipFile(io.BytesIO(pack.responsive_hud(earlier.getvalue()))) as upgraded:
                self.assertEqual(expected, upgraded.read(target))
                self.assertEqual(1, expected.count(b'id == 7 && pos.y < -15.0'))
                self.assertNotIn(b'pos.x += 58.0;', expected)
                self.assertIn(b'min(5.0, (220.0 - ui.y) * 0.125)', expected)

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
