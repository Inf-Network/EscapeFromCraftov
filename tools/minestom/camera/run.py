"""Offline 1.21.11 world-camera measurement using the repository's real GLFW driver."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import secrets
import shutil
import signal
import subprocess
import sys
import tempfile
import time
from types import SimpleNamespace
from unittest.mock import patch
import zipfile

from measure import EXPECTED, summary, trial

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
sys.path.insert(0, str(HERE.parent / 'proxy'))
import mixed
import inf_fixture

PORT, mixed.CONTROL = 27191, 27192
MC = '1.21.11'
LIB = ROOT / 'platform/minestom/build/install/craftov/lib'
JAVA = ['java', '-Djava.awt.headless=true']


def verify_jar(jar, version):
    if hashlib.sha256(jar.read_bytes()).hexdigest() != EXPECTED[version]:
        raise RuntimeError(f'Unexpected candidate SHA-256 for {version}')


def build(run, version, artifacts):
    # inf_fixture pins the loader and API and compares the packaged JAR. Use a private
    # snapshot so an ongoing client build cannot silently change the selected version.
    inputs = run / 'inputs'
    stem = f'inf-client-{MC}-{version}'
    client = inputs / 'client'
    for sub, ext in [('libs', '.jar'), ('distributions', '.mrpack')]:
        dest = client / 'build' / sub / (stem + ext)
        dest.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(artifacts / sub / dest.name, dest)
    jar = client / 'build/libs' / (stem + '.jar')
    verify_jar(jar, version)
    with zipfile.ZipFile(jar) as z:
        meta = json.loads(z.read('fabric.mod.json'))
        if meta['id'] != 'inf_client' or meta['version'] != version or meta['depends']['minecraft'] != MC:
            raise RuntimeError('Unexpected client metadata')
    (client / 'build.gradle').write_text(f"version = '{version}'\n")
    api, = (ROOT / 'build/clients/fabric').glob('fabric-api-*+1.21.11.jar')
    (inputs / 'build/clients/fabric').mkdir(parents=True)
    shutil.copyfile(api, inputs / 'build/clients/fabric' / api.name)
    fabric = mixed.GAME / 'libraries/net/fabricmc'
    loader = fabric / 'fabric-loader/0.20.1/fabric-loader-0.20.1.jar'
    if hashlib.sha256(loader.read_bytes()).hexdigest() != inf_fixture.PINNED['net.fabricmc:fabric-loader:0.20.1']:
        raise RuntimeError('Unexpected Fabric loader')
    with zipfile.ZipFile(loader) as z:
        extra = run / 'extras.jar'
        extra.write_bytes(z.read('META-INF/jars/mixinextras-fabric-0.5.5.jar'))
    mixin, = (fabric / 'sponge-mixin').glob('*/*.jar')
    javac = ['javac', '-J-Djava.awt.headless=true', '-J-Djava.io.tmpdir=' + str(run), '-proc:none']
    subprocess.run([*javac, '-cp', LIB / '*', '-d', run, HERE / 'CameraHost.java'], cwd=run, check=True)
    classes = run / 'classes'
    subprocess.run([*javac, '--release', '21', '-cp', f'{mixin}:{extra}', '-d', classes,
                    HERE / 'RenderTrace.java', HERE / 'Samples.java'], cwd=run, check=True)
    with zipfile.ZipFile(run / 'observer.jar', 'x') as z:
        z.writestr('fabric.mod.json', json.dumps(dict(schemaVersion=1, id='camera_observer', version='1.0.0',
                   environment='client', mixins=['camera.mixins.json'])))
        z.writestr('camera.mixins.json', json.dumps({'required': True, 'package': 'camera.probe',
                   'compatibilityLevel': 'JAVA_21', 'client': ['RenderTrace', 'AbilityTrace'],
                   'injectors': {'defaultRequire': 1}}))
        for file in classes.rglob('*.class'):
            z.write(file, file.relative_to(classes))
    return hashlib.sha256(jar.read_bytes()).hexdigest()


def launch(version, cycles, fps, artifacts):
    shots = mixed.load_shots()
    if not shots.MACOS or os.getenv('SHOTS_JOIN') or not (ROOT / '.git').is_file():
        raise RuntimeError('Use the independent macOS checkout without connection overrides')
    for port in (PORT, mixed.CONTROL):
        if shots.listener_pid(port) is not None:
            raise RuntimeError(f'Busy port {port}')
    game_jar = mixed.GAME / 'versions' / MC / f'{MC}.jar'
    if hashlib.sha1(game_jar.read_bytes()).hexdigest() != mixed.VERSIONS[MC]:
        raise RuntimeError('Unexpected game JAR')
    runs = HERE / '.runs'
    runs.mkdir(exist_ok=True)
    run = Path(tempfile.mkdtemp(prefix=f'camera-{version}-', dir=runs))
    print(run, flush=True)
    digest = build(run, version, artifacts)
    name = 'Cam' + secrets.token_hex(4)
    uid = shots.offline_uuid(name)
    profile = run / 'minestom-data/players' / (uid + '.json')
    profile.parent.mkdir(parents=True)
    profile.write_text(json.dumps(dict(name=name, uuid=uid, receivedStarter=True, tutorialDone=True, briefed=True)))
    shots.VERSION, shots.MC_DIR = MC, mixed.GAME
    shots.GAME_DIR, shots.AGENT_DIR, shots.OUT = run / 'client', run / 'agent', run / 'shots'
    shots.OPTIONS.update(enableVsync='false', maxFps=str(fps), fovEffectScale='1.0', bobView='false')
    wrapper = run / 'local-java'
    policy = (f'(version 1)(allow default)(deny network-outbound (remote ip "*:*"))'
              f'(allow network-outbound (remote ip "localhost:{PORT}"))'
              '(deny network-inbound (local ip "*:*"))(allow network-inbound (local ip "localhost:*"))')
    wrapper.write_text(f"#!/bin/sh\nexec /usr/bin/sandbox-exec -p '{policy}' /usr/bin/java \"$@\"\n")
    wrapper.chmod(0o700)
    cfg = SimpleNamespace(java=str(wrapper), name=name, size='1280x720', lang='zh_cn', port=PORT,
                          gui_scale=3, managed_group=True)
    log = run / 'server.log'
    state = {}
    with log.open('xb') as out:
        server = subprocess.Popen([*JAVA, '-cp', f'{run}:{LIB}/*', 'CameraHost', name, str(cycles)], cwd=run,
             stdin=subprocess.PIPE, stdout=out, stderr=subprocess.STDOUT,
             env=dict(PATH=os.environ['PATH'], HOME=str(run), TMPDIR=str(run), LANG='en_US.UTF-8',
                      CRAFTOV_PORT=str(PORT), CRAFTOV_AUTH='local', CRAFTOV_CONTENT=str(ROOT / 'build/world-content')))
    try:
        def waiting(text):
            trace = log.read_text(errors='replace')
            if server.poll() is not None or 'CAMERA failed' in trace or ' ERROR ' in trace:
                raise RuntimeError(f'Server error, see {log}')
            if state.get('child') and state['child'].poll() is not None:
                raise RuntimeError('Client exited early')
            return text in trace
        deadline = time.monotonic() + 35
        while not waiting(f'127.0.0.1:{PORT} maps='):
            if time.monotonic() > deadline:
                raise TimeoutError('local lobby')
            time.sleep(.1)
        if shots.listener_pid(PORT) != server.pid or shots.process_cwd(server.pid) != run:
            raise RuntimeError('Unexpected server listener')
        prepare = inf_fixture.prepare
        def instrument(shots, command):
            result = prepare(shots, command)
            verify_jar(shots.GAME_DIR / 'mods' / f'inf-client-{MC}-{version}.jar', version)
            shutil.copyfile(run / 'observer.jar', shots.GAME_DIR / 'mods/camera-observer.jar')
            return result
        with patch.object(inf_fixture, 'ROOT', run / 'inputs'), patch.object(inf_fixture, 'prepare', instrument), \
                patch.dict(os.environ, SHOTS_FOV='70'):
            mixed.launch_glfw(shots, cfg, state, fabric=True)
        session = shots.Session(cfg, None, state['agent'])
        client_log = shots.GAME_DIR / 'client-console.log'
        session.wait_until(lambda: 'Received craftov:state 0 -> LOBBY' in client_log.read_text(errors='replace'), 60, 'handshake')
        time.sleep(6)
        inf_fixture.verify_trace(client_log.read_text(errors='replace'), 'LOBBY')
        (run / 'ready').touch(exist_ok=False)
        session.wait_until(lambda: waiting(f'CAMERA done {cycles*2}'), cycles * 4 + 15, 'camera steps')
        time.sleep(.8)
        verify_jar(shots.GAME_DIR / 'mods' / f'inf-client-{MC}-{version}.jar', version)
        inf_fixture.verify_trace(client_log.read_text(errors='replace'), 'LOBBY')
        print('Sampled', digest, flush=True)
    finally:
        mixed.stop_child(state.get('child'))
        if server.poll() is None:
            try:
                server.stdin.write(b'stop\n')
                server.stdin.flush()
                server.wait(timeout=15)
            finally:
                mixed.stop_child(server)
    if server.returncode or any(shots.listener_pid(p) is not None for p in (PORT, mixed.CONTROL)):
        raise RuntimeError('Shutdown not confirmed')
    (run / 'trial.json').write_text(json.dumps(dict(version=version, sha256=digest, fps=fps, cycles=cycles,
        server=hashlib.sha256((LIB / 'minestom.jar').read_bytes()).hexdigest(),
        trace=hashlib.sha256((shots.GAME_DIR / 'camera.bin').read_bytes()).hexdigest()), indent=2))
    return run


if __name__ == '__main__':
    signal.signal(signal.SIGTERM, signal.default_int_handler)
    parser = argparse.ArgumentParser()
    parser.add_argument('version', choices=EXPECTED)
    parser.add_argument('--client-build', type=Path, default=ROOT / 'client/build',
                        help='Read-only build directory with libs/ and distributions/')
    parser.add_argument('--cycles', type=int, choices=range(2, 13), default=6)
    parser.add_argument('--fps', type=int, choices=[30, 60, 120], default=60)
    args = parser.parse_args()
    folder = launch(args.version, args.cycles, args.fps, args.client_build.resolve(strict=True))
    report = trial(folder)
    (folder / 'steps.json').write_text(json.dumps(report, indent=2) + '\n')
    summary([report])
