#!/usr/bin/env python3
"""Drive an isolated Fabric instance against the local #271 fixtures on macOS, without starting a server."""
import argparse
import json
import os
from pathlib import Path
import re
import shutil
import signal
import sys
import time
from types import SimpleNamespace
import zipfile

import minecraft_launcher_lib as launcher

CLIENT = Path(__file__).resolve().parents[1]
ROOT = CLIENT.parent
RUN = ROOT / 'build/event-client'
sys.path.insert(0, str(ROOT / 'tools/shots'))
import shots


def fabric_agent():
    # Fabric loads GLFW in Knot. Install the transformer in premain but start the screenshot
    # socket alongside Hooks in Knot, so the two halves share their frame and input queues.
    target = RUN / 'bridge'
    target.mkdir(exist_ok=True)
    for src in shots.AGENT_SRC.glob('*.java'):
        body = src.read_text()
        if src.name == 'Agent.java':
            body = body.replace('inst.addTransformer(new Patcher());', '').replace(
                'Properties config = new Properties();', '''if (inst != null) {
            System.setProperty("inf.shots", arg);
            inst.addTransformer(new Patcher());
            return;
        }
        Properties config = new Properties();''')
        elif src.name == 'Hooks.java':
            body = body.replace('public final class Hooks {', '''public final class Hooks {
        static {
            try { Agent.premain(System.getProperty("inf.shots"), null); }
            catch (java.io.IOException e) { throw new IllegalStateException(e); }
        }''')
        (target / src.name).write_text(body)
    shots.AGENT_SRC = target
    shots.AGENT_DIR = RUN / 'fabric-agent'
    build = shots.build_agent

    def bridge(cfg):
        agent = build(cfg)
        mod = shots.GAME_DIR / 'mods/shots-bridge.jar'
        shutil.copyfile(agent, mod)
        with zipfile.ZipFile(mod, 'a') as jar:
            jar.writestr('fabric.mod.json', json.dumps(dict(schemaVersion=1, id='shots_bridge',
                                                         version='1.0.0', environment='client')))
        return agent

    shots.build_agent = bridge


def install(mode):
    shots.CACHE = RUN
    shots.MC_DIR = RUN / 'mc'
    shots.OUT = RUN / 'shots'
    shots.GAME_DIR = RUN / ('guest' if mode == 'guest' else 'enrolled')
    shots.GAME_DIR.mkdir(parents=True, exist_ok=True)
    keys = shots.GAME_DIR / 'inf-event'
    if mode == 'guest' and keys.exists():
        raise RuntimeError('Expected a fresh guest instance')
    # Previous builds may share the output directory. Never silently test an older release.
    version = re.search(r"^version = '([^']+)'$", (CLIENT / 'build.gradle').read_text(), re.M)[1]
    minecraft = re.search(r'^minecraft_version=(\S+)$', (CLIENT / 'gradle.properties').read_text(), re.M)[1]
    pack = CLIENT / 'build/distributions' / f'inf-client-{minecraft}-{version}.mrpack'
    if not pack.is_file():
        raise RuntimeError(f'先执行 ./gradlew -p client build 生成 {pack.name}')
    with zipfile.ZipFile(pack) as archive:
        deps = json.loads(archive.read('modrinth.index.json'))['dependencies']
    version = launcher.mod_loader.get_mod_loader('fabric').get_installed_version(
        deps['minecraft'], deps['fabric-loader'])
    launcher.install.install_jvm_runtime = lambda *args, **kwargs: None
    ready = (shots.MC_DIR / 'versions' / version / f'{version}.jar').exists()
    launcher.mrpack.install_mrpack(pack, shots.MC_DIR, shots.GAME_DIR,
                                  mrpack_install_options={'skipDependenciesInstall': ready})
    shots.VERSION = version
    shots.install_client = lambda: launcher
    fabric_agent()
    # Capture the order of proof and HUD negotiation, not just the final success message.
    log = shots.GAME_DIR / 'inf-check.xml'
    log.write_text('<Configuration><Appenders><Console name="Out"><PatternLayout '
                   'pattern="%d{HH:mm:ss.SSS} [%t/%level] %msg%n"/></Console></Appenders>'
                   '<Loggers><Logger name="net.infnetwork" level="debug"/>'
                   '<Root level="info"><AppenderRef ref="Out"/></Root></Loggers></Configuration>')
    start = shots.start_agent_client

    def with_trace(cfg, command):
        command = [arg for arg in command if not arg.startswith('-Dlog4j.configurationFile=')]
        command.insert(1, f'-Dlog4j.configurationFile={log}')
        return start(cfg, command)

    shots.start_agent_client = with_trace


def check(session, mode):
    console = shots.GAME_DIR / 'client-console.log'

    def wait_for(message):
        session.wait_until(lambda: message in console.read_text(errors='replace'), 60, message)

    if mode == 'guest':
        wait_for('验证超时')
        time.sleep(0.7)
        session.shot('guest-refused')
        if (shots.GAME_DIR / 'inf-event').exists():
            raise RuntimeError('A challenge created a registration')
        return
    if mode == 'verify':
        wait_for('比赛设备验证通过')
        wait_for('Received craftov:state 0 -> LOBBY')
        text = console.read_text(errors='replace')
        order = ['Sent craftov:proof (64 bytes)', '比赛设备验证通过', 'Replied to craftov:hello 1',
                 'Received craftov:state 0 -> LOBBY']
        positions = [text.index(message) for message in order]
        if positions != sorted(positions) or text.count('Sent craftov:proof') != 1:
            raise RuntimeError('Expected one proof before HUD negotiation')
    wait_for('server/00000000/')
    session.wait_until(lambda: 'blocks.png-atlas' in console.read_text(errors='replace').rsplit(
        'Reloading ResourceManager:', 1)[-1], 60, 'server resource pack')
    # Atlas uploads precede the end of the loading overlay. Do not send gameplay input during its fade.
    time.sleep(5)
    # A fresh copy opens the new player guide after its first pack load.
    session.key('Escape')
    time.sleep(.5)
    if mode == 'register':
        session.clear_chat()
        session.cmd('inf register')
        wait_for('本机已登记 127.0.0.1:26186')
        time.sleep(0.6)
        session.shot('registration')
        # Read the public export printed by the actual command. Never open the private file.
        row = re.search(r'\[CHAT\] ([0-9a-f-]{36} [A-Za-z0-9+/=]+)$', console.read_text(), re.M)
        if row is None:
            raise RuntimeError('Missing public roster row')
        roster = RUN / 'roster'
        if roster.exists() and roster.read_text().strip() != row[1]:
            raise RuntimeError('Different roster already exists, refusing to overwrite it')
        roster.write_text(row[1] + '\n')
    else:
        session.shot('verified-chat')
    session.cmd('cv stash')
    time.sleep(1.5)
    session.park_mouse()
    session.shot('gold-stash-event' if mode == 'verify' else 'gold-stash')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('mode', choices=('register', 'verify', 'guest'))
    mode = parser.parse_args().mode
    if not shots.MACOS or os.environ.get('SHOTS_JOIN'):
        parser.error('Requires macOS and a direct loopback connection without SHOTS_JOIN')
    os.umask(0o077)
    install(mode)
    cfg = SimpleNamespace(port=26186, java=shutil.which('java'), size='1600x900', lang='zh_cn',
                          gui_scale=3, name='Event271Test')
    state = {}
    pid = shots.start_client(cfg, None, state)
    try:
        check(shots.Session(cfg, None, state['agent']), mode)
    finally:
        if shots.pid_alive(pid):
            os.kill(pid, signal.SIGTERM)


if __name__ == '__main__':
    main()
