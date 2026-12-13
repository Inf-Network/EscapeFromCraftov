# Minestom 账号经验、排位与个人战报

## 玩家操作

| 操作 | 结果 |
|---|---|
| `/cv rank` | 查看本人等级、当前级经验和升级所需经验、段位、积分、排位资格及撤离和阵亡次数。 |
| `/cv queue proving NORMAL` | 普通报名。获得经验和战报，积分不变。 |
| `/cv queue proving NORMAL ranked` | 排位报名。队长发起，所有队员都要达到 `rank.min-level`，默认 3 级。未达标时整队留在大厅，提示未达标的队员。 |
| `/cv report` 或 `/cv report 1` | 查看最近一次已结算的行动。`/cv report 2` 查看上一次，依此类推，最多保留 20 场。 |

排位和普通玩家共用同一地图、难度的匹配池。`MatchQueue.Pool` 仍只有地图和难度，`Squad.ranked` 随原报名进入每个 `Game.Seat`。断线重连保留席位和报名方式。同一小队各自计算成绩，一人撤离、放弃或超时不替队友结算。

回到大厅时，玩家在聊天栏看到地图、难度、结局、时长、净收益或损失、击败干员与守卫数、经验、积分变化及升级奖励。结算期间查询会提示稍等。离线结算后重登可查个人战报。当前显示个人资料和历史，不含全服排行榜、通行证领奖或 Paper 图形菜单。

## 计算口径

`platform/minestom` 的 `rank/RankRules` 读取发行包内 `/content/config.yml` 的 `rank`、`tiers` 和 `season.id`。对应 Paper 的 `RankService`、`RaidManager.extractXp` 与结算路径。下表采用仓库默认值。

| 项目 | 规则 |
|---|---|
| 等级 | 新号 1 级，升级需 `round(800 × 当前等级^1.25)` 经验。每升一级奖励 `◈5,000 × 新等级`，可连续升级。60 级后保留经验，不再升级。经验同时计入赛季，赛季 ID 改变时先清旧进度和已领档位。 |
| 段位 | 初始 1,000 分。青铜、白银、黄金、铂金、钻石、大师、传奇的起点分别为 0、1,100、1,250、1,400、1,550、1,700、1,850。传奇以下各段三等分，从 3 到 1。 |
| 撤离经验 | 基础 `150 × min(1, 出发战备 / 15000)`，加正净收益除以 800、每名干员 60、每名守卫 20。合计乘难度经验倍率后四舍五入，常规、机密、绝密分别为 1、1.5、2.2。 |
| 失败经验 | 阵亡、主动放弃或在线超时，基础 40 加本局击败经验，再乘难度倍率。断线超时按失踪处理，经验为 0，仍按失败计分。 |
| 排位撤离 | 每满 ◈6,000 正净收益加 1，收益部分至多 45 分。每名干员加 6，每名守卫加 1，守卫部分至多 10 分。合计乘 `1 + 0.25 × loot-shift` 后四舍五入。每满 ◈6,000 负净收益减 1，最多扣 20，扣分不乘倍率。单纯撤离没有固定加分。 |
| 排位失败 | `-22 - min(30, floor(损失 / 20000)) + 5 × 干员数`，结果最高为 0。两种结局的负分在结算前低于 1,100 分时减半并向零取整，积分最低为 0，战报记录实际变化。 |

`Cargo.Haul` 分开记录出发战备、撤离净收益和失败损失。战备只算出发携带物，排除安全箱、刀和试用物。`LootCatalog.gearValue` 按数量、耐久、内含物和已装部件估价。撤离净收益为带回的配装、安全箱及本局溢出物总值减去出发配装和安全箱总值。付费撤离单独扣款。失败损失只算丢下的携带物。战报 `profit` 保留正负值。`Cargo.Haul.extractedValue()` 取本局净收益与 0 的较大值，同时作为战报 `extractedValue` 和累计 `stats.extracted_value` 的本局增量。旧档保留已有累计值，从下一次结算起应用统一口径。

## 结算与恢复

1. `Game.finish` 保留 `SeatLifecycle` 的待确认击败和 `Settlements` 的重复提交保护。受害者存档成功后才确认击败。`RaidProgress` 只读这次 `Deployment.stats` 的增量，避免重复加到历史统计。失踪不保留该局的累计击败增量。
2. `Accounts.settle` 复核活动标记、部署局键及撤离条件。资格变化时保留席位。通过后，费用、物资、进度、赛季、战报、引导标记和清除部署标记共用一次 `ProfileStore.save`。写盘成功后才安排回城展示。失败恢复内存快照并保留原磁盘部署记录。
3. 正常停服仍在局内的人走 `RaidRecovery.voidRaid`。崩溃后首次登录根据持久化部署记录作废。两条路径都不计经验、积分或战报。已结算成员保持原结果，补偿沿用原有信件规则。
4. `Profile.RaidReport` 复用 Paper 字段，新增可空 `profit` 和 `levelReward`，分别记录有符号净收益和本场升级总奖励。旧战报仍可读取。撤离时一并记入出发和撤离引导位，避免重启后 `PaperDefaults` 再补写。

## 独立回归

在单独的 worktree 根目录运行。下面的联调命令依次执行，共用 `127.0.0.1:26214`，每次新建临时目录，只操作脚本自己启动的 Minestom 进程。导出地图冒烟需要 `build/world-content`。

```sh
(cd tools/bot && npm ci)
./gradlew :core:test :storage:test :platform:minestom:installDist :platform:minestom:test \
  --tests '*RankRulesTest' --tests '*RankSettlementTest' --tests '*ExitSettlementTest' --tests '*SeatLifecycleTest'
node tools/minestom/rank-test.js
node tools/minestom/rank-test.js --smoke
node tools/minestom/rank-test.js --smoke --exported
PORT=26214 node tools/minestom/loot-test.js
```

- 排位脚本为随机测试号准备 3 级档案，同时保留一个真实新号。检查新手与未达标队伍拒绝报名、混排同局、队员独立结算、重复放弃、重连撤离、升级、离线失踪、正常停服与强制中断后的恢复。
- 两个 `--smoke` 模式复用 `smoke.js` 的原匹配断言。直接使用该脚本时，`SERVER_DIR` 应指向独立服的工作目录，默认取当前目录。只在首次登录前独占创建两个随机测试档案，不覆盖已有文件。
- 单测覆盖分数边界、经验倍率、连升与满级、受保护物资、战报裁剪、重复提交及写盘故障回滚。物资脚本使用 Python 3 和 PyYAML 读取物品定义，分别核对箱内标价、实际带出估值、战报和累计增量，同时检查重启前后整档一致及升级奖励。
