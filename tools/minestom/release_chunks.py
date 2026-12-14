"""Validate the actual Anvil chunks used by Worlds, RaidMap and the training course."""
import io
import math
import zlib

import nbtlib

# Worlds.HOME in the exported craftov_lobby template.
HOME = (0.5, 18.5)
MAX_NBT = 8 << 20  # Terrain.regions uses the same uncompressed limit.


def points(maps):
    yield 'craftov_lobby', '大厅出生点', *HOME
    for data in maps:
        for key in ('spawns', 'extracts', 'containers', 'switches', 'doors', 'ai', 'bosses'):
            for i, point in enumerate(data.get(key, [])):
                yield data['template'], f"{data['id']} {key}[{i}]", point['x'], point['z']
        if 'camera' in data:
            yield data['template'], f"{data['id']} camera", data['camera']['x'], data['camera']['z']


class ChunkReader(io.BytesIO):
    # nbtlib otherwise treats a missing final compound terminator as a zero byte.
    def read(self, size=-1):
        if size < 0 or size > MAX_NBT:
            raise ValueError('无效的 NBT 读取长度')
        data = super().read(size)
        if len(data) != size:
            raise ValueError('NBT 被截断')
        return data


def chunk_data(region, x, z):
    index = 4 * ((x & 31) + 32 * (z & 31))
    location = int.from_bytes(region[index:index + 4], 'big')
    offset, allocated = (location >> 8) * 4096, (location & 255) * 4096
    if offset < 8192 or not allocated or offset + allocated > len(region):
        raise ValueError('区块不存在或扇区越界')
    length = int.from_bytes(region[offset:offset + 4], 'big')
    if not 1 < length <= allocated - 4:
        raise ValueError('区块长度无效')
    compression = region[offset + 4]
    payload = region[offset + 5:offset + 4 + length]
    if compression in (1, 2):
        decoder = zlib.decompressobj(31 if compression == 1 else 15)
        payload = decoder.decompress(payload, MAX_NBT + 1)
        if not decoder.eof or decoder.unused_data or len(payload) > MAX_NBT:
            raise ValueError('区块压缩数据损坏或过大')
    elif compression != 3:
        raise ValueError('不支持的区块压缩类型')
    reader = ChunkReader(payload)
    chunk = nbtlib.File.parse(reader)
    if reader.tell() != len(payload) or (chunk.get('xPos'), chunk.get('zPos')) != (x, z):
        raise ValueError('区块坐标或 NBT 长度不匹配')
    if chunk.get('Status') != 'minecraft:full':
        raise ValueError('区块未完整生成')
    return chunk


def has_terrain(chunk):
    # Check the indices actually used. An unused non-air palette entry is not terrain.
    occupied = False
    for section in chunk['sections']:
        if not -4 <= section['Y'] < 20 or 'block_states' not in section:
            continue
        states = section['block_states']
        palette = [str(block['Name']) not in ('minecraft:air', 'minecraft:void_air', 'minecraft:cave_air')
                   for block in states['palette']]
        if len(palette) == 1:
            occupied |= palette[0]
            continue
        bits = max(4, (len(palette) - 1).bit_length())
        per_long = 64 // bits
        if not palette or len(states['data']) != (4096 + per_long - 1) // per_long:
            raise ValueError('区块方块表长度错误')
        mask = (1 << bits) - 1
        for i, word in enumerate(states['data']):
            word = int(word)
            for _ in range(min(per_long, 4096 - i * per_long)):
                occupied |= palette[word & mask]
                word >>= bits
    return occupied


def validate(files, maps):
    seen = set()
    for template, label, pos_x, pos_z in points(maps):
        x, z = math.floor(pos_x) // 16, math.floor(pos_z) // 16
        if (template, x, z) in seen:
            continue
        seen.add((template, x, z))
        path = f'content/templates/{template}/region/r.{x >> 5}.{z >> 5}.mca'
        try:
            if path not in files:
                raise ValueError('缺少区域文件')
            if not has_terrain(chunk_data(files[path], x, z)):
                raise ValueError('区块无地形')
        except (ValueError, KeyError, TypeError, IndexError, AttributeError, RecursionError, zlib.error) as error:
            raise ValueError(f'{label} 区块 ({x}, {z}) {path}：{error}') from error
    return len(seen)
