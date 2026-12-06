#!/usr/bin/env python3
"""A TCP relay that adds network delay, to see what players far from the server see (issue #211).

    python3 tools/shots/lagrelay.py --listen 26700 --to 127.0.0.1:26711 --delay 40 [--jitter 10]

Every chunk of bytes, in either direction, is passed on --delay ms (plus up to --jitter ms, keeping
order) after it arrived, so a round trip costs twice --delay. Run a client against it with
SHOTS_JOIN=127.0.0.1:26700 tools/shots/shots.py run --port 26711 <scene>.
"""
import argparse
import asyncio
import random
import time


async def pump(reader, writer, delay, jitter):
    queue = asyncio.Queue()

    async def send():
        due_last = 0.0
        while True:
            due, data = await queue.get()
            if data is None:
                break
            wait = due - time.monotonic()
            if wait > 0:
                await asyncio.sleep(wait)
            writer.write(data)
            await writer.drain()
        writer.close()

    sender = asyncio.create_task(send())
    last_due = 0.0
    try:
        while True:
            data = await reader.read(65536)
            if not data:
                break
            due = max(last_due, time.monotonic() + (delay + random.uniform(0, jitter)) / 1000)
            last_due = due
            await queue.put((due, data))
    finally:
        await queue.put((0, None))
        await sender


async def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--listen', type=int, required=True)
    ap.add_argument('--to', required=True)
    ap.add_argument('--delay', type=float, default=40)
    ap.add_argument('--jitter', type=float, default=0)
    a = ap.parse_args()
    host, port = a.to.rsplit(':', 1)

    async def handle(cr, cw):
        sr, sw = await asyncio.open_connection(host, int(port))
        await asyncio.gather(pump(cr, sw, a.delay, a.jitter), pump(sr, cw, a.delay, a.jitter))

    server = await asyncio.start_server(handle, '127.0.0.1', a.listen)
    print(f'relaying 127.0.0.1:{a.listen} -> {a.to} with {a.delay} ms each way (+{a.jitter} jitter)', flush=True)
    async with server:
        await server.serve_forever()


asyncio.run(main())
