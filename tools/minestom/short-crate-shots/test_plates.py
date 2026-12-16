"""Compare the local inventory plates to the server's checked-in rarity art without running Minecraft."""
import json
from pathlib import Path
import sys
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

from PIL import Image
import yaml

REPO = Path(__file__).resolve().parents[3]
sys.path.insert(0, str(REPO / 'client/tools'))
import search_icons as art


class LocalPlates(unittest.TestCase):
    def test_inventory_only(self):
        resources = REPO / 'src/main/resources'
        server = resources / 'pack/craftov/resourcepack/assets/craftov/textures/item/gui'
        items = yaml.safe_load((resources / 'items.yml').read_text(encoding='utf-8'))['items']
        assets = art.ROOT
        with TemporaryDirectory() as tmp, patch.object(art, 'ROOT', Path(tmp)):
            loot = [name for name, row in items.items() if row['category'] in ('VALUABLE', 'COLLECTIBLE')]
            self.assertEqual(43, len(loot))
            for name in loot:
                with self.subTest(name=name):
                    art.generate(name, items)
                    asset = json.loads((assets / f'items/{name}.json').read_text())
                    self.assertTrue(asset['oversized_in_gui'])
                    model = asset['model']
                    self.assertEqual('minecraft:display_context', model['property'])
                    self.assertEqual('craftov_enhancement:item/' + name, model['fallback']['model'])
                    self.assertEqual([{'when': 'gui', 'model': {'type': 'minecraft:model',
                                      'model': 'craftov_enhancement:item/gui/' + name}}], model['cases'])
                    gui = json.loads((assets / f'models/item/gui/{name}.json').read_text())
                    self.assertEqual([1.125] * 3, gui['display']['gui']['scale'])
                    with Image.open(server / f'{name}.png') as original, \
                            Image.open(assets / f'textures/item/gui/{name}.png') as local, \
                            Image.open(assets / f'textures/item/{name}.png') as held:
                        self.assertEqual((32, 32), held.size)
                        self.assertEqual(0, held.getpixel((0, 0))[3])
                        self.assertEqual((36, 36), local.size)
                        if name not in art.LOCAL_ART:
                            self.assertEqual(original.tobytes(), local.tobytes())
                            self.assertEqual((server.parent / f'{name}.png').read_bytes(),
                                             (assets / f'textures/item/{name}.png').read_bytes())
                        for box in ((0, 0, 36, 2), (0, 34, 36, 36), (0, 2, 2, 34), (34, 2, 36, 34)):
                            self.assertEqual(original.convert('RGBA').crop(box).tobytes(), local.crop(box).tobytes())
            for path in Path(tmp).rglob('*'):
                if not path.is_file():
                    continue
                shipped = assets / path.relative_to(tmp)
                if path.suffix == '.png':
                    with Image.open(path) as new, Image.open(shipped) as old:
                        self.assertEqual(new.size, old.size)
                        self.assertEqual(new.convert('RGBA').tobytes(), old.convert('RGBA').tobytes())
                else:
                    self.assertEqual(path.read_bytes(), shipped.read_bytes())


if __name__ == '__main__':
    unittest.main()
