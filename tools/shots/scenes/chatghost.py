"""Text in the chat as the network's proxy plugins send it (issue #218: letters look doubled): colours,
bold, a white line and a dark-on-bright one, over the lobby. Shot: chatghost (arg: a suffix)."""
import json
import time

LINES = [
    [{"text": "Inf Staff", "color": "aqua", "bold": True}, {"text": " » ", "color": "dark_gray"},
     {"text": "[管理] ", "color": "red"}, {"text": "Starry_Forever ", "color": "red", "bold": True},
     {"text": "上线了", "color": "yellow"}],
    [{"text": "用法：", "color": "red"}, {"text": "/shout <消息>", "color": "red"}],
    [{"text": "[全服喊话] ", "color": "gold", "bold": True}, {"text": "Snowball_233", "color": "yellow"},
     {"text": " @ escape_from_craftov: ", "color": "gray"}, {"text": "1 ", "color": "white"},
     {"text": "[你已在此服务器]", "color": "dark_gray"}],
    [{"text": "+ ", "color": "green"}, {"text": "zrll_", "color": "white"}],
    [{"text": "普通白字 Plain white text 0123456789", "color": "white"}],
    [{"text": "加粗白字 Bold white text 0123456789", "color": "white", "bold": True}],
]


def run(s):
    s.lobby()
    s.rcon(f'execute as {s.name} at @s run tp @s 9.5 65 -6 0 -20')
    time.sleep(1.0)
    s.clear_chat()
    for line in LINES:
        s.rcon(f'tellraw {s.name} ' + json.dumps(line, ensure_ascii=False))
    time.sleep(0.6)
    s.key('t')
    time.sleep(0.6)
    s.shot('chatghost' + (('-' + s.arg) if s.arg else ''))
    s.key('Escape')
