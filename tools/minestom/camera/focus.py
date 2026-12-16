"""One isolated, offline 1.21.11 INF range run. No screenshots or host input hooks."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import secrets
import shlex
import shutil
import signal
import subprocess
import sys
import tempfile
import time
from types import SimpleNamespace
from unittest.mock import patch
import zipfile

sys.dont_write_bytecode = True
import run as camera
import dialog_matrix as driver
import inf_fixture
import mixed
from ui_proxy import sandbox

HERE, ROOT, MC = camera.HERE, camera.ROOT, camera.MC
PORT, PACK, CONTROL = 27851, 27852, 27853
SIZE = '960x540'


def digest(path, algorithm='sha256'):
    return hashlib.new(algorithm, path.read_bytes()).hexdigest()


def snapshot(folder, args):
    # Reuse the existing private snapshot, loader checks, RenderTrace and buffered Samples.
    with patch.dict(camera.EXPECTED, {args.version: args.sha256}):
        camera.build(folder, args.version, args.client_build)
    stem = f'inf-client-{MC}-{args.version}'
    artifacts = folder / 'inputs/client/build'
    jar = artifacts / 'libs' / (stem + '.jar')
    pack = artifacts / 'distributions' / (stem + '.mrpack')
    pack_hash = digest(pack)
    if args.mrpack_sha256 and args.mrpack_sha256 != pack_hash:
        raise ValueError('Unexpected mrpack SHA-256')
    with zipfile.ZipFile(pack) as z:
        if (json.loads(z.read('modrinth.index.json'))['versionId'] != args.version
                or z.read('overrides/mods/' + jar.name) != jar.read_bytes()):
            raise ValueError('Unexpected mrpack version or embedded JAR')
    mixin, = (mixed.GAME / 'libraries/net/fabricmc/sponge-mixin').glob('*/*.jar')
    classes = folder / 'classes'
    subprocess.run(['javac', '-J-Djava.awt.headless=true', '-J-Djava.io.tmpdir=' + str(folder),
                    '--release', '21', '-proc:none', '-cp', f'{mixin}:{classes}', '-d', classes,
                    HERE / 'FocusTrace.java', HERE / 'FocusFrame.java'], check=True, cwd=folder)
    with zipfile.ZipFile(folder / 'observer.jar') as base, zipfile.ZipFile(folder / 'focus.jar', 'x') as out:
        config = json.loads(base.read('camera.mixins.json'))
        config['client'] = ['RenderTrace', 'FocusTrace', 'MainHandTrace', 'LayerTrace', 'AppliedTransformTrace']
        out.writestr('fabric.mod.json', base.read('fabric.mod.json'))
        out.writestr('camera.mixins.json', json.dumps(config))
        for file in sorted(classes.rglob('*.class')):
            out.write(file, file.relative_to(classes))
    return jar.name, pack_hash


def mark_synthetic_events(shots):
    # Only the disposable Fabric bridge's delivery of our own Agent.Ev commands.
    # Timestamp just before the callback in the same JVM clock as Samples.write.
    bridge = shots.GAME_DIR / 'bridge/Hooks.java'
    source = bridge.read_text()
    callback = 'buttonFn.invoke(window, ev.code(), ev.action(), mods());'
    if shots.AGENT_SRC != bridge.parent or source.count(callback) != 1:
        raise RuntimeError('Unexpected local agent bridge')
    bridge.write_text(source.replace(callback, '''long delivered = System.nanoTime();
                    buttonFn.invoke(window, ev.code(), ev.action(), mods());
                    if (ev.code() == GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
                        System.out.println("FOCUS_EDGE " + ev.action() + " " + delivered);
                    }'''))


def exercise(shots, run, case, state, *, arrival, fabric):
    args, jar_name = shots.focus_args, shots.focus_jar
    cfg = SimpleNamespace(port=PORT, java=str(run / 'local-java'), size=SIZE, gui_scale=3, lang='zh_cn',
                          name='Focus' + secrets.token_hex(4), managed_group=True)
    shots.GAME_DIR, shots.AGENT_DIR, shots.OUT = run / 'client', run / 'agent', run / 'shots'
    shots.OPTIONS.update(enableVsync='false', maxFps=str(args.fps), renderDistance='5',
                         bobView='false', fovEffectScale='1.0', mainHand='"right"')
    # The shared macOS policy allows loopback binds. launch_glfw pins and verifies the agent port.
    wrapper = run / 'local-java'
    wrapper.write_text(f"#!/bin/sh\nexec /usr/bin/sandbox-exec -p '{sandbox(PORT, PACK)}' /usr/bin/java \"$@\"\n")
    wrapper.chmod(0o700)
    prepare = inf_fixture.prepare
    installed = shots.GAME_DIR / 'mods' / jar_name

    def instrument(shots, command):
        command = prepare(shots, command)
        if digest(installed) != args.sha256:
            raise ValueError('Unexpected installed INF client')
        shutil.copyfile(run / 'focus.jar', installed.parent / 'camera-observer.jar')
        mark_synthetic_events(shots)
        return command

    with patch.object(inf_fixture, 'ROOT', run / 'inputs'), patch.object(inf_fixture, 'prepare', instrument), \
            patch.dict(os.environ, SHOTS_FOV='70'):
        mixed.launch_glfw(shots, cfg, state, fabric=True)
    session = shots.Session(cfg, None, state['agent'])
    log = shots.GAME_DIR / 'client-console.log'

    def connected():
        text = log.read_text(errors='replace')
        if state['child'].poll() is not None or 'Client disconnected with reason:' in text:
            raise RuntimeError(f'Lost isolated client, see {log}')
        return text

    session.wait_until(lambda: '独立测试档案' in connected(), 65, 'first join')
    session.wait_until(lambda: 'status=SUCCESSFULLY_LOADED' in (run / 'server.log').read_text()
                       and shots.pack_state(connected())[0] == 'applied', 60, 'resource pack')
    downloads = shots.GAME_DIR / 'downloads'
    record = json.loads((downloads / 'log.json').read_text().splitlines()[-1])
    sha = digest(driver.PACK, 'sha1')
    if (record['url'] != f'http://127.0.0.1:{PACK}/craftov-{sha}.zip' or record['hash'] != sha
            or digest(downloads / record['file']['name'], 'sha1') != sha):
        raise RuntimeError('Unexpected local resource pack')
    time.sleep(7)
    inf_fixture.verify_trace(connected(), 'LOBBY')
    session.key('Escape')
    time.sleep(.65)
    session.clear_chat()
    session.cmd('cv range')
    session.wait_until(lambda: '已进入个人靶场' in connected(), 20, 'range')
    time.sleep(3)
    session.key('1')
    time.sleep(1.5)
    session.clear_chat()
    print('Range ready, framebuffer', session.link.call('ping'), flush=True)
    for cycle in range(args.cycles):
        with session.mouse(3):
            time.sleep(1.2)
        time.sleep(1.2)
        print('Completed hold/release', cycle + 1, flush=True)
    session.cmd('cv leave')
    session.wait_until(lambda: '原配装已恢复' in connected(), 12, 'range exit')
    time.sleep(.7)
    text = connected()
    inf_fixture.verify_trace(text, 'LOBBY')
    if shots.pack_state(text)[0] != 'applied' or digest(installed) != args.sha256:
        raise RuntimeError('Client or resource pack changed during practice')
    marker = re.compile(r'^\d{2}:\d{2}:\d{2}\.\d+ \[Render thread/INFO\] \[STDOUT\]: FOCUS_EDGE ([01]) (\d+)$', re.M)
    edges = [(int(action), int(nanos)) for action, nanos in marker.findall(text)]
    (run / 'edges.json').write_text(json.dumps(edges) + '\n')


def launch(args):
    shots = mixed.load_shots()
    if not __debug__ or not shots.MACOS or os.getenv('SHOTS_JOIN') or not (ROOT / '.git').is_file():
        raise RuntimeError('Use an independent macOS worktree without connection overrides')
    if digest(mixed.GAME / 'versions' / MC / (MC + '.jar'), 'sha1') != mixed.VERSIONS[MC]:
        raise ValueError('Unexpected 1.21.11 client')
    shots.VERSION, shots.MC_DIR, shots.focus_args = MC, mixed.GAME, args
    runs = HERE / '.runs'
    runs.mkdir(exist_ok=True)
    if runs.resolve() != runs:
        raise RuntimeError('Expected local runs directory')
    run = Path(tempfile.mkdtemp(prefix=f'focus-{args.version}-', dir=runs))
    print(run, flush=True)
    shots.focus_jar, pack_hash = snapshot(run, args)
    launcher = run / 'local-server'
    launcher.write_text('#!/bin/sh\nexport CRAFTOV_STATUS_PANEL=false\nexec ' + shlex.quote(str(driver.LAUNCHER)) + '\n')
    launcher.chmod(0o700)
    metadata = dict(minecraft=MC, version=args.version, sha256=args.sha256, mrpackSha256=pack_hash,
                    serverSha256=digest(camera.LIB / 'minestom.jar'), packSha256=digest(driver.PACK),
                    cycles=args.cycles, fpsCap=args.fps, size=SIZE)
    with patch.multiple(driver, PORT=PORT, ORIGIN=PACK, CONTROL=CONTROL, LAUNCHER=launcher,
                        CASES={run.name: (960, 540, 3)}, exercise=exercise), patch.object(mixed, 'CONTROL', CONTROL):
        try:
            driver.run_case(shots, runs, run.name, fabric=True)
        finally:
            if any(shots.listener_pid(p) is not None for p in (PORT, PACK, CONTROL)):
                raise RuntimeError('Shutdown not confirmed')
    metadata.update(traceSha256=digest(run / 'client/camera.bin'), edgesSha256=digest(run / 'edges.json'))
    (run / 'trial.json').write_text(json.dumps(metadata, indent=2) + '\n')
    return run


def sha256(value):
    if not re.fullmatch('[0-9a-fA-F]{64}', value):
        raise argparse.ArgumentTypeError('Expected a SHA-256 digest')
    return value.lower()


if __name__ == '__main__':
    signal.signal(signal.SIGTERM, signal.default_int_handler)
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('version', choices=('1.9.3', '1.9.4'))
    parser.add_argument('--sha256', type=sha256, required=True, help='SHA-256 of the client JAR')
    parser.add_argument('--mrpack-sha256', type=sha256)
    parser.add_argument('--client-build', type=Path, default=ROOT / 'client/build')
    parser.add_argument('--cycles', type=int, choices=range(3, 13), default=3)
    parser.add_argument('--fps', type=int, choices=(120, 180, 240), default=120)
    folder = launch(parser.parse_args())
    from focus_measure import report
    (folder / 'focus.json').write_text(json.dumps(report(folder), indent=2) + '\n')
