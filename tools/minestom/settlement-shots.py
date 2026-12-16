"""Drive local vanilla settlement, report history and lobby controls on macOS."""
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

from PIL import Image

sys.path.insert(0, str(Path(__file__).resolve().parent / 'proxy'))
import mixed
import sdl
from ui_proxy import proxy_command, sandbox

ROOT = mixed.ROOT
BUILD = ROOT / 'build'
INPUT = BUILD / 'proxy/input'
PACK = BUILD / 'minestom/pack/craftov.zip'
BACKEND, ORIGIN, mixed.CONTROL, PROXY = 26666, 26667, 26668, 26672
# Framebuffer, requested GUI scale (0 = auto), force Unicode, expected measured scale.
CASES = {'narrow': (1280, 960, 4, False, 4), 'normal': (1600, 900, 3, False, 3),
         'auto': (1280, 720, 0, False, 3), 'manual': (1280, 720, 4, False, 3),
         'unicode': (1280, 720, 0, True, 4),
         'retina': (3456, 1956, 8, False, 8), 'retina-half': (1728, 978, 4, False, 4)}


def seed(folder, uid, name, full, guide=False):
    reports = [dict(time=1767225600000 - i * 86400000, tier='常规 · 排位',
                    map=f'沿海运输中心第{i + 1}站·' + '风暴过后的临时停靠区和检票中心' * 2,
                    outcome='撤离成功 · 远洋码头西侧地下通道入口·暂时开放的撤离点', seconds=197,
                    kills=1, aiKills=3, xp=233, rankDelta=12, profit=12345678, levelReward=20000) for i in range(19)]
    # After settlement this is report #4, the first entry on page two.
    reports[2].update(map='沿海运输中心第3站' + '海上旅客码头' * 8,
                      outcome='撤离成功 · ' + '远洋码头西侧地下通道' * 7, seconds=1796)
    gear = ['pocket_watch', 'gold_bar', 'toolset', 'circuit', 'copper_coil', 'terminal', 'tape', 'battery', 'lighter']
    loadout = {str(i): dict(id=item, amount=1) for i, item in zip([3, 4, 5, 6, 7, 18, 19, 20, 21], gear)}
    loadout['36'] = dict(id='pack_1', amount=1)
    profile = dict(name=name, uuid=uid, level=6, money=75000, rankPoints=1000, receivedStarter=True,
                   briefed=True, tutorialDone=True, reports=reports, loadout=loadout,
                   secure=[dict(id='screws', amount=2)], stats={'raids': 19, 'extracts': 19})
    if guide:
        profile.update(tutorialDone=False, tutorialMask=1)
    if full:
        profile['xp'] = 7511  # One point below level seven.
    path = folder / 'minestom-data/players' / (uid + '.json')
    path.parent.mkdir(parents=True)
    path.write_text(json.dumps(profile, ensure_ascii=False))
    return path


def extraction_map(run):
    import yaml
    source = BUILD / 'world-content'
    content = run / 'content'
    (content / 'maps').mkdir(parents=True)
    data = yaml.safe_load((source / 'maps/proving.yml').read_text())
    for template in ('craftov_lobby', 'craftov_tpl_proving'):
        shutil.copytree(source / 'templates' / template, content / 'templates' / template)
    gate = next(row for row in data['extracts'] if row['type'] == 'ALWAYS')
    gate.update(name='远洋运输中心西侧临时开放的地下通道与检票站出口',
                x=13.5, y=65, z=94.25, radius=3, seconds=6, chance=1)
    data.update(name='海岸运输中心与检票站的临时改道区域', ai=[], bosses=[], extracts=[gate],
                spawns=[dict(group=1, x=13.5, y=65, z=95.5, yaw=180), dict(group=2, x=13.5, y=65, z=93, yaw=0)])
    (content / 'maps/proving.yml').write_text(yaml.safe_dump(data, allow_unicode=True))
    return content


def button_tops(frame, offset, unit, *, plain=False, narrow=False):
    # Sample both edges of a 20 px button outside its text. Plain lobby rows
    # share their left edge, which stays visible under the first-join toast.
    x = frame.width // 2 + (-128 if plain else offset + (26 if narrow else 37)) * unit
    edge = (0, 0, 0) if plain else (44, 51, 61)
    start = 32 * unit if plain else frame.height // 3
    ys = [y for y in range(start, frame.height - 19 * unit)
          if frame.getpixel((x, y)) == edge and frame.getpixel((x, y + 19 * unit)) == edge]
    return [y for i, y in enumerate(ys) if not i or y > ys[i - 1] + 1]


def measured_scale(frame, plain=False):
    # The exit button is fixed outside the scroll pane. Measure its 150 GUI pixels even
    # when clipping has hidden the action grid, independently of the requested scale.
    edge = (0, 0, 0) if plain else (44, 51, 61)
    for y in range(frame.height - 1, frame.height - 100, -1):
        center = frame.width // 2
        if frame.getpixel((center, y)) != edge:
            continue
        left = right = center
        while left and frame.getpixel((left - 1, y)) == edge:
            left -= 1
        while right < frame.width and frame.getpixel((right, y)) == edge:
            right += 1
        span = right - left
        if span >= 150 and span % 150 == 0:
            return span // 150
    raise RuntimeError('No full-width footer border')


def terminal_tiles(frame, unit):
    # Locate the 43 px deployment tile by its amber frame. Centering varies with the guide.
    # The task tiles begin eight text lines below it and are three lines minus a 2 px gap.
    def amber(dx, y):
        return frame.getpixel((frame.width // 2 + dx * unit, y)) == (242, 181, 68)

    deploy = next((y for y in range(33 * unit, 100 * unit)
                   if all(amber(x, y) and amber(x, y + 43 * unit - 1) for x in (-110, -65))), None)
    if deploy is None:
        raise RuntimeError('Missing deployment tile')
    top = deploy + 8 * 9 * unit
    bottom = top + 25 * unit - 1
    for x in (-134, -66, 3, 71):
        if not amber(x, top) or not amber(x, bottom):
            raise RuntimeError(f'Clipped task tile at offset {x}, expected edges {top}..{bottom}')
    return deploy, top


def verify_actions(frame, unit, full):
    rows = [button_tops(frame, dx, unit) for dx in (-94, 0, 94)]
    if any(not row for row in rows) or len({row[0] for row in rows}) != 1:
        raise RuntimeError(f'Missing or clipped settlement actions {rows}')
    if full and (any(len(row) < 2 for row in rows) or len({row[1] for row in rows}) != 1):
        raise RuntimeError(f'Missing or clipped settlement detail buttons {rows}')
    print('Settlement button rows', [(y, y + 20 * unit - 1) for y in rows[-1]], flush=True)


def exercise(shots, run, case, version, account, cfg, state, peer):
    full = peer is not None
    width, height, requested, unicode_font, unit = CASES[case]
    shots.GAME_DIR, shots.AGENT_DIR, shots.OUT = run / 'client', run / 'agent', run / 'shots'
    wrapper = Path(cfg.java)
    wrapper.write_text(f'''#!/bin/sh
exec /usr/bin/sandbox-exec -p '{sandbox(cfg.port, ORIGIN)}' /usr/bin/java "$@"
''')
    wrapper.chmod(0o700)
    if version in sdl.VERSIONS:
        sdl.install(shots)
        shots.start_client(cfg, None, state)
    else:
        mixed.launch_glfw(shots, cfg, state)
    session = shots.Session(cfg, None, state['agent'])
    log = shots.GAME_DIR / 'client-console.log'

    def connected():
        text = log.read_text(errors='replace')
        if state['child'].poll() is not None or any(t in text for t in ('Disconnected from server',
                'Client disconnected with reason:', 'Failed to load server resource pack')):
            raise RuntimeError(f'Lost client, see {log}')
        return text

    def capture(tag, title):
        # A newly opened dialog can recenter the pointer and cover a corner with its tooltip.
        if cfg.terminal:
            time.sleep(.35)
        session.park_mouse()
        time.sleep(.7)
        if not loaded():
            raise RuntimeError('Resource pack status changed')
        if version in sdl.VERSIONS:
            screen = session.screen()
            if (title is None and screen != 'none') or (title is not None and title not in screen):
                raise RuntimeError(f'Expected {title}, got {screen}')
        path = session.shot(tag)
        with Image.open(path) as frame:
            if frame.size != (width, height):
                raise RuntimeError(f'Wrong size {frame.size}')
            return frame.convert('RGB')

    def heading(frame):
        # The GLFW agent has no screen introspection. Match only gold title pixels, ignoring
        # the world behind the dialog. Page numbers are part of the title.
        strip = frame.crop((width // 2 - 110 * unit, 9 * unit, width // 2 + 110 * unit, 25 * unit))
        # Vanilla 1.21.11 without the pack shades the gold title slightly darker.
        return {i for i, rgb in enumerate(strip.getdata()) if rgb in ((255, 170, 0), (252, 168, 0))}

    def escape(tag, title, expected):
        session.key('Escape')
        returned = capture('esc-' + tag, title)
        pixels = heading(returned)
        if not pixels or pixels != heading(expected):
            raise RuntimeError(f'Escape from {tag} did not restore {title}')
        return returned

    def tap(frame, offset, row, *, plain=False):
        x = width // 2 + offset * unit
        tops = button_tops(frame, offset, unit, plain=plain)
        if len(tops) <= row:
            raise RuntimeError(f'Button row {row} missing at {x}, found {tops} in {shots.OUT}')
        if plain:
            print('Plain grid rows', tops, 'click', x, tops[row] + 10 * unit, flush=True)
        click(x, tops[row] + 10 * unit)

    def loaded():
        text = connected()
        if cfg.plain:
            return '独立测试档案' in text and 'server/00000000/' not in text
        reload = text.rsplit('Reloading ResourceManager:', 1)[-1]
        return 'server/00000000/' in reload and 'blocks.png-atlas' in reload

    def click(x, y):
        session.mouse_to(x, y)
        time.sleep(.25)
        session.xdo('click', '1')

    def shortcut(frame, index):
        if measured_scale(frame, cfg.plain) != unit:
            raise RuntimeError('Unexpected GUI scale')
        if cfg.plain:
            # The plain lobby has four columns, with these four controls on row three.
            tap(frame, index * 68 - 102, 2, plain=True)
        else:
            # Sample the gold labels above the panel, independent of the vertical centering.
            x = width // 2 + (-90, -34, 26, 86)[index] * unit
            ys = [y for y in range(33 * unit, 90 * unit) if any(
                frame.getpixel((xx, y)) == (255, 170, 0) for xx in range(x - 12 * unit, x + 12 * unit, 2))]
            if not ys:
                raise RuntimeError(f'Missing top shortcut {index}')
            click(x, ys[0] + 4 * unit)

    def check_right_column(home):
        # Click the actual rightmost tiles near their far edges. Compare each result
        # to the same destination opened directly, so any other window fails the test.
        start, task = terminal_tiles(home, unit)
        edge = width // 2 + 134 * unit
        left = width // 2 - 137 * unit
        gold = (242, 181, 68)
        # Test both outer corners on each side before sampling the rightmost hit boxes.
        for label, x, y, tile_height in [('开始行动', left, start, 43), ('每日任务', left, task, 25),
                                          ('商人', edge - 1, start, 25), ('收藏室', edge - 1, task, 25)]:
            for row in (y, y + tile_height * unit - 1):
                if home.getpixel((x, row)) != gold:
                    raise RuntimeError(f'{label} border clipped at {x}, {row}')
        print('Terminal bounds', left, edge - 1, 'margins', left, width - edge, 'scale', unit, flush=True)
        for tag, title, cmd, y in [('trader', '商人', 'trader', start), ('collection', '收藏室', 'collection', task)]:
            # Pick an interior pixel near the lower right; the panel gaps are deliberately inert.
            click(edge - 3 * unit, y + 22 * unit)
            reached = capture('edge-' + tag, title)
            if heading(reached) == heading(home):
                raise RuntimeError(f'{title} did not open from its right edge')
            session.key('Escape')
            time.sleep(.45)
            if tag == 'collection':
                # Collection returns to its parent via Escape.
                session.key('Escape')
                time.sleep(.45)
            session.cmd('cv ' + cmd)
            direct = capture('direct-' + tag, title)
            if tag == 'trader':
                box = (width // 2 - 84 * unit, height // 2 - 56 * unit,
                       width // 2 + 84 * unit, height // 2 - 6 * unit)
                if reached.crop(box).tobytes() != direct.crop(box).tobytes():
                    raise RuntimeError('Right edge did not match the direct trader inventory')
            elif not heading(direct) or heading(reached) != heading(direct):
                raise RuntimeError('Right edge did not match the direct collection page')
            session.key('Escape')
            time.sleep(.5)
            if tag == 'collection':
                session.key('Escape')
                time.sleep(.5)
            session.cmd('cv')
            back = capture('edge-return-' + tag, '战术终端')
            if heading(back) != heading(home) or terminal_tiles(back, unit) != (start, task):
                raise RuntimeError(f'Terminal moved after {title}')
            print('PASS right edge', tag, edge - 3 * unit, y + 22 * unit, flush=True)
        return back

    def check_task_row(home):
        _, top = terminal_tiles(home, unit)
        print('Task row pixels', top, top + 25 * unit - 1, flush=True)
        visited = [heading(home)]
        for dx, tag, title in [(-105, 'tasks', '每日任务'), (-36, 'pass', '赛季通行证'),
                               (33, 'rank', '排位战绩'), (102, 'collection', '收藏室')]:
            # Exercise the lower hit row that used to be partly outside the viewport.
            click(width // 2 + dx * unit, top + 23 * unit)
            target = heading(capture(tag, title))
            if not target or target in visited:
                raise RuntimeError(f'Expected a distinct {title} page')
            visited.append(target)
            click(width // 2, height - 16 * unit)
            home = capture('return-' + tag, '战术终端')
            if heading(home) != visited[0] or terminal_tiles(home, unit)[1] != top:
                raise RuntimeError(f'{title} footer did not restore the terminal')
        return home

    def bottom_shortcut(home, index, tag):
        # The two outer columns extend beyond the fixed 150 px footer.
        offsets = (-102, -34, 34, 102)
        if not button_tops(home, offsets[-1], unit, narrow=True):
            session.mouse_to(width // 2, height // 2)
            session.xdo('click', '--repeat', '10', '5')
            home = capture('terminal-bottom-' + tag, '战术终端')
        rows = [button_tops(home, dx, unit, narrow=True) for dx in offsets]
        if not all(rows) or len({row[0] for row in rows}) != 1:
            raise RuntimeError(f'Missing terminal buttons {rows}')
        click(width // 2 + offsets[index] * unit, rows[index][0] + 10 * unit)

    def compact_return(home, source):
        # A three-row chest is 176 x 168. Right-click only the layout slot (25).
        compact = capture('compact-' + source, '战术终端')
        left = ((width + unit - 1) // unit - 176) // 2
        top = ((height + unit - 1) // unit - 168) // 2
        border = (0, 0, 0) if cfg.plain else (7, 9, 12)
        for y in (top + 5, top + 160):
            if not any(compact.getpixel((x, y * unit)) == border for x in range(left * unit - unit, left * unit + unit)):
                raise RuntimeError(f'Missing compact chest edge at {left}, {y}')
        session.mouse_to((left + 16 + 7 * 18) * unit, (top + 26 + 2 * 18) * unit)
        time.sleep(.25)
        session.xdo('click', '3')
        restored = capture('dialog-' + source, '战术终端')
        if not heading(home) or heading(restored) != heading(home):
            raise RuntimeError('Layout slot did not restore the terminal dialog')
        if not cfg.plain and terminal_tiles(restored, unit) != terminal_tiles(home, unit):
            raise RuntimeError('Layout switch moved the task row')
        print('PASS compact round trip', source, width, height, unit, flush=True)
        return restored

    session.wait_until(loaded, 65, 'pack')
    time.sleep(4)
    session.clear_chat()
    if cfg.terminal:
        session.cmd('cv')
        time.sleep(9 if cfg.plain else 5)  # Do not compare a title covered by the first-join toast.
        home = capture('terminal', '战术终端')
        if cfg.terminal == 'packed' and case in ('retina', 'retina-half', 'unicode'):
            home = check_right_column(home)
        shortcut(home, 1)
        reports = capture('reports', '个人战报 · 1/7')
        if not heading(reports) or heading(reports) == heading(home):
            raise RuntimeError('Report shortcut did not change the page')
        click(width // 2, height - 16 * unit)
        returned = capture('report-return', '战术终端')
        if heading(returned) != heading(home):
            raise RuntimeError('Report footer did not restore the terminal')
        if cfg.terminal == 'packed':
            if terminal_tiles(home, unit) != terminal_tiles(returned, unit):
                raise RuntimeError('Report return moved the task row')
            returned = check_task_row(returned)
            bottom_shortcut(returned, 1, 'reports')
            if heading(capture('bottom-reports', '个人战报 · 1/7')) != heading(reports):
                raise RuntimeError('Bottom and top report shortcuts opened different pages')
            click(width // 2, height - 16 * unit)
            returned = capture('bottom-return', '战术终端')
            if heading(returned) != heading(home):
                raise RuntimeError('Bottom report shortcut did not return to the terminal')
        for index, tag, title in [(0, 'mail', '系统邮件'), (2, 'mailbox', '暂存箱')]:
            shortcut(returned, index)
            inventory = capture(tag, title)
            if heading(inventory) == heading(home):
                raise RuntimeError(f'{tag} did not open')
            session.key('Escape')
            time.sleep(.5)
            session.cmd('cv')
            returned = capture('after-' + tag, '战术终端')
            if cfg.terminal == 'packed':
                bottom_shortcut(returned, index, tag)
                lower = capture('bottom-' + tag, title)
                # Compare visible slots even when the chest title is outside the viewport.
                box = (width // 2 - 86 * unit, height // 2 - 60 * unit,
                       width // 2 + 86 * unit, height // 2)
                if inventory.crop(box).tobytes() != lower.crop(box).tobytes():
                    raise RuntimeError(f'Bottom and top shortcuts disagree for {tag}')
                session.key('Escape')
                time.sleep(.5)
                session.cmd('cv')
                returned = capture('after-bottom-' + tag, '战术终端')
        if cfg.plain:
            tap(returned, -102, 0, plain=True)
        elif cfg.guide and case == 'normal':
            click(500, 220)  # The existing two-version deployment regression.
        else:
            deploy_top, _ = terminal_tiles(returned, unit)
            click(width // 2 - 84 * unit, deploy_top + 21 * unit)
        deploy = capture('deploy', '部署行动')
        if not heading(deploy) or heading(deploy) == heading(home):
            raise RuntimeError('Deployment tile did not open')
        session.key('Escape')
        returned = capture('deploy-return', '战术终端')
        if heading(returned) != heading(home):
            raise RuntimeError('Escape from deployment did not restore the terminal')
        shortcut(returned, 3)
        restored = compact_return(returned, 'shortcut')
        if cfg.terminal == 'packed':
            bottom_shortcut(restored, 3, 'compact')
            compact_return(restored, 'bottom')
        return
    if full:
        if peer.poll() is not None:
            raise RuntimeError(f'Peer exited early, see {run / "peer.log"}')
        session.wait_until(lambda: 'ready' in (run / 'peer.log').read_text(), 10, 'second player')
        peer.stdin.write(b'join\n')
        peer.stdin.flush()
    session.cmd('cv queue proving NORMAL ranked' if full else 'cv queue proving NORMAL')
    session.wait_until(lambda: '行动 #' in connected(), 25, 'raid')
    if not full:
        time.sleep(3)
        session.cmd('cv leave confirm')
    session.wait_until(lambda: '行动结算' in connected(), 15, 'settlement')
    time.sleep(1.5)
    saved = json.loads(account.read_text())
    if (saved.get('activeRaid') or saved.get('deployment') or len(saved['reports']) != 20 or saved['stats']['raids'] != 20):
        raise RuntimeError('Expected one settled raid')
    report = saved['reports'][0]
    if full:
        if ('撤离成功' not in report['outcome'] or saved['stats']['extracts'] != 20 or saved['level'] != 7
                or report.get('levelReward') != 35000 or 'pocket_watch' not in saved.get('collected', [])
                or 'contact' not in (run / 'peer.log').read_text()):
            raise RuntimeError(f'Expected a new collectible, contact and a level reward, got {report}')
    elif '放弃' not in report['outcome'] or report['lostValue'] != 160990 or saved['stats']['deaths'] != 1:
        raise RuntimeError('Expected one loss')
    summary = capture('settlement', '行动结算')
    measured = measured_scale(summary)
    print(f'GUI {requested}, forceUnicodeFont={unicode_font}, measured {measured}x, '
          f'logical {-(-width // measured)}x{-(-height // measured)}', flush=True)
    if measured != unit:
        raise RuntimeError(f'Expected {unit}x, got {measured}x')
    verify_actions(summary, unit, full)
    if full:
        for dx, tag, title in [(0, 'collectibles', '新收藏品'), (94, 'injuries', '受伤记录')]:
            tap(summary, dx, 1)
            if heading(capture(tag, title)) == heading(summary):
                raise RuntimeError(f'Failed to open {title}')
            summary = escape(tag, '行动结算', summary)
            verify_actions(summary, unit, full)
        tap(summary, -94, 1)
    else:
        tap(summary, 0, 1)
    tap(capture('items', '物资明细 · 1/2'), 0, 0)
    last = capture('items-last', '物资明细 · 2/2')
    if full:
        summary = escape('items', '行动结算', summary)
    else:
        tap(last, 0, 1)
        summary = capture('returned', '行动结算')
    if cfg.esc_lobby:
        session.key('Escape')
        lobby = capture('esc-lobby', None)
        if button_tops(lobby, 0, unit) or heading(lobby) == heading(summary):
            raise RuntimeError('Settlement still visible after Escape')
        start = len(connected())
        session.cmd('cv status')
        session.wait_until(lambda: '[CHAT] 大厅' in connected()[start:], 5, 'lobby after Escape')
    else:
        tap(summary, 0, 0)
        first = capture('list', '个人战报 · 1/7')
        tap(first, -47, 1)
        second = capture('next', '个人战报 · 2/7')
        tap(second, -94, 0)
        detail = capture('detail', '战报 #4')
        tap(detail, 47, 0)
        older = capture('older', '战报 #5')
        tap(older, -47, 0)
        restored = capture('newer', '战报 #4')
        if not heading(detail) or heading(detail) == heading(older) or heading(restored) != heading(detail):
            raise RuntimeError('Report detail navigation did not restore #4')
        if full:
            if heading(first) == heading(second) or heading(second) == heading(detail):
                raise RuntimeError('Expected different report pages before Escape')
            back = escape('detail', '个人战报 · 2/7', second)
        else:
            tap(detail, 0, 1)
            back = capture('back', '个人战报 · 2/7')
        tap(back, -94, 1)
        previous = capture('previous', '个人战报 · 1/7')
        if full:
            session.key('Escape')
        else:
            tap(previous, 0, 2)
        home = capture('home', '战术终端')
        if heading(home) == heading(previous):
            raise RuntimeError('Report list did not close')
        shortcut(home, 1)
        reopened = capture('terminal-reports', '个人战报 · 1/7')
        if heading(reopened) != heading(first):
            raise RuntimeError('Terminal did not open the first report page')
        tap(reopened, 0, 2)
        if heading(capture('terminal-return', '战术终端')) != heading(home):
            raise RuntimeError('Footer did not return to terminal')
    if json.loads(account.read_text()) != saved or connected().count('行动结算 · ' + report['map']) != 1:
        raise RuntimeError('Repeated settlement or profile mutation')


def run_case(case, version, full, esc_lobby, terminal=None):
    shots = mixed.load_shots()
    shots.VERSION, shots.MC_DIR = version, mixed.GAME
    jar = mixed.GAME / 'versions' / version / f'{version}.jar'
    if hashlib.sha1(jar.read_bytes()).hexdigest() != mixed.VERSIONS[version]:
        raise ValueError(f'Expected cached vanilla {version}')
    if any(shots.listener_pid(port) for port in (BACKEND, ORIGIN, PROXY, mixed.CONTROL)):
        raise RuntimeError('Test port occupied')
    run = Path(tempfile.mkdtemp(prefix=f'result-{version}-{case}-', dir=BUILD))
    print('Run directory', run, flush=True)
    services, state = [], {}

    def start(folder, ports, command, done, **settings):
        env = dict(PATH=os.environ['PATH'], HOME=str(folder), LANG='en_US.UTF-8', TMPDIR=str(folder), **settings)
        log = folder / 'server.log'
        with log.open('xb') as output:
            proc = subprocess.Popen(['/usr/bin/sandbox-exec', '-p', sandbox(BACKEND), '/usr/bin/java',
                    '-Djava.awt.headless=true', '-Djava.net.preferIPv4Stack=true', *command], cwd=folder, env=env,
                    stdin=subprocess.PIPE, stdout=output, stderr=subprocess.STDOUT)
        services.append((proc, done))
        deadline = time.monotonic() + 45
        while 'Done (' not in log.read_text(errors='replace'):
            if proc.poll() is not None or time.monotonic() > deadline:
                raise RuntimeError(f'Startup failed, see {log}')
            time.sleep(.2)
        if shots.process_cwd(proc.pid) != folder or any(shots.listener_pid(port) != proc.pid for port in ports):
            raise RuntimeError('Unexpected local process')

    name = 'Gui' + secrets.token_hex(5)
    guide = terminal == 'guide'
    account = seed(run / 'game', shots.offline_uuid(name), name, full, guide)
    content = extraction_map(run) if full else BUILD / 'world-content'
    width, height, scale, unicode_font, _ = CASES[case]
    shots.OPTIONS['forceUnicodeFont'] = str(unicode_font).lower()
    cfg = SimpleNamespace(port=PROXY if version in sdl.VERSIONS else BACKEND, java=str(run / 'local-java'),
                          size=f'{width}x{height}', lang='zh_cn', gui_scale=scale, name=name, managed_group=True, esc_lobby=esc_lobby,
                          terminal=terminal, plain=terminal == 'plain', guide=guide)
    try:
        lib = ROOT / 'platform/minestom/build/install/craftov/lib'
        pack = {} if cfg.plain else dict(CRAFTOV_PACK_FILE=str(PACK), CRAFTOV_PACK_PORT=str(ORIGIN))
        start(run / 'game', [BACKEND] if cfg.plain else [BACKEND, ORIGIN], ['-cp', str(lib / '*'), 'net.infnetwork.snowball.craftov.minestom.Server'],
              b'stop\n', CRAFTOV_AUTH='local', CRAFTOV_PORT=str(BACKEND), CRAFTOV_CONTENT=str(content),
              CRAFTOV_WAIT_SECONDS='4' if full else '2', **pack)
        peer = None
        if full:
            with (run / 'peer.log').open('xb') as log:
                peer = subprocess.Popen(['node', Path(__file__).with_name('settlement-peer.js').resolve(),
                                         str(services[0][0].pid), name], cwd=run, stdin=subprocess.PIPE,
                                        stdout=log, stderr=subprocess.STDOUT)
            services.append((peer, None))
        if version in sdl.VERSIONS:
            start(run / 'proxy', [PROXY], proxy_command(run / 'proxy', INPUT, BACKEND, PROXY), b'shutdown\n')
        exercise(shots, run, case, version, account, cfg, state, peer)
    finally:
        signal.pthread_sigmask(signal.SIG_BLOCK, {signal.SIGTERM, signal.SIGINT})
        if state.get('child') is not None:
            services.append((state['child'], None))
        for proc, done in reversed(services):
            try:
                if done and proc.poll() is None:
                    proc.communicate(done, timeout=25)
            except subprocess.TimeoutExpired:
                pass
            finally:
                mixed.stop_child(proc)
    loaded = (run / 'game/server.log').read_text().count('status=SUCCESSFULLY_LOADED')
    if any(proc.returncode for proc, done in services if done) or loaded != int(not cfg.plain):
        raise RuntimeError('Unexpected pack acknowledgement or server exit')
    print('PASS', version, case, run / 'shots')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('case', choices=CASES)
    parser.add_argument('version', choices=mixed.VERSIONS)
    parser.add_argument('--full', action='store_true', help='Extract with all six buttons and use Escape to go back')
    parser.add_argument('--esc-lobby', action='store_true', help='Close the summary with Escape instead of opening reports')
    parser.add_argument('--terminal', choices=('packed', 'plain', 'guide'), help='Exercise lobby shortcuts directly')
    args = parser.parse_args()
    if args.terminal and (args.full or args.esc_lobby):
        parser.error('Choose terminal or settlement checks separately')
    if sys.platform != 'darwin' or os.getenv('SHOTS_JOIN') or not (ROOT / '.git').is_file():
        raise SystemExit('Use a linked macOS worktree without SHOTS_JOIN')
    signal.signal(signal.SIGTERM, signal.default_int_handler)
    run_case(args.case, args.version, args.full, args.esc_lobby, args.terminal)
