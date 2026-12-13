# Minestom 每日任务、通行证与收藏室（#298）

大厅 `/cv` 主终端提供三个入口。已加载资源包时使用原有按钮，无包时使用文字按钮。详情页使用原版对话框。每次操作都校验当前连接、页面和背包，关闭、换页、换局或断线都会使旧按钮失效。

| 入口 | 玩家操作 | 既有档案字段 |
| --- | --- | --- |
| `/cv tasks` 每日任务 | 大厅和局内可查看、单击更换未完成任务。完成即发奖励。 | `taskDay`、`tasks`、`stats.tasks_done` |
| `/cv season` 赛季通行证 | 大厅每页显示 8 级。点击领取或用 `/cv season claim <1–40>`。 | `seasonId`、`seasonXp`、`seasonClaimed`、`money`、`mailbox` |
| `/cv collection` 收藏室 | 大厅查看收录和里程碑。成功撤离后自动登记、发奖。 | `collected`、`collectionRewards`、`money` |

## 规则与事件

- `DailyTasks` 按服务器本地时间 04:00 换日，每日三种不同任务。沿用 `/content/config.yml` 的 `tasks.reroll-cost`（◈3,000）和 `tasks.all-done-bonus`（◈20,000）。更换时复核日期、槽位、原任务、完成状态及余额。任务经验为 `300 + 奖励块币 / 40`，与行动经验共用 `RankRules.grantXp`。全勤只在最后一项首次完成时发放。
- 首搜、击败守卫和首领、确认击败其他玩家时记到个人档案。首领同时算守卫。玩家击败等被击败者结算成功后确认。正常阵亡保留已完成的局内进度。撤离次数、指定地图、单局净收益仅在撤离资格复核通过后计算，净收益取本次 `Cargo` 结算的 `haul.profit()`，与战报共用同一结果。
- 指定图从已发布的非测试地图中选，已关闭地图的未完成任务免费替换。没有守卫或首领的环境不新抽对应任务。当前独立服缺少 `HEADSHOT` 和 `MELEE_KILL` 的独立击败事件，保留原档的任务和进度，可更换，暂不新抽这两类。
- `SeasonPass` 读取 `season.id`、`name`、`xp-per-tier`，默认第一赛季 S1，每级 1,000 经验，共 40 级。赛季 ID 改变时清空赛季经验和已领档位。沿用 Paper 的各档奖励顺序，块币入余额，物品按 `/content/items.yml` 堆叠上限分组放入暂存箱 `mailbox`。不占仓库，也不生成系统邮件 `mail`。
- `CollectionBook` 按物品表的 `COLLECTIBLE` 分类计算，当前 13 种。成功撤离时递归检查结算后的配装、安全箱和本局新溢出到暂存箱的物品。跳过试用物品、旧暂存和重复 ID。首次跨过 25%、50%、75%、100% 分别奖励 ◈10 万、30 万、80 万、200 万，跨多档一次补齐。写盘成功后才向本人和大厅公布新收录。

## 一次提交与异常恢复

大厅更换、领奖和商人交易共用 `Trade` 草稿与 `Game.submitTrade`。排队、部署和提交期间不能再次交易。写入前比对档案和字段版本，领取标记与物品或余额同次写入，成功后重建背包并回执。重复按钮、过期草稿、已领或未解锁档位均不重复入账。

部署前同步换日和赛季，`RaidRecovery.begin` 保存出发快照。局内进度、换任务费用、任务及升级奖励只修改当前部署的内存与回退账本，断线续局沿用原对象。`Accounts.settle` 将战报、背包、撤离任务、收藏及奖励合入一次原子存档。正常关服按快照作废，进程中断后首次加载从活动标记恢复。两种情况都撤销该局变动，只发一封补偿邮件。已成功结算的档案没有活动标记。

**领奖写入失败会断开连接。** `Trade` 回滚内存字段，`Game` 不发成功提示并踢出玩家，离线后释放大厅档案。`ProfileStore` 在当前进程的 `failed` 中保留该 UUID。即使磁盘已经恢复，新的登录仍会收到档案读写失败，日志包含 `Unsaved profile`。玩家无法沿用原连接重试，也无法通过重登读取未提交状态。关闭时报告 `Could not flush all profiles` 是该故障场景的预期行为。

管理员应保留原档和日志，核对 `minestom-data/players/<uuid>.json` 与任何待处理的 `.json.unsaved`，处理存储问题和未决记录后重启独立服。新进程从最后一次成功提交的档案加载，仍有未决标记或坏档时继续拒绝登录。登录后以实际已领记录为准，未领取的档位可重新发起一次领取。测试脚本仅移除自己在临时目录创建的模拟故障标记，不能据此删除真实未决记录。

## 与 #297 一起验证

`Crate.firstDisplay()` 的标记由整局内同一个箱子的所有搜索者共享。首次打开确实成为当前窗口的物资页，或首次显示空箱结果后，才向该玩家记一次。预生成、取消、被替换的窗口、翻页、刷新、重复打开都不消耗首搜。个人运气的展示状态独立处理。

本地在 `build/` 下用 #297 的 `06789a743` 和本分支奖励代码试合并并编译，未合入任一分支。正式整合时注意三处冲突。

1. `Game` 同时保留 `Actions` 的冷却参数、`Crates` 构造时的 `SEARCH` 回调及两组指令帮助。
2. `Crates` 同时保存 `catalog` 和 `firstSearch`。保留 `SearchClock` 及 `pending`，计时完成再调用 `show`。取物刷新也调用 `show`，成功展示后执行 `firstDisplay()`，不要依赖 `contents` 是否已经生成。
3. `TerminalMenu.Page` 同时校验实例和页面有效条件，局内终端用 `canUseRaidTerminal`，奖励页还要校验原背包。奖励正文复用 `TerminalDialog.info`，兼容 #297 的多行布局。

## 复现与结果

2026-12-14，JDK 25、Node 25.8.0、Python 3 与 PyYAML。使用已导出的 `build/world-content`。所有 bot 串行运行，只连接脚本从临时目录启动并确认就绪的 `127.0.0.1:26223`。脚本不连接既有实例。锈港场景复制原地形，在临时地图中将出生点移到固定开放的出口，保留原出口和倒计时。

```bash
npm ci --offline --ignore-scripts --no-audit --no-fund --prefix tools/bot
python3 -B - <<'PY'
from pathlib import Path
import subprocess
args = ['./gradlew', '--offline', ':jar', ':core:test', ':storage:test',
        ':platform:minestom:installDist', ':platform:minestom:test']
for test in sorted(Path('platform/minestom/src/test/java').rglob('*Test.java')):
    if test.stem != 'PackOriginTest':
        args.extend(['--tests', '*.' + test.stem])
subprocess.run(args, check=True)
PY
node tools/minestom/rewards-test.js
for test in trader rank storage loot exits
do
  PORT=26223 node "tools/minestom/${test}-test.js" || exit 1
done
PORT=26223 node tools/minestom/rank-test.js --smoke --exported
# 仅在已整合 #297 搜索计时器的构建上运行
node tools/minestom/rewards-test.js --timed-search
```

| 验证 | 结果 |
| --- | --- |
| Paper `:jar`、Minestom `installDist`、JUnit | 构建成功。core 19、storage 25、Minestom 219，共 263 项通过，0 失败。`PackOriginTest` 会额外监听随机端口，未纳入。 |
| 终端、交易和重启 | 本人、他人、旧页面和连点均验证。第 1 级只入账 ◈3,400，第 3 级仅入暂存箱两堆各 1 件。更换任务扣费一次，重启后与已提交档案一致。 |
| 写失败后的真实断线 | 已成功领取第 1 级后，使第 3 级写入失败。观察到踢出、无成功回执、原 JSON 字节不变。修复后同进程重登仍被拒，重启恢复第 1 级，新领第 3 级只入账一次。 |
| 任务、收藏和中断 | 首次搜索去重、全勤与 25% 里程碑、重复撤离、锈港指定图通过。局内完成任务、升级和更换后分别 `stop` 与强制结束自有子进程，重启后恢复原档并仅新增一封补偿邮件。 |
| 既有 bot | 商人、排位、存档、物资、撤离及导出地图终端 smoke 通过。仅验证无包按钮和协议行为，未启用额外资源包端口或真人客户端。 |
| #297 隔离试合并 | `SearchClockTest`、`CrateTest`、`RewardsTest`、`RewardSettlementTest` 共 16 项通过。计时 bot 观察到“搜索中”，打开行动终端取消后仍为 1/2，续搜首次展示才完成，再次查看无重复奖励。 |
