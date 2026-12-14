# UniversalAuth 的 Limbo 入口版本验证（#345）

2026-12-14，基线 `ae16972b0`，macOS arm64，实测 `run-FdETml`。**这份 UniversalAuth 1.0-SNAPSHOT 的 Limbo 声明支持 1.20 至 26.3。26.3 能看到注册提示，26.4 在进入 Limbo 前就被明确拒绝。** 本机缓存中最早的客户端是 1.21.11。1.20 下限只来自插件的启动日志，未实测。

| 官方客户端 | JAR 内的协议号 | 代理和客户端共同观察到的结果 |
| --- | --- | --- |
| 1.21.11 | 774 | 显示 Limbo 石台及注册提示 |
| 26.1、26.1.1、26.1.2 | 775 | 分别启动三个客户端，都显示注册提示。代理日志均标为 26.1 |
| 26.2 | 776 | 显示注册提示 |
| 26.3 | 777 | 显示注册提示 |
| 26.4 | 778 | 代理在初始连接阶段发出 UniversalAuth 版本拒绝，客户端显示断开页 |

下图上半部来自 26.3，下半部来自 26.4。两处均从客户端 1600×900 原帧裁剪。完整的七张图保留在本次工作树的 `build/social/run-FdETml/shots/`。

![26.3 的注册提示和 26.4 的版本拒绝](evidence/limbo-345.png)

## 版本限制在哪里

同一次启动中 ViaVersion 5.13.0 报告 Velocity 4.4.0-1 最高支持 26.4（778），PacketEvents 2.15.1 和 VelocityScoreboardAPI 2.1.2 均已加载。UniversalAuth 报告 `state=READY, Limbo protocols=1.20..26.3`。Meta 5.0.0-SNAPSHOT 已通过 UniversalAuth 接管昵称。26.4 收到的提示只提到最低版本和 Velocity 上限，未注明这个 Limbo 的实际最高版本。

[#320 的 26.4 混合客户端测试](proxy44.md) 使用昵称测试插件，可以进入后端。接入这份真实 UniversalAuth 后，26.4 在认证入口即被拒绝。JAR 随附的 `config.yml` 在 `limbo` 下提供提示间隔、欢迎时间和地图选项，未见可调的协议上限。若要支持 26.4，应先取得明确支持协议 778 的 UniversalAuth 构建，再验证其启动声明和首屏。快照版本号可能复用，[本次输入指纹和日志](evidence/limbo-345.txt) 记录了实际 JAR。

## 测试边界

- 使用 #320 的本地 JAR、依赖和官方客户端缓存。代理使用新生成的回环配置，UniversalAuth 使用内置 Limbo 地图和本机新建的 PostgreSQL 14.19 空库。没有读取现有服务配置。没有启动游戏后端。
- 客户端逐个使用随机测试名，通过 Quick Play 连接本轮代理。只观察日志和画面，不发送命令或操作界面。每次结束均核对账号表仍为空，且代理未连接后端。未执行注册或登录，未验证账号、皮肤、认证后的昵称和进服流程。
- 测试 JVM 的网络受 macOS 沙箱限制。客户端仅能向回环代理 `26230` 发起 IP 连接。GLFW 控制端口为 `26179`，SDL 使用私有文件。代理还使用本地 PackBridge `26176` 与本轮临时库 `26177`。`26175`、`26231`、`26232` 按 #320 预留，启动前会检查端口占用。结束后关闭客户端和代理，删除临时库、插件副本和转发密钥。更新检查或客户端在线服务不可用属于隔离环境的预期现象。

## 本地复跑

在独立工作树按 [#320](proxy44.md) 备齐 `build/proxy/input`、`build/social/input` 和 `build/clients/mc`。只需缓存的客户端 `versions`、`assets`、`libraries`，无需启动器账户文件。需要 JDK 25、Node、Python 3、Xcode 命令行工具及可用的本机 PostgreSQL 命令。各命令顺序运行。

```sh
./gradlew --offline :platform:velocity:jar
export SHOTS_PYTHON=/opt/homebrew/bin/python3
node --test tools/minestom/proxy/social-harness-test.js
node tools/minestom/proxy/social.js --limbo
# 也可单独复查分界两端，每条命令另建临时库
node tools/minestom/proxy/social.js --limbo=26.3
node tools/minestom/proxy/social.js --limbo=26.4
```

`--limbo` 单独使用，自动选择真实 Meta、PacketEvents 2.15.1 和 VelocityScoreboardAPI 2.1.2。只在本次代理日志中匹配该测试名，且客户端出现注册提示时记录 `REGISTRATION_PROMPT`。26.4 需同时出现代理的 UniversalAuth 版本拒绝和客户端断开页才记录 `UNSUPPORTED`。普通断线、超时、输入不符或意外进入后端都会使测试失败。**退出码 0 表示复现了当前版本边界，包括预期的 26.4 拒绝。** 新构建若改变该边界，需要重新核对启动声明和预期结果。

## 26.4 候选构建复验（#453）

在同一套隔离代理上，旧构建仍拒绝 26.4。候选构建的启动日志声明支持至 26.4，七个实测客户端均到达注册提示。两组均用临时空库，每个客户端退出后都核对账号数为零，且代理未连接后端。详见[输入指纹、落地和退出记录](evidence/limbo-453.txt)。

| 客户端 | 协议 | 候选构建实测 |
| --- | --- | --- |
| 1.21.11 | 774 | 注册提示 |
| 26.1、26.1.1、26.1.2 | 775 | 分别启动，均显示注册提示 |
| 26.2 | 776 | 注册提示 |
| 26.3 | 777 | 注册提示，世界时间从 79 增至 245 tick，两次均站在石台上 |
| 26.4 | 778 | 注册提示，世界时间从 75 增至 241 tick，两次均站在石台上 |

早期候选版在 26.4 能显示注册文字，但客户端把脚下的石台读成空气，角色持续下坠。修正该协议的生物群系编码后，26.3 和 26.4 都能正常落地。测试在首屏和约 8 秒后各读取一次客户端世界，核对出生区块已加载、脚下 Y=63 为石块、玩家在 (0, 64, 0) 站稳，且时间向前推进。其余五版只检查首屏和连接状态。

按上面的本地复跑说明备好环境。将有权使用的候选构建另存为 `build/social/input/UniversalAuth-778.jar`，保留旧文件 `UniversalAuth-1.0-SNAPSHOT-all.jar`。首屏模式对两份 JAR 分别校验 SHA-256，拒绝同名替换。依次执行以下命令。

```sh
export SHOTS_PYTHON=/opt/homebrew/bin/python3
node --test tools/minestom/proxy/social-harness-test.js
node tools/minestom/proxy/social.js --limbo=26.4
node tools/minestom/proxy/social.js --limbo-778
# 只复查候选的一个版本时使用
node tools/minestom/proxy/social.js --limbo-778=26.4
```

`--limbo-778` 与 `--limbo` 互斥。前者要求七版均出现注册提示，后者保留 #345 的预期。候选只在 Velocity 4.4.0-1 上测试，未随公开发行包分发，未切换共享代理。本轮没有提交注册或登录命令，尚不能证明认证后进服、转服或原局重连可用。
