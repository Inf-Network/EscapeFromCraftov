# Velocity 4.4 混合版本回归（#320）

2026-12-14 在 macOS 本机隔离环境完成。基线 `83ac7e534`。Velocity 4.4.0 build 1 与 ViaVersion 5.13.0、PackBridge 0.1.0、LuckPerms 5.5.71、TAB 6.2.0、TrChat 2.5.4、Craftov Bridge 1.0.0 同时运行。两个后端都使用 Minestom 1.21.11 和 MODERN 转发。全程仅用本机回环、临时配置和随机转发密钥。真实 Meta 的启动检查另建临时空库。未使用线上账号、代理、真实配置或已有数据库。

**PacketEvents 2.15.1 解决了本组 26.4 登录断线。** 保持 VelocityScoreboardAPI 2.1.1，唯一更换的插件是 PacketEvents。两版客户端都能经代理进入 Craftov 并完成两局。另换 VelocityScoreboardAPI 2.1.2 后，26.4 不受支持的错误横幅也消失了。两种计分板依赖下，真实 Meta 和 UniversalAuth 均能在空库启动。后续 [#345 实机首屏验证](limbo.md) 确认这份 UniversalAuth 的 Limbo 可达 26.3，26.4 收到明确的版本拒绝。未验证真实账号登录。

## PacketEvents 版本对照

`--mixed --craftov-tab` 先运行六个 1.21.11 bot，再同时接入官方 1.21.11 和 26.4 离线客户端。所有混合组都使用 `social-nick-fixture` 回应昵称，均不加载真实认证插件。`--meta-probe` 则加载真实 Meta 和 UniversalAuth，只启动代理和临时 PostgreSQL，不接入玩家。

| PacketEvents | VelocityScoreboardAPI | 双客户端实测 | 真实 Meta 空库启动 |
| --- | --- | --- | --- |
| 2.14.0 | 2.1.1 | `run-mL8pw8` 退出 1，26.4 再次无法解码 `login_finished` | `run-TRwd6F` 原始记录通过 |
| 2.15.1 | 2.1.1 | `run-PCRY77` 和默认参数复跑 `run-qoFez2` 均退出 0。计分板插件声明对 26.4 停用 | `run-UekbN1` 退出 0，同样有版本限制 |
| 2.15.1 | 2.1.2 | `run-LvKqWv` 退出 0，无计分板版本报错 | `run-s76yzF` 退出 0，代理无 ERROR |

升级前后 PacketEvents 日志中的方块映射从 `V_26_3/23` 变为 `V_26_4/24`。两组 2.15.1 都通过了六账号回归和两次实机对局。两端都确认 `default` 普通玩家身份，从 PackBridge 加载相同的 28,138,849 字节包。大厅、Staff 双向消息、异队隔离、同队聊天、结算回城及进退提示均通过。两种配置的空库探测都完成 4 次迁移，`ua_accounts` 为 0 行，UniversalAuth 进入 `READY` 且 Meta 接管昵称。UniversalAuth 仍报告 Limbo 最高 26.3。计分板只检查插件注入及版本报错，未测试侧边栏内容。

下图左列 1.21.11，右列 26.4。前两行使用 2.1.1，后两行使用 2.1.2。每组先异队后同队，异队仅列自己，同队列两人。每格取自原图顶部中央 640×200，分服页眉与顶部 HUD 保持间距。

![PacketEvents 2.15.1 两组计分板依赖的异队及同队 Tab](evidence/proxy44-pe2151.png)

[2.15.1 实测日志及官方输入指纹](evidence/proxy44-pe2151.txt) 记录了两个新 JAR 的来源、大小、SHA-256、插件版本、各次退出码和清理结果。原始 2.14.0 断线截图及日志保留在下节。

## 2.14.0 原始对照

首轮缺少 `universalauth`，Velocity 拒绝加载 Meta。补齐四个真实 JAR 后，`--meta-probe` 的 `run-TRwd6F` 中，UniversalAuth 完成 4 次迁移并报告 `READY`，Meta 报告通过 UniversalAuth 管理昵称。`ua_accounts` 为 0 行，代理关闭后数据库也已停止。此探测只启动代理和空库，不接入玩家。真实认证、Limbo 进服、真实昵称、皮肤与计分板内容均未验证。

客户端对照在 `--mixed --craftov-tab` 基础上分别加入两个插件。为隔离账号系统，这四组都用 `social-nick-fixture` 回应昵称协议，均不加载 Meta 和 UniversalAuth。六个 1.21.11 bot 均通过。下表记录随后启动的官方客户端结果。

| 额外插件 | 本地记录 | 退出码 | 1.21.11 与 26.4 |
| --- | --- | --- | --- |
| 无 | `run-hbbTFz` | 0 | 两端进大厅、下载并加载资源包、聊天、不同队和同队各一局、结算、进退提示全部通过。 |
| VelocityScoreboardAPI 2.1.1 | `run-W4ScGG` | 0 | 两端完成同样的流程。插件声明对 26.4 禁用其 API。 |
| PacketEvents 2.14.0 | `run-IVI5Ny` | 1 | 1.21.11 成功加载包并确认身份，26.4 连接代理后同秒断开，未到后端。 |
| PacketEvents 2.14.0 和 VelocityScoreboardAPI 2.1.1 | `run-7ozYtM` | 1 | 同样在 26.4 登录阶段断开。 |

![26.4 客户端在进入后端前断开](evidence/proxy44-disconnect.png)

两组失败都发生在 26.4 请求资源包之前，两次客户端均提示无法解码 `clientbound/minecraft:login_finished`。上图截自 `run-7ozYtM`。当时的两个独立版本限制如下。

- UniversalAuth 的启动日志标明 Limbo 支持 `1.20..26.3`。未实测 26.4 通过该环节。
- VelocityScoreboardAPI 2.1.1 虽成功注入，但报告最高支持 26.3。脚本仅在加载 2.1.1 且恰好命中其已知五行错误横幅时打印 `LIMIT` 并继续检查，其余错误仍使测试失败。TAB 页眉正常不能证明计分板功能可用。

[2.14.0 原始日志、输入指纹及回归结果](evidence/proxy44-meta.txt) 包含启动、停库、两组成功及断线对照的摘录。

## 两个官方客户端同时在线

首轮 `run-FQHKDa` 使用本地缓存的官方 1.21.11 与 26.4 客户端 JAR，启动前分别核对 SHA-1。通过 [GLFW 驱动](../../tools/shots/agent/) 和 [SDL 驱动](../../tools/minestom/proxy/sdl/) 在客户端进程内送输入、取图。服务器使用内置 `proving` 小图。测试用随机账号 `Old7e7540a5` 与 `New7e7540a5`。

| 检查 | 实测结果 |
| --- | --- |
| 资源包 | 两个客户端下载记录都指向回环 PackBridge 的 `/r/` 地址。各收到 28,138,849 字节，磁盘文件及下载记录的 SHA-1 均与原包 `59d99de1896bbad4ba687319bf377559bd99d416` 一致。后端分别记录 `SUCCESSFULLY_LOADED`。 |
| 大厅与身份 | 两端查询身份均为 `default` 普通玩家。昵称有 `[Local]` 前缀。1.21.11 看到 26.4 的加入、退出公告各一次。两端互发大厅和 Staff 频道消息，每条各收一次。 |
| 第 2 局 | 两名单人玩家进入相同行动的不同小队。各自的小队消息仅自己收到。在局内发 Staff 消息均被拒绝。 |
| 第 3 局 | 1.21.11 按 26.4 昵称发邀请，26.4 接受。同局同队，双向小队消息各收到一次。 |
| 结算 | 每局都主动离开并确认 `行动结算` 和 `/cv status` 的大厅响应。两份独立档案在第一局后各有一份战报，第二局后各有两份，均无剩余 `activeRaid`。客户端从暂停菜单断开后再结束 JVM。 |

两列分别是 1.21.11 和 26.4，三行依次是大厅、同局不同队、同局同队。每格来自原始 1600×900 截图顶部中央 576×166 区域，未重绘。实机 Tab 通过截图人工核对，六账号自动回归另逐对断言 `listed`。可见两版在局内按 Tab 时，页眉与上方 HUD 有重叠。TAB 仅启用页眉页脚，名单和昵称由 Craftov 管理。该轮未加载 VelocityScoreboardAPI，未测代理计分板、布局、跨服全员名单和名称重写。

![双客户端 Tab 对照](evidence/proxy44-tab.png)

[实测日志摘录和输入指纹](evidence/proxy44.txt) 保留插件启用记录、两端可对照的聊天标记、行动编号、结算、资源包结果和独立 Meta 探测错误。已略去下载地址中的随机路径、转发配置与临时密钥。

## 仅在 Craftov 分服下移 TAB 页眉

`--craftov-tab` 在 `header-footer.designs` 的 `default` 前增加分服设计。以下是本地测试用的配置片段。`craftov-test` 是回环后端名。两个只含一个空格的行给顶部 HUD 留出空间，原有对照服仍使用 `default`。bot 分别断言两服的页眉文字，并继续检查每对玩家的 `listed` 状态。

```yaml
header-footer:
  enabled: true
  designs:
    craftov:
      display-condition: "%server%=craftov-test"
      header: [' ', ' ', 'SOCIAL-TAB Craftov']
      footer: ['Local fixture']
    default:
      header: ['SOCIAL-TAB']
      footer: ['Local fixture']
```

左列 1.21.11，右列 26.4。上排为 `run-FQHKDa`，下排为 `run-hbbTFz`。四格都截取同队局内 1600×900 原图顶部中央 640×240。GUI 缩放 3 时，页眉文字下移 54 像素，避开蓝色进度条，两名队员均可见。Tab 半透明背景仍延伸到顶部。其他缩放、更多 HUD 行及长名单尚未验证。

![两版客户端调整 TAB 页眉前后对照](evidence/proxy44-tab-spacing.png)

## 回归范围与复跑

`social.js` 不带新开关时仍使用 4.2.1-SNAPSHOT-36。以下为独立工作树的输入，均位于忽略的 `build/` 内。

- `proxy/input/` 放置 `velocity-4.4.0-1.jar`、`velocity-4.2.1-SNAPSHOT-36.jar`、`ViaVersion-5.13.0.jar`、`PackBridge-0.1.0.jar`、`LuckPerms-Velocity-5.5.71.jar` 和新版 `craftov.zip`。
- `social/input/` 按[社交回归](social-test.md)准备 `TAB.v6.2.0.jar`、`TrChat-2.5.4.jar`、`libraries/` 和 `luckperms-libs/`。`--packetevents` 现默认 `packetevents-velocity-2.15.1.jar`，原始失败组用 `--packetevents=2.14.0` 和 `packetevents-velocity-2.14.0.jar`。`--scoreboard` 默认 `VelocityScoreboardAPIv.2.1.1.jar`，`--scoreboard=2.1.2` 使用 `VelocityScoreboardAPI.v2.1.2.jar`。两个版本的文件名标点位置不同。
- `--meta-probe` 自动启用上述两个插件并接受相同的版本参数。还需在同一 `social/input/` 放 `UniversalAuth-1.0-SNAPSHOT-all.jar` 与 `Meta-5.0.0-SNAPSHOT-all.jar`。需本地已有同一版本的 `initdb`、`pg_ctl`、`psql` 在 PATH，本机实测 Homebrew PostgreSQL 14.19。脚本不安装软件，不读取现有 PG 连接参数。
- `clients/mc/` 使用[客户端版本回归](versions.md)已下载的 `versions/`、`libraries/`、`assets/`。混合脚本只读本机版本清单和缓存，不执行安装、登录或下载客户端。环境需要 JDK 25、Xcode 命令行工具、Node、Python 3 和 macOS 的 `sandbox-exec`、`lsof`。

新 JAR 从官方 [PacketEvents v2.15.1](https://github.com/retrooper/packetevents/releases/tag/v2.15.1) 和 [VelocityScoreboardAPI 2.1.2](https://github.com/NEZNAMY/VelocityScoreboardAPI/releases/tag/2.1.2) 的发布附件取得。下载后核对了 GitHub Release API 中的资产大小和 SHA-256、ZIP 完整性与 `velocity-plugin.json`。将所选版本的文件放入 `build/social/input/` 即可，脚本只读本地输入，复制前校验固定摘要，启动后检查实际加载版本。重复指定版本或选择未验证版本均返回 2。旧日志中的裸 `--packetevents` 对应当时的 2.14.0，复现时请显式指定。

```bash
./gradlew --offline :platform:minestom:installDist :platform:velocity:jar
(cd tools/bot && npm ci --offline --no-audit --no-fund)
export SHOTS_PYTHON=/opt/homebrew/bin/python3
node --test tools/minestom/proxy/social-harness-test.js
node tools/minestom/proxy/social.js --mixed
node tools/minestom/proxy/social.js --proxy44 --no-fixture
node tools/minestom/proxy/social.js --no-fixture
node tools/minestom/proxy/social.js --meta-probe
node tools/minestom/proxy/social.js --mixed --craftov-tab
node tools/minestom/proxy/social.js --mixed --craftov-tab --scoreboard
# 只换 PacketEvents，保留原 2.1.1 计分板依赖
node tools/minestom/proxy/social.js --mixed --craftov-tab --packetevents=2.15.1 --scoreboard
# 再换 2.1.2，分别测试实机与真实 Meta 空库启动
node tools/minestom/proxy/social.js --mixed --craftov-tab --packetevents=2.15.1 --scoreboard=2.1.2
node tools/minestom/proxy/social.js --meta-probe --packetevents=2.15.1 --scoreboard=2.1.2
# 旧失败组，以下两条分别运行，预期各返回 1
node tools/minestom/proxy/social.js --mixed --craftov-tab --packetevents=2.14.0
node tools/minestom/proxy/social.js --mixed --craftov-tab --packetevents=2.14.0 --scoreboard=2.1.1
```

各命令顺序运行。`--proxy44` 单独使用时只运行新版代理和六账号回归。`--mixed` 先执行同一套六账号测试，再启动两版官方客户端。六账号部分覆盖真实 TrChat 的 `/ac`、`/sc`、`/bc` 双向转发、权限拒绝、组队、断线重连、回城频道重置、进退提示及另一独立后端的消息收发。新版带昵称和无应答两种模式都通过，旧版无应答路径也已回归。六账号使用 Mineflayer 1.21.11，跨服对端是测试用后端。官方客户端部分额外验证了两版实际加载资源包和同服 Staff 频道。`--craftov-tab`、`--packetevents`、`--scoreboard`、`--meta-probe` 均自动选择 4.4。

脚本首行输出代理、插件、昵称来源、客户端和 TAB 方案。`--mix` 等未知参数和矛盾的探测组合在创建目录前以 2 退出。`--mixed` 只接受完整身份回复 `群组身份 · default · 普通玩家`，拒绝尚未收到身份、错误组和管理员。Python 及两个客户端共用本轮独立进程组，300 秒超时后先给 15 秒退出，再强制终止并最多等待 3 秒。独立测试覆盖忽略 SIGTERM 的父子进程。

端口均绑定回环。代理 `26230`、游戏后端 `26231`、对照端 `26232`、包源 `26175`、PackBridge `26176`、GLFW 本地控制 `26179`。仅真实 Meta 启动探测额外使用 `26177`，在本次目录通过 `initdb` 建随机密码的专用 PostgreSQL 实例，禁用 Unix socket，核对数据目录后建库。退出时停止并删除临时库。服务端 JVM 的沙箱仅放行测试端口。客户端 JVM 对外 TCP 连接仅允许代理和 PackBridge，无法直接连包源或真实账号服务。网络隔离时日志可出现更新检查、账号服务或 Realms 不可用的提示。

每次运行新建 `build/social/run-*/`，保留服务日志、客户端日志、截图和临时档案。脚本检查监听 PID 和客户端连接目标，结束后关闭自己的进程并删除转发密钥和插件副本。早期调试遇到的切图后输入丢失、直接终止 JVM 导致代理连接重置，分别通过在结算后等待切图、先点击游戏的断开按钮解决。不加其他插件的基础 `--mixed` 退出码为 0，三个服务日志未检测到错误级别记录。
