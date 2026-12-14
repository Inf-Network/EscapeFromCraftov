# macOS SDL 截图驱动

用于原版 Minecraft Java 26.3 和 26.4。需要 macOS、JDK 25、Xcode 命令行工具和已下载的版本 JAR、依赖及 assets。已在 Apple Silicon 上用 Vulkan / MoltenVK 验证。没有修改官方 JAR。

在 `tools/minestom/proxy/` 下的 Python 入口完成 `shots.VERSION`、`shots.MC_DIR`、`shots.GAME_DIR`、`shots.OUT` 和 `cfg` 的设置后安装适配器。每个客户端用单独的 Python 进程、游戏目录和本机回环测试服。调用方负责核对本轮监听进程和资源包加载结果。

```python
import sdl

sdl.install(shots)
state = {}
pid = shots.start_client(cfg, None, state)
try:
    session = shots.Session(cfg, None, state['agent'])
    # Wait for the final server pack reload before opening a menu.
    session.wait_until(ready, 55, 'complete server pack reload')
    if '新手指引' in session.screen():
        session.key('Escape')
    session.clear_chat()
    session.cmd('cv deploy')
    session.wait_until(lambda: '部署行动' in session.screen(), 8, 'deployment dialog')
    session.park_mouse()
    session.wait(.8)
    session.shot('deploy-' + shots.VERSION)
finally:
    shots.stop_pid(pid, 'net.minecraft.client')
```

`ready` 由调用方提供。检查最后一次 `Reloading ResourceManager:` 是否含 `server/00000000/`，等待 `blocks.png-atlas` 创建后再复查，防止把资源包失败后的回滚算成成功。建议同时检查后端 `SUCCESSFULLY_LOADED`。`session.screen()` 返回当前界面类和标题，游戏内无界面时为 `none`。

`cmd` 调用客户端已连接的 `sendCommand`，`clear_chat` 调用客户端聊天界面。按键、字符、鼠标、滚轮交给当前游戏窗口的内部处理器。`shot` 用游戏自身的 `Screenshot.takeScreenshot` 读取渲染目标并等待 PNG 写完，包含 `quick=True` 的情况。支持 `mouse_to`、`park_mouse`、`xdo('click', '1')` 和 F3 组合键。不支持 GLFW 的帧计时或条带录制。

驱动在 JVM 启动时验证应用禁止激活，要求 SDL 窗口隐藏、不可获取焦点并忽略点击。通过每次启动独享的 `build/sdl-*` 目录传递请求，Python 进程退出时清理工作目录。没有桌面按键、系统鼠标事件、屏幕录制或额外的控制端口。游戏的连接地址只由 `127.0.0.1` 和 `cfg.port` 拼接。

## #314 的本地验证

- 两版都在 1600×900、GUI 比例 3 上完成部署截图、点击开始匹配、试验场入局、F3+A 区块重载、结算和返回大厅。试验场断言使用仅有 `proving` 的本地后端。若加载原三图，当前默认选择的是锈港。
- 本次原始资源包 SHA-1 为 `f9ab9d83236b0a0ee2dec454a23e45a88f29bdc6`。两版均下载成功，但编译 `assets/minecraft/shaders/core/rendertype_lines.fsh` 第 3 行 `#moj_import` 失败，后端收到 `FAILED_RELOAD`。在临时副本中仅移除此文件后，两版均返回 `SUCCESSFULLY_LOADED`。驱动不会改包或隐藏加载失败。
- 本地 Velocity 4.2.1-SNAPSHOT-36 与 ViaVersion 5.13.0 测试中，26.4 偶发在进入后端前断开。代理日志为 `ClientConfigSessionHandler.handle:142` 和 `Not connected to server!`。重试后可完成。脚本未修改代理或客户端网络协议。
