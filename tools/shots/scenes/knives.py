"""Knives are the profile's, unlocked and switched, never items (#214).

Run it with --fresh, so ShotCam owns only the starter knife. Shots: knives-skins-locked (外观 on the
karambit's tab: the knife's button at the top right of the band says it is locked and what it
costs, pointer on it), knives-skins-confirm (the tactical knife's button after one click: asking
for the second), knives-skins-use (unlocked: 使用这把刀), knives-skins-inuse (clicked again: the
tactical knife is on key 3, the button says 正在使用) and knives-trader (the trader's weapons page,
the knives to unlock at its end). ShotCam is given the 块币 for the unlock.
"""

TAB = {'knife_starter': 9, 'knife_tactical': 18, 'knife_machete': 27, 'knife_karambit': 36}
BUTTON = 6


def run(s):
    s.lobby()
    s.rcon(f'cv money {s.name} 200000')
    s.cmd('cv skins')
    s.wait(1.5)
    try:
        s.click_slot(TAB['knife_karambit'], 6)
        s.wait(0.8)
        s.mouse_to(*s.slot_center(BUTTON, 6))
        s.wait(0.8)
        s.shot('knives-skins-locked')
        s.click_slot(TAB['knife_tactical'], 6)
        s.wait(0.8)
        s.click_slot(BUTTON, 6)  # first click: asks to confirm
        s.wait(0.8)
        s.mouse_to(*s.slot_center(BUTTON, 6))
        s.wait(0.6)
        s.shot('knives-skins-confirm')
        s.click_slot(BUTTON, 6)  # second click: unlocked
        s.wait(0.8)
        s.mouse_to(*s.slot_center(BUTTON, 6))
        s.wait(0.6)
        s.shot('knives-skins-use')
        s.click_slot(BUTTON, 6)  # use it
        s.wait(1.0)
        s.mouse_to(*s.slot_center(BUTTON, 6))
        s.wait(0.6)
        s.shot('knives-skins-inuse')
    finally:
        s.key('Escape')
        s.wait(0.5)
    s.cmd('cv trader')
    s.wait(1.5)
    try:
        s.park_mouse()
        s.wait(0.5)
        s.shot('knives-trader')
    finally:
        s.key('Escape')
        s.wait(0.5)
