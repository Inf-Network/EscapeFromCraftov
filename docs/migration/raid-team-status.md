# 行动终端的小队状态（#581）

正式对局内输入 `/cv` 或右键终端。小队区域按本局出发顺序列出包含自己在内的最多三人，自动补位加入的队友也在名单里。重新打开页面会更新状态。已经打开的页面保留当时的内容。

| 显示 | 含义 |
| --- | --- |
| 存活 ❤87 | 当前角色有 87 点游戏生命，数值与本局状态栏共用来源 |
| 倒地 | 角色处于倒地状态 |
| 离线、重连中、部署中 | 当前连接不可用或仍在转场 |
| 结算中 | 结算已开始，尚未收到成功回执 |
| 已撤离、阵亡、失踪 | 分别为撤离成功、阵亡或主动放弃、断线超时等已保存结局 |
| 状态未确认 | 原席位已移除且没有成功结局，例如部署作废或结算写入失败 |

## 名单与时序

`Game.raidTerminal` 使用开局时 `Seat.members` 的固定名单。先读本局 `RaidTeamStatus` 记录的同队结局，已有结局的成员无需查询在线玩家。其余成员先校验原局实例与小队编号，再核对结算状态和当前连接。进入结算后游戏会移除生命记录，此时跳过生命读取，防止显示默认满血。

`Game.settled` 在成功移除原席位、写入成功且未作废时记录结局。快照只保存玩家标识、小队编号、当时的显示名和结果文字。每局单独持有记录，随 `Raid` 释放。已撤离玩家在大厅使用大厅终端，再入局时只查询新局名单。HUD、INF 数据、队伍管理及撤离奖励统计维持原行为。

## 验证

准备 JDK 25、`tools/bot` 依赖、`build/world-content` 导出地图。截图另需 macOS、`build/clients/mc` 的原版 1.21.11 缓存和 `build/minestom/pack/craftov.zip`。每轮使用独立临时档案和回环进程。

```sh
JAVA_TOOL_OPTIONS=-Djava.awt.headless=true ./gradlew --offline :core:test :storage:test :platform:minestom:test :platform:minestom:installDist
node tools/minestom/raid-team-status-test.js
PORT=27065 node tools/minestom/operator-test.js
python3 -B tools/minestom/raid-team-status-shots.py
python3 -B tools/minestom/raid-team-status-shots.py --plain
python3 -B tools/minestom/raid-team-status-shots.py --normal
```

- `RaidTeamStatusTest` 验证顺序、跨队与跨局隔离、延迟回执、写入失败和长中文昵称。带包卡片每行宽 124 逻辑像素，状态在前，超长名字末尾按原有规则显示省略号。
- 27061 的多人测试在临时试验场检查生命下降、倒地、阵亡、重连、失踪、同局对手隔离，以及撤离者另组队进入同图新局后的双向隔离。确认两局回收后，再用一局的临时档案模拟撤离写入失败，核对旧档案与终端显示。
- 写入延迟场景用 `mkfifo` 在临时目录创建另一个测试账号的档案管道。确认该账号的读取已进入单线程存档队列后才让队员撤离。队友两次重开终端，间隔至少 300 毫秒，均看到「结算中」。此时磁盘档案未变，撤离者未收到成功提示。释放管道并等到成功回执后，再核对磁盘已结束行动、队友看到「已撤离」。
- 27065 的干员联测核对主动放弃后旧队只看到该玩家的阵亡结果，换角后的新局看不到旧队友。
- 27062–27064 用于客户端、包源和本地控制。实测 1280×720 自动缩放并强制 Unicode（320×180），带包、无包都能在首屏读到三人。无包把三行合在一个文本块里，避免原版控件间距把队员挤到下方。另测 1600×900、GUI 缩放 3 的带包界面。短屏下较低位置的其他操作仍需滚动。截图保存在各次 `build/team-status-*/shots/`，按 `team-live`、`team-offline`、`team-final` 对照查看。
