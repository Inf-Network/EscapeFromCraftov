# 小队出生组与个人落点（#506）

每局按最终参赛小队数，从地图的不同 `group` 中随机抽取互不重复的组。每张图、每档难度的匹配上限仍取出生组数和 `CRAFTOV_MAX_SQUADS` 的较小值。组号允许不连续，省略时为 1。组内按 YAML 出现顺序分配给固定名单中的玩家，保留朝向。队员多于落点时仅在自己组内循环，单点组仍允许同队共享该点。不同组如果刻意配置成同一坐标，位置也会重合。

[Paper 的分配逻辑](../../src/main/java/net/infnetwork/snowball/craftov/raid/RaidManager.java) 在开局打乱组号，组内按成员顺序取点。[Minestom 部署](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/Game.java) 在开局前先完成报名复核，每局只打乱一次组列表副本。每人的 `Seat.resume` 在异步出发存档前就记录自己的落点。入场镜头、跳过镜头和首次转场都使用这一落点。中途掉线不重新分组，已经落地的玩家继续按原流程从最近有效位置重连。

## 地图检查

| 导出地图 | 出生组 | 每组点数 | 总落点 |
| --- | ---: | ---: | ---: |
| 试验场 `proving` | 4 | 3 | 12 |
| 锈港 `rustport` | 6 | 3 | 18 |
| 赤渊 `chiyuan` | 6 | 3 | 18 |

`RaidMap` 检查全部点的坐标、朝向、组号、世界高度和已声明的地图边界。`Worlds` 加载每个落点所在区块，逐点检查非空地形、脚下实心方块以及脚部和头部空间。空闲模板换代时预热相同区块并再次校验。无效次点会让初始加载明确失败，换代失败则保留旧模板。没有导出地图时使用四组各一个点的内置试验场。

赤渊第 4 组第 3 点 `(174.5,65,140.5)` 的脚部是楼梯。对这类标记，加载时保留水平位置和朝向，从楼梯上方一格开始，再由游戏物理处理实际站立高度。该点的初始 Y 为 66。未修改原始地图或区块。检查按落点所在方块执行，不验证周边整条路线，也不保证任意自定义地图的落点之间都有最小间距。

## 旧脚本与复测

默认逐局随机。`CRAFTOV_AUTH=local` 下可显式传 `CRAFTOV_LOCAL_SPAWN_SEED`，每局用该整数种子重新创建独立随机源，仍执行相同的洗牌。Velocity 模式忽略该设置。[固定路线测试输入](../../tools/minestom/spawn-fixture.js) 使用 `96488`，当前 JDK 下 2 至 6 组的顺序与编排一致，不固定箱子或其他随机结果。新脚本可直接按实际落点定位，或在依赖固定路线时引入这个测试输入。按队号推断出生组或默认所有队友重叠的外部脚本需要同步调整。

在本工作树准备导出模板、资源包和离线依赖后运行。以下脚本只使用 `127.0.0.1` 的 26951–26956，HUD 测试的资源包端口为 26955。

```sh
npm ci --offline --ignore-scripts --no-audit --no-fund --prefix tools/bot
JAVA_TOOL_OPTIONS=-Djava.awt.headless=true ./gradlew --offline --no-daemon --max-workers=2 \
  --no-build-cache :core:test :platform:minestom:test :platform:minestom:installDist
node tools/minestom/spawn-groups-test.js
PORT=26952 node tools/minestom/cargo-test.js bandage
PORT=26953 node tools/minestom/loot-test.js
PORT=26954 node tools/minestom/hud-test.js
PORT=26954 node tools/minestom/hud-test.js --exported
PORT=26956 node tools/minestom/squad-feed-test.js --relay
```

2026-12-15 本地 JDK 25 验证，基线 `78f6c7c4b`。核心 35 项、Minestom 799 项全部通过，无跳过。专项单测检查跨组交错、单点和短组轮转、非法次点、组数限额、全部导出点预热及放置空间。五支三人队排入四组试验场，首局四队，余下一队保留到下一次匹配。

- [四账号专项](../../tools/minestom/spawn-groups-test.js) 使用真实试验场、随机名字和临时档案，无指定种子。两轮分别抽到 1/3 组和 4/1 组。三人队成员逐一对照地图坐标，另一队使用不同组。第二位成员在镜头期间重连，第三位成员跳过镜头、落地后重连，均核对原档案和实际位置。两轮不构成随机分布检验。
- 旧路线实测通过物资同类补叠、普通箱取物与撤离、内置和导出地图 HUD，以及三人交接的小队播报。交接地图先为三名队员提供邻近点，保留远处第 4 点供原有 NPC 场景使用。
- `bounty`、`condition-actions`、`crate-visual`、`encounter`、`raid-recap`、`rewards`、`settlement-screen` 的 `*-test.js` 同步引入固定路线输入，仅做语法检查。没有启动图形客户端或代理。镜头验证基于客户端协议、位置和档案，不评价画面效果。
