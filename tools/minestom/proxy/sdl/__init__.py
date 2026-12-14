"""macOS SDL driver for the local 26.3 and 26.4 vanilla client installations."""
import atexit
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import time
import zipfile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[3]
VERSIONS = ('26.3', '26.4')


def _classpath(mc, version):
    folder = mc / 'versions' / version
    spec = json.loads((folder / (version + '.json')).read_text())
    libraries = []
    for lib in spec['libraries']:
        allowed = 'rules' not in lib
        for rule in lib.get('rules', []):
            if rule.get('os', {}).get('name', 'osx') == 'osx':
                allowed = rule['action'] == 'allow'
        if allowed:
            libraries.append(mc / 'libraries' / lib['downloads']['artifact']['path'])
    libraries.append(folder / (version + '.jar'))
    for file in libraries:
        if not file.is_file():
            raise FileNotFoundError(file)
    return os.pathsep.join(map(str, libraries)), spec['assetIndex']['id']


def _build(work, cp, java, env):
    jdk = Path(java).resolve().parents[1]
    if not (jdk / 'include/jni.h').exists():
        jdk = Path(subprocess.check_output(['/usr/libexec/java_home', '-v', '25'], text=True).strip())
    subprocess.run(['clang', '-fobjc-arc', '-dynamiclib', '-framework', 'AppKit', '-I', jdk / 'include',
                    '-I', jdk / 'include/darwin', HERE / 'Background.m', '-o', work / 'background.dylib'],
                   env=env, cwd=work, check=True)
    classes = work / 'classes'
    subprocess.run([jdk / 'bin/javac', '-J-Djava.awt.headless=true', '-J-Djava.io.tmpdir=' + str(work),
                    '-proc:none', '-cp', cp, '-d', classes, HERE / 'Agent.java', HERE / 'Hooks.java'],
                   env=env, cwd=work, check=True)
    jar = work / 'driver.jar'
    with zipfile.ZipFile(jar, 'w') as out:
        out.writestr('META-INF/MANIFEST.MF', 'Manifest-Version: 1.0\nPremain-Class: craftovsdl.Agent\n\n')
        for file in classes.rglob('*.class'):
            out.write(file, file.relative_to(classes))
    return jar


def install(shots):
    """Install once after setting shots.VERSION, MC_DIR, GAME_DIR and OUT."""
    if not shots.MACOS or shots.VERSION not in VERSIONS:
        raise shots.Fail('SDL client support requires macOS and Minecraft 26.3 or 26.4')
    if getattr(shots, '_craftov_sdl', False):
        return

    children = {}

    def start(cfg, display, state=None):
        if state is None or display or os.getenv('SHOTS_JOIN') or shots.VERSION not in VERSIONS:
            raise shots.Fail('Use a local macOS Session with state and no display or join override')
        # The outer test process can remove pending input even if Python is killed.
        game = shots.GAME_DIR.resolve()
        game.mkdir(parents=True, exist_ok=True)
        work = Path(tempfile.mkdtemp(prefix='sdl-', dir=game))
        # Each version_client subprocess owns one launch. Keep diagnostics in GAME_DIR.
        atexit.register(shutil.rmtree, work, ignore_errors=True)
        env = dict(os.environ, TMPDIR=str(work), HOME=str(work), SDL_MAC_BACKGROUND_APP='1',
                   SDL_MOUSE_RELATIVE_MODE_WARP='0', SDL_AUDIO_DRIVER='dummy', ALSOFT_DRIVERS='null')
        cp, index = _classpath(shots.MC_DIR, shots.VERSION)
        jar = _build(work, cp, cfg.java, env)
        address = f'127.0.0.1:{int(cfg.port)}'
        shots.write_servers_dat(address)
        shots.write_options(cfg.lang, cfg.gui_scale)
        width, height = cfg.size.split('x')
        command = [cfg.java, '-XstartOnFirstThread', '-Djava.awt.headless=true', '-Dapple.awt.UIElement=true',
                   '-XX:StackShadowPages=32', '-Xms512M', '-Xmx3G', '--enable-native-access=ALL-UNNAMED',
                   '--add-exports', 'java.base/jdk.internal.misc=ALL-UNNAMED', f'-Djava.io.tmpdir={work}',
                   f'-Duser.home={work}', f'-Dorg.lwjgl.system.SharedLibraryExtractPath={work / "natives"}',
                   f'-javaagent:{jar}={work}', '-cp', cp, 'net.minecraft.client.main.Main', '--username', cfg.name,
                   '--version', shots.VERSION, '--gameDir', game, '--assetsDir', shots.MC_DIR / 'assets',
                   '--assetIndex', index, '--uuid', shots.offline_uuid(cfg.name), '--accessToken', '0',
                   '--versionType', 'release', '--width', width, '--height', height, '--quickPlayMultiplayer', address]
        log = game / 'client-console.log'
        with log.open('wb') as out:
            proc = subprocess.Popen(command, cwd=game, env=env, stdout=out, stderr=subprocess.STDOUT,
                                    stdin=subprocess.DEVNULL, start_new_session=not getattr(cfg, 'managed_group', False))
        if getattr(cfg, 'managed_group', False):
            state['child'] = proc
        state['agent'] = {'dir': str(work), 'pid': proc.pid}
        children[proc.pid] = proc
        shots.log('SDL hidden client', shots.VERSION, '->', address, 'log', log)
        return proc.pid

    class Link(shots.AgentLink):
        # The game owns a private 0700 directory. Use atomic files, never another TCP port.
        def __init__(self, agent, size):
            self.dir = Path(agent['dir'])
            self.pid = agent['pid']
            self.child = children[self.pid]
            self.batch = []
            self._wait_ready(size)

        def call(self, line):
            request, reply = self.dir / 'request', self.dir / 'reply'
            image = None
            if line.startswith('shot '):
                image = Path(line.split(' ', 2)[2])
                line = 'shot'
            tmp = self.dir / 'request.tmp'
            tmp.write_text(line, encoding='utf-8')
            tmp.replace(request)
            deadline = time.monotonic() + (120 if line == 'ping' else 30)
            while not reply.exists():
                if time.monotonic() >= deadline or self.child.poll() is not None:
                    raise shots.Fail(f'SDL client stopped responding to {line.partition(" ")[0]}, see {shots.GAME_DIR}/client-console.log')
                time.sleep(.05)
            answer = reply.read_text(encoding='utf-8')
            reply.unlink()
            if answer != 'ok' and not answer.startswith('ok '):
                if line.startswith('cmd '):
                    raise shots.Fail('SDL command failed')
                raise shots.Fail('SDL driver: ' + answer)
            if image:
                shutil.move(self.dir / 'frame.png', image)
            return answer[3:]

    class Session(shots.Session):
        def cmd(self, command):
            self.link.call('cmd ' + command.lstrip('/'))

        def clear_chat(self):
            self.link.call('clear')

        def screen(self):
            return self.link.call('screen')

    shots.AgentLink = Link
    shots.Session = Session
    shots.start_client = start
    shots._craftov_sdl = True
