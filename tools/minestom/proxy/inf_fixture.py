"""Launch only the cached Fabric runtime and freshly built INF client in a disposable game directory."""
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import sys
import tempfile
import zipfile

from mixed import ROOT, GAME

sys.path.insert(0, str(ROOT / 'client/tools'))
from fabric_agent import prepare as prepare_agent


# These two coordinates have no digest in the cached Fabric descriptor.
PINNED = {
    'net.fabricmc:intermediary:1.21.11': '886da9b21bf26b24a18960ec868612630821f161d7e8b23cd64bbaa51298cabc',
    'net.fabricmc:fabric-loader:0.20.1': 'd0c5a082e07410aaff9de7ab196aa6b4236002870f9ba3ad5c1260fcce5110ad',
}


def import_instance(game, jar, api, loader, version, first_digest=None):
    from inf_prepare import instance_files
    from inf_update import inspect_inf
    from offline_import import install

    # The importer only sees our own exact, deterministic archive. Never let a
    # custom pack choose output paths or trigger dependency downloads.
    jar_bytes, api_bytes = jar.read_bytes(), api.read_bytes()
    mod = inspect_inf(jar.name, jar_bytes)
    filename = f'INF-Network-{version}-local.mrpack'
    source = api.parent / filename
    expected = instance_files(mod, jar_bytes, api_bytes)[filename]
    if source.resolve() != source or source.stat().st_size != len(expected) or source.read_bytes() != expected:
        raise RuntimeError('Local import pack differs from the verified release')
    digest = hashlib.sha256(expected).hexdigest()
    if first_digest is not None and digest != first_digest:
        raise RuntimeError('Local import pack changed across connections')
    with tempfile.TemporaryDirectory(dir=game, prefix='import-') as folder:
        root = Path(folder)
        verified = root / 'source' / filename
        verified.parent.mkdir()
        verified.write_bytes(expected)
        imported = root / 'instance'
        originals = {'mods/' + jar.name: jar_bytes, 'mods/' + api.name: api_bytes}
        install(root, verified, imported, '1.21.11', loader, version, originals)
        (imported / 'mods').rename(game / 'mods')
    print('PASS imported INF package SHA-256', digest, flush=True)
    return digest


def prepare(shots, command):
    game = shots.GAME_DIR
    tools = ROOT / 'client'
    version = re.search(r"^version = '([^']+)'$", (tools / 'build.gradle').read_text(), re.M)[1]
    name = f'inf-client-1.21.11-{version}'
    jar = tools / 'build/libs' / (name + '.jar')
    with zipfile.ZipFile(tools / 'build/distributions' / (name + '.mrpack')) as archive:
        manifest = json.loads(archive.read('modrinth.index.json'))
        if archive.read('overrides/mods/' + jar.name) != jar.read_bytes():
            raise RuntimeError('Client differs from the built modpack')
    loader = manifest['dependencies']['fabric-loader']
    if manifest['dependencies']['minecraft'] != '1.21.11' or not re.fullmatch(r'\d+\.\d+\.\d+', loader):
        raise RuntimeError('Expected a Fabric build for 1.21.11')
    key = f'fabric-loader-{loader}-1.21.11'
    profile = json.loads((GAME / 'versions' / key / (key + '.json')).read_text())
    main = 'net.fabricmc.loader.impl.launch.knot.KnotClient'
    if profile['mainClass'] != main or profile['inheritsFrom'] != '1.21.11' or profile['id'] != key:
        raise RuntimeError('Expected the local Fabric client descriptor')
    libs = []
    names = [lib['name'] for lib in profile['libraries']]
    if any(names.count(coord) != 1 for coord in PINNED) or 'net.fabricmc:fabric-loader:' + loader not in PINNED:
        raise RuntimeError('Unexpected identity of the pinned Fabric runtime')
    for lib in profile['libraries']:
        if not re.fullmatch(r'[a-zA-Z0-9_.-]+:[a-zA-Z0-9_.-]+:[a-zA-Z0-9_.+-]+', lib['name']):
            raise RuntimeError('Unexpected Fabric library coordinate')
        group, artifact, rev = lib['name'].split(':')
        file = GAME / 'libraries' / group.replace('.', '/') / artifact / rev / f'{artifact}-{rev}.jar'
        if file.resolve() != file or not file.is_file():
            raise RuntimeError('Missing local Fabric library ' + artifact)
        expected = PINNED.get(lib['name'], lib.get('sha256'))
        if not expected or hashlib.sha256(file.read_bytes()).hexdigest() != expected:
            raise RuntimeError('Changed Fabric library ' + artifact)
        libs.append(str(file))
    dependency, = manifest['files']
    api = ROOT / 'build/clients/fabric' / Path(dependency['path']).name
    if api.resolve() != api or hashlib.sha512(api.read_bytes()).hexdigest() != dependency['hashes']['sha512']:
        raise RuntimeError('Fabric API does not match the built modpack')
    if getattr(shots, 'INF_IMPORT', False):
        shots.INF_DIGEST = import_instance(game, jar, api, loader, version, shots.INF_DIGEST)
    else:
        mods = game / 'mods'
        mods.mkdir()
        for source in (api, jar):
            shutil.copyfile(source, mods / source.name)
    prepare_agent(shots, game)
    trace = game / 'inf-probe.xml'
    trace.write_text('<Configuration><Appenders><Console name="Out"><PatternLayout '
                     'pattern="%d{HH:mm:ss.SSS} [%t/%level] %msg%n"/></Console></Appenders>'
                     '<Loggers><Logger name="net.infnetwork" level="debug"/>'
                     '<Root level="info"><AppenderRef ref="Out"/></Root></Loggers></Configuration>')
    cp = command.index('-cp') + 1
    command[cp] = os.pathsep.join([*libs, command[cp]])
    command[cp + 1] = main
    command.insert(1, f'-Dlog4j.configurationFile={trace}')
    print(f'INF {version} Fabric {loader} SHA-256 {hashlib.sha256(jar.read_bytes()).hexdigest()}', flush=True)
    return command


def verify(client, phase):
    client.check_owner()
    text = client.log.read_text(errors='replace')
    verify_trace(text, phase)
    if (client.shots.GAME_DIR / 'inf-event').exists():
        raise RuntimeError('Unexpected device enrollment on an ordinary server')
    print(f'PASS INF handshake, HUD, {phase}, no event registration', flush=True)


def verify_trace(text, phase):
    # Chat can contain arbitrary player input. Only the mod's own debug records count.
    trace = '\n'.join(re.findall(r'^\d{2}:\d{2}:\d{2}\.\d{3} \[Render thread/DEBUG\] (.*)$', text, re.M))
    states = re.findall(r'^Received craftov:state \d+ -> ([A-Z]+)$', trace, re.M)
    markers = trace.splitlines()
    if (markers.count('Replied to craftov:hello 1') != 1 or markers.count('Enabled INF HUD v1') != 1
            or not states or states[-1] != phase or trace.index('Replied to craftov:hello 1') > trace.index('Received craftov:state')):
        raise RuntimeError(f'Expected one INF handshake, HUD and state {phase}, observed {states}')
    if 'Sent craftov:proof' in text:
        raise RuntimeError('Unexpected device proof on an ordinary server')
