# 行动时间提醒（#515）

正式行动的倒计时与地图时限一致。原版客户端和 INF 都可以收到提醒，无需额外设置。

| 剩余时间 | 聊天提示 | 声音 |
| --- | --- | --- |
| 5 分钟 | 行动剩余 5 分钟，请尽快撤离。 | 警示音一次 |
| 60 秒 | 行动剩余 60 秒 · 超时未撤离将视为失踪。 | 警示音一次 |
| 10 秒至 1 秒 | 沿用 HUD 时钟，聊天不刷屏 | 每秒一声，音调从 0.90 逐步升至 1.17 |
| 0 秒 | 沿用原结算 | 不再响铃 |

已加载资源包时使用原有的 `craftov:raid.warning` 和 `craftov:extract.final`。无包、加载中或拒绝资源包时分别使用原版音符盒的钟声和拨弦声。文字走聊天栏，不替换个人动作栏、标题、侧栏或 INF 状态。

## 撤离与重连

- 个人有效撤离读秒期间，暂停该玩家的全局提醒音，保留分钟文字和原有撤离提示。同局其他人的提示照常播放。仅站在尚未开放或不符合条件的撤离点上不会静音。
- 离开撤离区后从下一次到点的提醒继续。重登沿用原局时钟。错过的提醒不补发，已收到的同一秒提醒不重复播放。
- 仅向该对局实例中仍有有效席位的当前连接发送。已开始结算、返厅、进场镜头、独立训练以及其他实例中的玩家不会收到该局提醒。

## 计时与回收

[Game](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/Game.java) 在每次 5 刻的对局更新中先处理个人撤离和结算，再检查各局时钟。[RaidAlerts](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/RaidAlerts.java) 用该局结束刻减去当前刻，按 20 刻一秒向上取整，与 HUD 读数一致。每局只保存上次处理的剩余秒数，不持有玩家，不创建额外定时任务。对局关闭时随实例记录一起释放。

## 隔离复测

准备 JDK 25、本地依赖和 `build/world-content` 下的导出试验场地形。脚本使用 Node.js、Python 3、PyYAML 和 `lsof`。

```sh
npm ci --offline --ignore-scripts --no-audit --no-fund --prefix tools/bot
JAVA_TOOL_OPTIONS=-Djava.awt.headless=true ./gradlew --offline :platform:minestom:test :platform:minestom:installDist
node tools/minestom/raid-alerts-test.js
```

- `RaidAlertsTest` 逐刻检查每个触发边界、重复轮询、跳过的秒数、不同实例、新旧连接、资源包回退和单人撤离避让。
- [回环脚本](../../tools/minestom/raid-alerts-test.js) 只启动自己的 `127.0.0.1:26515` 子进程，核对监听 PID 后使用四个随机账号。两局共用只读地形，时限分别为 6 分钟和 2 分钟。长局的 5 分钟提醒与短局的 60 秒提醒分别检查。短局返厅后继续监听，直到长局也完成结算。
- 长局一人模拟资源包及 INF 回执，一人拒绝资源包并在首次提醒后重连，另一人留在最后 15 秒才开放的撤离点。核对前两人各收到 10 声递升提示，第三人只收到原本的 9 声个人读秒并成功撤离。最后检查每人仅一份战报、无活动部署、两个实例均关闭、监听端口释放。
- 默认仅把测试 JVM 的调度速度调至 100 TPS。加 `--realtime` 可按 20 TPS 复测。脚本检查实际下发的文字、声音标识和音调，不验证扬声器听感或客户端画面。
