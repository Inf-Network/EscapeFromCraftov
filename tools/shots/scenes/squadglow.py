"""Squadmates glow and the other squads' name tags never show (#216).

ShotMate (a puppet in the player's party) and ShotFoe (a puppet on its own, so another squad) land
with the player in one proving-ground raid. On a cleared stone patch the player looks south over a
three-high wall: ShotMate stands behind it, its outline glowing through the wall in the squad's
colour with its name tag over it; ShotFoe stands in the open to the left, with no name tag and no
glow. Shots: squad-glow (the mate behind the wall), squad-tags (the mate out in the open next to
the foe). Everyone leaves through the always-open extract, so the next run does not reconnect into the
raid. Needs tools/bot/node_modules.
"""

EXTRACT = '106.5 65 8.5'


def run(s):
    s.lobby()
    with s.puppet() as mate, s.puppet('ShotFoe') as foe:
        s.cmd(f'party invite {mate.name}')
        s.wait(1)
        mate.send('chat /party accept')
        s.wait(1.5)
        before = s.raids()
        s.cmd('cv queue proving NORMAL TRIO')
        foe.send(f'chat /cv queue proving NORMAL SOLO')
        s.wait_until(s.in_raid, 150, 'the proving ground raid to start')
        mine = s.raids() - before
        try:
            s.wait(5)  # the entry camera is over
            here = f'execute at {s.name} run'
            for kind in ('zombie', 'husk', 'drowned', 'bee'):
                s.rcon(f'{here} kill @e[type=minecraft:{kind},distance=..200]')
            s.rcon(f'{here} fill 37 64 83 54 64 100 minecraft:stone')
            s.rcon(f'{here} fill 37 65 83 54 70 100 minecraft:air')
            s.rcon(f'{here} fill 41 65 91 47 67 91 minecraft:stone_bricks')
            s.rcon(f'execute as {s.name} at @s run tp @s 45.5 65 85.5 0 0')
            mate.tp(44.5, 65, 94.5, 180)
            foe.tp(49.5, 65, 93.5, 180)
            s.wait(2)
            s.clear_chat()
            s.shot('squad-glow')
            mate.tp(52.5, 65, 93.5, 180)
            s.wait(1.5)
            s.clear_chat()
            s.shot('squad-tags')
        finally:
            for puppet in (mate, foe):
                s.rcon(f'execute as {puppet.name} at @s run tp @s {EXTRACT}')
            s.extract('proving', mine)
