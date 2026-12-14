# 跨版本原版客户端回归（#314、#384）

## 实测范围

2026 年 12 月 14 日，在 `8e20c8557` 和合入断线留场后的 `7cfdc530f` 上分别复测七个原版客户端。每轮代理各记录 8 次连接和 8 次断开，7 份临时档案各有一份结算。后端是 Minestom 1.21.11，独立离线代理使用 Velocity 4.4.0 build 1、ViaVersion 5.13.0 和 PackBridge 0.1.0。每次只运行一个客户端，各版本使用独立的随机离线玩家、游戏目录和下载缓存。

| 客户端 | 协议 | 驱动 | 结果 |
| --- | --- | --- | --- |
| 1.21.11 | 774 | GLFW | 通过 |
| 26.1、26.1.1、26.1.2 | 775 | GLFW | 三个版本分别通过 |
| 26.2 | 776 | GLFW | 通过，另验证局内断线后原局、原队重连和单次结算 |
| 26.3、26.4 | 777、778 | SDL | 两个版本分别通过，另核对当前界面标题 |

- 同一份本工作树导出包，SHA-1 `b620938abb0b7ce1568607716d3d5991c20586b5`。逐次核对下载地址、包内容摘要、客户端最后一次资源重载与服务端加载回执。保留格式 75–96 的线条效果，格式 97 及以上使用客户端内置效果。
- 首次进入关闭新手简报，检查导出机库。用 `/cv` 打开战术终端，实际点击「开始行动」，从默认锈港切换至「试验场」，再点「开始匹配」。固定 1600×900、GUI 缩放 3、简体中文，三个点击位置为 `(500,220)`、`(1090,265)`、`(1050,571)`。
- 进入试验场后检查地形、HUD 和行动终端。关闭终端后用 `/cv leave confirm` 放弃（原复测基线使用旧版 `/cv leave`），查看并用 Esc 关闭「行动结算」，再发 `/cv status` 验证本次返回大厅。临时档案应只有一条放弃战报，且没有活动对局和部署快照。最后通过暂停菜单断开，等待代理确认本次连接已退出。
- 26.2 在局内额外断开一次。重启客户端后重新加载资源包并核对行动号、小队号和地形。保留这项检查是因为历史版本曾在大厅和对局共用世界标识时出现 HUD 正常而地形为空的现象。

## 离线复跑

在独立 macOS 工作树中使用 JDK 25、Xcode 命令行工具、Node 24、Python 3.10 以上和系统 `sandbox-exec`。先准备本地缓存的 Gradle 依赖、`build/world-content` 导出地图和机库、`build/minestom/pack/craftov.zip` 以及 `build/clients/mc` 下的 `assets`、`libraries` 和各版本的 `versions`。客户端直接使用本地版本清单和 JAR，不调用安装器。缺少文件时先补齐本地缓存。

`build/proxy/input/` 只需 [PackBridge](proxy.md) 的 `PackBridge-0.1.0.jar`、下表两个文件及当前工作树的 ZIP。不要复制其他实例的配置或账号目录。

| 文件 | SHA-256 |
| --- | --- |
| `velocity-4.4.0-1.jar` | `4a0961a649e969fb900b34402d4433dc8dc6e76b17f3b0b8e6c6f984e421c7ea` |
| `ViaVersion-5.13.0.jar` | `ee701c51831df6a3e448fcbd25524c44a91fda0f5ce43b05cc4fe384c44f0c6f` |

```sh
./gradlew --offline -Djava.awt.headless=true :platform:minestom:installDist
python3 -B tools/minestom/test_pack.py
cp build/minestom/pack/craftov.zip build/proxy/input/craftov.zip
SHOTS_PYTHON=python3 node tools/minestom/proxy/run.js --vanilla-only \
  --vanilla=26.4 --vanilla=26.3 --vanilla=26.2 --vanilla=26.1.2 \
  --vanilla=26.1.1 --vanilla=26.1 --vanilla=1.21.11
```

保留 `--vanilla-only` 加任意单个 `--vanilla=版本` 可单独复跑。该模式要求 ZIP 与本树导出文件逐字节一致，载入导出的机库和地图，跳过额外的多人假人流程。每轮在 `build/proxy/run-*/` 内创建临时代理、后端和客户端。代理、后端、资源包源和 PackBridge 分别监听 `127.0.0.1` 的 26170、26172、26173 和 26174 端口。GLFW 控制端口为 26179，26.3 起使用 [SDL 驱动](../../tools/minestom/proxy/sdl/README.md)。

每个版本在本轮 `shots/` 下生成 `lobby`、`terminal`、`maps`、`deploy`、`raid`、`raid-menu`、`settlement`、`returned` 八张带版本号的 PNG，26.2 另有 `rejoin`，共 57 张。已逐版查看图块、文字、地图选择、地形和返厅画面。离线聊天的原版提示偶尔短暂覆盖右上角。自动断言不判断像素，GLFW 路径还需看图确认弹层和字体。

## 双版本同场复测

在 `7cfdc530f` 另跑了一次[社交联调](social-test.md)，使用本机隔离代理、测试平台地图和临时昵称应答器。准备该文档列出的依赖并构建 `:platform:velocity:jar` 后执行 `SHOTS_PYTHON=python3 node tools/minestom/proxy/social.js --mixed`。

- 先用六名假人检查 TrChat 三个频道、LuckPerms 权限、TAB 名单与断线重连，再让 1.21.11 与 26.4 两个原版客户端同时在线。
- 两人各自报名进入同一局不同队，Tab 各列自己，小队消息隔离。放弃后关闭结算页，在大厅组队，再进同一局同一队，Tab 列出两人且小队消息双向可见。两次回厅后每人各有两份战报，进退公告各一次。查阅七张截图时发现分队时仍能看到对方的世界内名牌，另由 #393 跟进。

## 验证边界

以上两轮场景均以放弃结束行动。成功撤离、其他地图实战、其他分辨率、INF 模组、共享代理和认证插件均未在这一批验证。高版本进入本地离线代理的结果不能用于判断线上登录插件是否兼容。

## 群组服上线条件

隔离环境在 ViaVersion 配置中将 `velocity-servers` 下的 `craftov-test` 固定为协议 `774`。旧版 Velocity 4.2.1-SNAPSHOT-36 在 26.4 进入后端前曾间歇断开，复现日志为 `ClientConfigSessionHandler` 报 `Not connected to server!`。独立环境改用上述版本后两轮通过。共享代理升级前，需按该代理现有后端列表保留其他服的协议设置，并回归其余插件与跨服切换。高版本支持以经过验证的代理与后端组合为准。未来版本、全部旧地图和第三方客户端模组未逐一覆盖。
