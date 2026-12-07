"""The tactical light's cone on the holder's own screen (#201), with Improved Transparency on (the
cone is drawn by a pass of that option's post chain; run with SHOTS_TRANSPARENCY=1). The player
stands in a dark stone box built high over the lobby: torch-off, torch-steady, then torch-strobe-a /
-b half a strobe period (4 ticks) apart."""


def run(s):
    s.lobby()
    s.rcon(f'clear {s.name}')
    s.rcon(f'cv give {s.name} m4c 1 att_taclight')
    s.wait(1)
    s.hold('m4c')
    s.rcon(f'execute as {s.name} at @s run fill ~-8 ~40 ~-3 ~8 ~48 ~30 minecraft:stone hollow')
    s.rcon(f'execute as {s.name} at @s run tp @s ~ ~41 ~ 0 12')
    s.clear_chat()
    s.wait(2)
    s.shot('torch-off')
    print(s.rcon(f'cv light {s.name}'))
    s.wait(1.5)
    s.shot('torch-steady')
    print(s.rcon(f'cv light {s.name}'))
    s.wait(1.5)
    s.shot('torch-strobe-a', quick=True)
    s.wait(0.2)
    s.shot('torch-strobe-b', quick=True)
    print(s.rcon(f'cv light {s.name}'))
