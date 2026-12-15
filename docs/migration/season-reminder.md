# 通行证升级与领奖提醒（#586）

独立服在行动结算保存成功后，向仍在线的本人发送一次私聊提示并播放一次升级音。比如出发时有 3,990 赛季经验，结算后达到 5,215，按默认每级 1,000 经验计算，玩家会收到这条消息。

> 赛季通行证升至第 5 级！新增 2 档奖励，回大厅输入 /cv season 领取。

回大厅打开 `/cv season`，第 4、5 级可分别领取。之前未领的奖励仍可领取，不计入这次提示的新增档数。领取方式、块币与物品去向见[成长奖励](rewards.md)。

## 与 Paper 的对应关系

- Paper 的 [RankService.addXp](../../src/main/java/net/infnetwork/snowball/craftov/rank/RankService.java) 每次发经验都会调用 [SeasonService.addXp](../../src/main/java/net/infnetwork/snowball/craftov/rank/SeasonService.java)。当次跨级只报最终等级，在线时提示去大厅领取，并播放 `craftov:ui.levelup`，音量 0.8、音调 1.2。登录和打开菜单不补报。
- 独立服原先已将行动得分、击败所得经验和每日任务经验计入赛季。搜箱、击败等局内任务可以在结算前完成，作废时会回滚。因此提醒按本局一次成功写入合并，局内任务本身的进度提示照旧。资源包加载成功时沿用原音效，无包时使用原版升级音。
- [SeasonPass.reminder](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/rewards/SeasonPass.java) 比较出发快照与计入行动及撤离任务后的赛季进度。只统计本赛季新跨过、未领取、奖励可用的档位，上限 40 级。已达满级、没有跨级或新增档位均已领取时静默。
- [Accounts.settle](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/Accounts.java) 只在存档成功后把提示交给本局结算回执。正常阵亡或放弃也能保留已获得的经验。撤离条件不符、保存失败、练习和作废不提示。离线结算不排队补发，重登、查看战报或重复领取不会再次提示。没有增加存档字段或额外写入。

## 隔离验证

准备本工作树的 `build/world-content`、JDK 25、Node.js、Python 3、PyYAML、`lsof` 和离线依赖缓存。以下命令从仓库根目录执行。

```sh
npm ci --offline --ignore-scripts --no-audit --no-fund --prefix tools/bot
JAVA_TOOL_OPTIONS=-Djava.awt.headless=true ./gradlew --offline --no-daemon --max-workers=3 --no-build-cache --rerun-tasks :core:test :storage:test :platform:minestom:test :platform:minestom:installDist
TMPDIR="$PWD/build" PORT=27081 node tools/minestom/rewards-test.js
TMPDIR="$PWD/build" PORT=27082 node tools/minestom/rewards-test.js --pack
```

- `RewardsTest` 和 `RewardSettlementTest` 覆盖已领取、旧赛季、满级、搜箱与击败任务、行动得分、撤离任务、撤离资格拒绝后重试、作废和写入失败。
- 两次回环以合成账号验证本人消息、提示音、重复点击、重登与停服恢复。写入故障只在测试目录内模拟。锈港用例复制导出地图，把测试出生点移至常驻撤离点，核对 150 行动经验、600 指定地图任务经验和 475 撤离任务经验合并为一次跨级提示。
- `--pack` 模拟资源包成功回执。脚本核对音效数据包，不验证实际扬声器播放或客户端画面。
