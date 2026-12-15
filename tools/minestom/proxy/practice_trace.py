"""Enable private practice receipts only on a disposable local server."""

from concurrent.futures import ThreadPoolExecutor
from contextlib import contextmanager
import re
from threading import Event
import time


def enable_trace(folder):
    with (folder / 'practice.properties').open('x') as config:
        config.write('handlers=java.util.logging.ConsoleHandler\n'
                     '.level=INFO\n'
                     'java.util.logging.ConsoleHandler.level=FINE\n'
                     'java.util.logging.ConsoleHandler.encoding=UTF-8\n'
                     'java.util.logging.SimpleFormatter.format=%4$s %5$s%6$s%n\n'
                     'net.infnetwork.snowball.craftov.minestom.Practice.level=FINE\n')
    return folder / 'practice.properties'


def trace(run):
    return (run / 'server.log').read_text(errors='replace')


@contextmanager
def observe(run, start):
    # Decouple log polling from the blocking GLFW calls. The client agent socket still
    # belongs exclusively to the rendering scenario. Never shift the observed positions.
    offset = len(trace(run))
    audio = run / 'mix.wav'
    done = Event()
    receipts = []

    def collect():
        while True:
            hits = re.findall(r'^FINE 命中\S+ · 共 (\d+) 次', trace(run)[offset:], re.M)
            for hit in hits[len(receipts):]:
                receipts.append(dict(number=int(hit), byte=audio.stat().st_size,
                                     source='server', time=time.monotonic() - start))
            if done.wait(.005):
                return

    with ThreadPoolExecutor(max_workers=1) as pool:
        watcher = pool.submit(collect)
        try:
            yield receipts
        finally:
            done.set()
            watcher.result()
