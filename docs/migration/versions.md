# 跨版本原版客户端回归（#314）

后端仍运行 Minestom 1.21.11，原版高版本通过 Velocity 4.4.0 build 1 和 ViaVersion 5.13.0 连接。测试使用本机独立代理、PackBridge 和隔离的离线账号。共享代理的版本和插件保持原样。INF 1.2.0 的目标版本仍为 1.21.11。

## 实测范围

2026 年 12 月 14 日，七个原版客户端在同一轮中依次连接测试代理，使用相同 ZIP。每个客户端都完成了资源包重载、打开部署页、点击开始匹配、进入内置试验场、放弃结算和回到大厅。另用两名 1.21.11 假人走正常撤离。真实客户端检查包含部署页与局内截图，截图还需人工核对地形、图块和字体。

| 客户端 | 结果 |
| --- | --- |
| 1.21.11 | 通过，原版图块、字体和 HUD 正常 |
| 26.1、26.1.1、26.1.2 | 通过，三个版本分别验证 |
| 26.2 | 通过，另验证局内断开后重新连接，原局原队，地形完整，单次结算 |
| 26.3、26.4 | 通过，使用 SDL 客户端，另复跑了 26.4 的连接和结算 |

26.2 在大厅与对局共用世界标识时，可能有 HUD 却看不见地形。大厅使用独立标识 `craftov:lobby` 后，进出对局时由 Minestom 发送完整换图。地图类型和按局共享的只读区块保持原样。

从 26.3 起旧版线条着色器会导致资源包重载失败。`tools/minestom/pack.py` 导出的包只在格式 75–96 启用原有线条效果，格式 97 及以上使用客户端内置效果。测试包 SHA-1 为 `59d99de1896bbad4ba687319bf377559bd99d416`。部署同时替换服务端和 ZIP。

## 复跑

在独立 macOS 工作树中使用 JDK 25、Xcode 命令行工具、Node 24 和装有 `minecraft-launcher-lib==8.0` 的 Python 3.10 以上环境。先按[独立代理回归](proxy.md)准备 PackBridge，将新版导出包放进 `build/proxy/input/craftov.zip`。另将以下两个官方发行文件放到同一目录，脚本会核对 SHA-256。

| 文件 | SHA-256 |
| --- | --- |
| `velocity-4.4.0-1.jar` | `4a0961a649e969fb900b34402d4433dc8dc6e76b17f3b0b8e6c6f984e421c7ea` |
| `ViaVersion-5.13.0.jar` | `ee701c51831df6a3e448fcbd25524c44a91fda0f5ce43b05cc4fe384c44f0c6f` |

```sh
./gradlew :platform:minestom:installDist
(cd tools/bot && npm ci)
python3 -B tools/minestom/test_pack.py
SHOTS_PYTHON=python3 node tools/minestom/proxy/run.js \
  --vanilla=26.4 --vanilla=26.3 --vanilla=26.2 --vanilla=26.1.2 \
  --vanilla=26.1.1 --vanilla=26.1 --vanilla=1.21.11
```

可保留单个 `--vanilla=版本` 只测一个客户端。客户端缓存位于 `build/clients/mc`，首次下载需要联网。每轮创建 `build/proxy/run-*/`，生成临时转发配置，客户端只连接本轮进程监听的 `127.0.0.1:26170`。截图在 `shots/`。26.3 以上使用 [SDL 驱动](../../tools/minestom/proxy/sdl/README.md)。

## 群组服上线条件

隔离环境在 ViaVersion 配置中将 `velocity-servers` 下的 `craftov-test` 固定为协议 `774`。旧版 Velocity 4.2.1-SNAPSHOT-36 在 26.4 进入后端前曾间歇断开，复现日志为 `ClientConfigSessionHandler` 报 `Not connected to server!`。独立环境改用上述版本后两轮通过。共享代理升级前，需按该代理现有后端列表保留其他服的协议设置，并回归其余插件与跨服切换。高版本支持以经过验证的代理与后端组合为准。未来版本、全部旧地图和第三方客户端模组未逐一覆盖。
