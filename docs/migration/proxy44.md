# Velocity 4.4 混合版本回归（#320）

2026-12-14 在 macOS 本机隔离环境完成。基线 `83ac7e534`。Velocity 4.4.0 build 1 与 ViaVersion 5.13.0、PackBridge 0.1.0、LuckPerms 5.5.71、TAB 6.2.0、TrChat 2.5.4、Craftov Bridge 1.0.0 同时运行。两个后端都使用 Minestom 1.21.11 和 MODERN 转发。所有服务和玩家都在本机，没有使用线上账号、代理配置、数据库或真实转发密钥。

**真实 Meta 仍未通过加载检查。** `Meta-5.0.0-SNAPSHOT-all.jar` 在独立探测中被 Velocity 拒绝加载，日志明确指出缺少必需依赖 `universalauth`。测试未伪造该依赖。混合版本回归使用独立的 `social-nick-fixture` 回应昵称协议，另有完全不回应昵称的回归。以上结果不涵盖真实 Meta、UniversalAuth、皮肤或正版认证。不能据此确认整套线上代理可以直接替换。

## 两个官方客户端同时在线

本轮 `run-FQHKDa` 使用本地缓存的官方 1.21.11 与 26.4 客户端 JAR，启动前分别核对 SHA-1。通过 [GLFW 驱动](../../tools/shots/agent/) 和 [SDL 驱动](../../tools/minestom/proxy/sdl/) 在客户端进程内送输入、取图。服务器使用内置 `proving` 小图。测试用随机账号 `Old7e7540a5` 与 `New7e7540a5`。

| 检查 | 实测结果 |
| --- | --- |
| 资源包 | 两个客户端下载记录都指向回环 PackBridge 的 `/r/` 地址。各收到 28,138,849 字节，磁盘文件及下载记录的 SHA-1 均与原包 `59d99de1896bbad4ba687319bf377559bd99d416` 一致。后端分别记录 `SUCCESSFULLY_LOADED`。 |
| 大厅与身份 | 两端查询身份均为 `default` 普通玩家。昵称有 `[Local]` 前缀。1.21.11 看到 26.4 的加入、退出公告各一次。两端互发大厅和 Staff 频道消息，每条各收一次。 |
| 第 2 局 | 两名单人玩家进入相同行动的不同小队。各自的小队消息仅自己收到。在局内发 Staff 消息均被拒绝。 |
| 第 3 局 | 1.21.11 按 26.4 昵称发邀请，26.4 接受。同局同队，双向小队消息各收到一次。 |
| 结算 | 每局都主动离开并确认 `行动结算` 和 `/cv status` 的大厅响应。两份独立档案在第一局后各有一份战报，第二局后各有两份，均无剩余 `activeRaid`。客户端从暂停菜单断开后再结束 JVM。 |

两列分别是 1.21.11 和 26.4，三行依次是大厅、同局不同队、同局同队。每格来自原始 1600×900 截图顶部中央 576×166 区域，未重绘。实机 Tab 通过截图人工核对，六账号自动回归另逐对断言 `listed`。可见两版在局内按 Tab 时，页眉与上方 HUD 有重叠。TAB 仅启用页眉页脚，名单和昵称由 Craftov 管理。未加载 VelocityScoreboardAPI，未测代理计分板、布局、跨服全员名单和名称重写。

![双客户端 Tab 对照](evidence/proxy44-tab.png)

[实测日志摘录和输入指纹](evidence/proxy44.txt) 保留插件启用记录、两端可对照的聊天标记、行动编号、结算、资源包结果和独立 Meta 探测错误。已略去下载地址中的随机路径、转发配置与临时密钥。

## 回归范围与复跑

`social.js` 不带新开关时仍使用 4.2.1-SNAPSHOT-36。以下为独立工作树的输入，均位于忽略的 `build/` 内。

- `proxy/input/` 放置 `velocity-4.4.0-1.jar`、`velocity-4.2.1-SNAPSHOT-36.jar`、`ViaVersion-5.13.0.jar`、`PackBridge-0.1.0.jar`、`LuckPerms-Velocity-5.5.71.jar` 和新版 `craftov.zip`。
- `social/input/` 按[社交回归](social-test.md)准备 `TAB.v6.2.0.jar`、`TrChat-2.5.4.jar`、`libraries/` 和 `luckperms-libs/`。仅 `--meta-probe` 需要真实 Meta JAR。
- `clients/mc/` 使用[客户端版本回归](versions.md)已下载的 `versions/`、`libraries/`、`assets/`。混合脚本只读本机版本清单和缓存，不执行安装、登录或下载客户端。环境需要 JDK 25、Xcode 命令行工具、Node、Python 3 和 macOS 的 `sandbox-exec`、`lsof`。

```bash
./gradlew --offline :platform:minestom:installDist :platform:velocity:jar
(cd tools/bot && npm ci --offline --no-audit --no-fund)
SHOTS_PYTHON=/opt/homebrew/bin/python3 node tools/minestom/proxy/social.js --mixed
node tools/minestom/proxy/social.js --proxy44 --no-fixture
node tools/minestom/proxy/social.js --no-fixture
# 独立探测，本轮因缺少 UniversalAuth 返回 1
node tools/minestom/proxy/social.js --meta-probe
```

各命令顺序运行。`--proxy44` 单独使用时只运行新版代理和六账号回归。`--mixed` 先执行同一套六账号测试，再启动两版官方客户端。六账号部分覆盖真实 TrChat 的 `/ac`、`/sc`、`/bc` 双向转发、权限拒绝、组队、断线重连、回城频道重置、进退提示及另一独立后端的消息收发。新版带昵称和无应答两种模式都通过，旧版无应答路径也已回归。六账号使用 Mineflayer 1.21.11，跨服对端是测试用后端。官方客户端部分额外验证了两版实际加载资源包和同服 Staff 频道。

端口均绑定回环。代理 `26230`、游戏后端 `26231`、对照端 `26232`、包源 `26175`、PackBridge `26176`、GLFW 本地控制 `26179`。服务端 JVM 的沙箱仅放行测试端口。客户端 JVM 对外 TCP 连接仅允许代理和 PackBridge，无法直接连包源或真实账号服务。网络隔离时日志可出现更新检查、账号服务或 Realms 不可用的提示。

每次运行新建 `build/social/run-*/`，保留服务日志、客户端日志、截图和临时档案。脚本检查监听 PID 和客户端连接目标，结束后关闭自己的进程并删除转发密钥和插件副本。早期调试遇到的切图后输入丢失、直接终止 JVM 导致代理连接重置，分别通过在结算后等待切图、先点击游戏的断开按钮解决。最终 `--mixed` 退出码为 0，三个服务日志未检测到错误级别记录。
