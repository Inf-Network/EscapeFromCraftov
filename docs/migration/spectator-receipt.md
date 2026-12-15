# 观战时查看本人结算（#542）

正式行动中阵亡后，回放播完或按 Shift 跳过，首次跟随队友时会在聊天栏收到一次本人摘要。没有录像时，直接跟随队友也会收到。观战中输入 `/cv report` 可随时重看同一份摘要，不弹窗、不切镜头、不离开观战。

> 本人结算 · 阵亡 · 试验场 · 常规 · 0分8秒 · 损失 ◈50,366 · 击败干员 0 · 守卫 0 · 经验 +40 · 排位分 0 · /cv report 重看

- 保存中、播放回放、切换目标的空档和正在离开时，指令只提示当前阶段。观战期间不开放 `/cv report 1` 等历史查询。
- 切换队友或刷新昵称不再自动发摘要。按 Shift 或 `/cv leave` 结束观战，或最后一名队友离开后，回大厅显示原[详细结算](settlement-screen.md)。一开始就没有可跟随队友时直接返厅，省略观战摘要。
- 断线销毁原连接的观战状态。重新登录后在大厅用 `/cv report` 查本人战报，不补发旧摘要或旧窗口。

## 时机与隐私

Paper 的 `RaidManager` 在 `afterDeath` 回调中先发送 `SettlementMenu.Settlement.summary()`，观战者的结算页留到返厅。Minestom 沿用 `Game.settled` 的成功回调，从已保存的同一份战报生成聊天组件。`SettlementScreen.spectatorSummary` 核对归属，只取地图、难度、时长和本人损失、击败数、经验、排位变化。摘要不拼接可能包含姓名的结果原文、击败者、受伤记录、物资明细或其他玩家数据。

`ReplayService.saved` 只接受当前观看连接的第一次回调。首次实际跟随原局有效队友后只向观看者发送。重看时复核当前连接、私人实例和队友席位，直接重发保留的组件。观战模块不读写档案，不追加战报，不再执行发奖或结算。写入失败仍按原规则断开连接，未提交的结果不会作为摘要发送。

## 隔离验证

使用 JDK 25、本树导出的 `build/world-content`、Python 3、PyYAML、`lsof` 和 `tools/bot` 的依赖。脚本在 `build/` 新建临时地图副本和档案，使用随机离线账号，只连接各自启动的回环子进程。

```sh
npm ci --offline --ignore-scripts --no-audit --no-fund --prefix tools/bot
JAVA_TOOL_OPTIONS=-Djava.awt.headless=true ./gradlew --offline --no-daemon --max-workers=2 --no-build-cache \
  :platform:minestom:installDist :core:test :storage:test :platform:minestom:test
node tools/minestom/spectator-labels-test.js
node tools/minestom/spectator-labels-test.js --private
node tools/minestom/settlement-screen-test.js --failed-receipt
node tools/minestom/settlement-screen-test.js
node tools/minestom/replay-test.js
```

本次在 `66f493544` 上加入改动后实测，三个模块分别通过 35、120、848 个 JVM 用例，无失败或跳过。单测覆盖无录像、无目标、保存前断线、重复回调、同 UUID 新连接、改名、切换与退出。

| 回环端口 | 场景与结果 |
| --- | --- |
| 26445 | 五人两轮，分别跳过和自然播完。每轮自动私发一次，换人前后各重看一次，字段逐项吻合磁盘战报。两名队友、对手和同图另一局均未收到摘要。返厅只有一份详细结算，完整档案与回放开始时一致，行动、阵亡、战报各一条。 |
| 26298 | 三人局部署后在阵亡者的临时档案旁创建 `.unsaved`，结算写入失败并断开，档案与阵亡前一致，三人都没有收到摘要或结算页。常规回归另覆盖主动返厅、观战中断线后重登查战报、离线超时、关服作废和写入失败。 |
| 26273 | 五人回放四轮通过，覆盖跳过、自然播完、回放中断线、观战中断线，核对镜头清理、战报和归属计数。 |

`--private` 模拟开启昵称保护但未取得昵称的情况。未连真实代理，未用图形客户端检查聊天换行和渲染。
