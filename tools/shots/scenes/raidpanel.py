"""The in-raid tactical terminal's drawn panel (gui/TerminalMenu): queues a solo proving-ground raid,
opens /cv menu there (raidpanel), then extracts."""


def run(s):
    s.lobby()
    before = s.raids()
    s.cmd('cv queue proving NORMAL SOLO')
    s.wait_until(s.in_raid, 150, 'the proving ground raid to start')
    mine = s.raids() - before
    try:
        s.wait(4)
        s.cmd('cv menu')
        s.wait(1.5)
        s.park_mouse()
        s.shot('raidpanel')
        s.key('Escape')
        s.wait(0.5)
    finally:
        s.extract('proving', mine)
