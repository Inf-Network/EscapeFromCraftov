"""The lobby terminal's drawn panel (gui/MainMenu#dialog): panel-open, then with the arg "x,y" (screen
px) the pointer over a tile (panel-hover) and a click on it (panel-click, what it opened)."""


def run(s):
    s.lobby()
    s.clear_chat()
    s.cmd('cv menu')
    s.wait(1.5)
    s.park_mouse()
    s.shot('panel-open')
    if s.arg:
        x, y = (int(v) for v in s.arg.split(','))
        s.mouse_to(x, y)
        s.wait(0.6)
        s.shot('panel-hover')
        s.xdo('click', '1')
        s.wait(1.5)
        s.park_mouse()
        s.shot('panel-click')
    s.key('Escape')
    s.wait(0.5)
