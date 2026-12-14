# 普通服与比赛服的存储隔离验收（#443）

2026-12-15 在 `88b284e48` 上构建完整 Minestom 发行库。[集成脚本](../../tools/minestom/mode-separation-test.js) 最终版连续两轮通过。两种模式同时使用相同的合成买家和卖家 UUID，各自的余额、仓库、战报、挂单、排行榜、备份与恢复记录均符合预期。未发现需要修改的生产逻辑。

## 数据根与入口

两个 JVM 从**同一个新建的临时工作目录**启动，均执行 [Server.main](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/Server.java#L56)。脚本只向比赛服传入 `CRAFTOV_TOURNAMENT_ROSTER`。服务端读取名单后自行选择数据根，两边同时持有各自的 `profiles.lock`。

| 模式 | 回环端口 | 相对进程工作目录的存储位置 | 客户端检查 |
| --- | ---: | --- | --- |
| 普通服 | 26443 | `minestom-data/` | 原版协议收到 `craftov:hello`，无需比赛挑战 |
| 比赛服 | 26453 | `competition/minestom-data/` | 收到 `craftov:challenge`，核对 UUID，用临时 Ed25519 密钥应答后才收到 `craftov:hello` |

每轮生成随机角色名，登录后验证两服均返回该名称对应的同一个离线 UUID。名单只含两名合成交易参与者的公钥，私钥留在驱动进程内。另用仅普通服有档案的榜首账号尝试进入比赛服，确认被拒且比赛服未为其建档。使用本地 `CRAFTOV_AUTH=local`，未接入任何共享认证。

## 实测账目

每服停服状态下预置三份合成档案。买卖双方均为 6 级，起始余额相同，只有卖家持有两组待售物品。第三份是仅该服存在、从未登录该服的离线榜首。启动后通过协议命令上架、报名、放弃和成交。下表每个余额单元格按卖家、买家顺序列出，单位为块币。

| 项目 | 普通服 | 比赛服 |
| --- | --- | --- |
| 双方各自起始余额 | 30,000 | 90,000 |
| 卖家排位分 | 1,201 | 1,551 |
| 实际入局并放弃的地图 | 试验场 | 锈港 |
| 每组商品和售价 | 螺丝钉盒 ×2，800 | 绝缘胶带 ×2，1,100 |
| 每组上架费、成交到账 | 16、760 | 22、1,045 |
| 上架两组、成交一组后 | 30,728、29,200 | 91,001、88,900 |
| 恢复后再成交一组 | 31,488、28,400 | 92,046、87,800 |
| 最终买家仓库 | 螺丝钉盒 ×4 | 绝缘胶带 ×4 |

- 两端分别检查 `/cv rank`、终端的「排位战绩」和 `/cv report`。排位分榜与累计带出榜同时显示本服独有的离线榜首，另一服榜首不可见。两边卖家各有一次出击、一次阵亡和一份对应地图的放弃战报，没有第二份战报或活动快照。
- 每服先上架两组，核对四个挂单编号各不相同。两服均拒绝另一服仍在售的挂单编号。每次本服购买后重放购买都被拒绝。逐笔核对余额、售出计数、整组库存和档案及物品的合成扩展字段。另一侧的玩家文件、市场及备份文件以相对路径和 SHA-256 比对。

## 备份与恢复

沿用[备份与离线演练](profile-backup.md)的生产实现。仅对临时进程设置启动后立即检查备份、每日和关服各保留一份。两个每日 ZIP 各恢复出上架前的三份档案，两个关服 ZIP 各恢复出结算后的三份档案及含一条剩余挂单的市场文件。校验恢复文件与对应时点的原始字节摘要。

`RestoreDrill` 要求目标目录尚不存在。每类归档先把普通服恢复到一个新的根目录，再把比赛服恢复到该根下新建的 `competition`。随后在关服备份副本上依次启动普通服和比赛服，工作目录保持一致。每服处理自己的剩余挂单后重启，复查原战报、榜单、余额及空市场，确认已售订单无法再次购买。每日包名称和内容保持不变，关服包独立轮转。两份原数据和备份均未被恢复演练改写。

**恢复时仍需人工核对归档来源和目标模式。** 本次按来源明确配对 ZIP 与恢复目录，未验证误投另一模式的合法 ZIP 会被拒绝。两种模式使用同一种快照格式。

## 复跑

本地使用 JDK 25、Node.js 24、`lsof`，工作树需有 `build/world-content` 中的机库、试验场和锈港。服务端和恢复工具均以 headless 模式运行。脚本核验监听 PID、回环地址及工作目录，仅使用本次创建的连接、临时数据与进程。两个端口任一被占用时退出。测试完成后清理临时目录。

```sh
(cd tools/bot && npm ci --offline --ignore-scripts --no-fund --no-audit)
JAVA_TOOL_OPTIONS=-Djava.awt.headless=true ./gradlew --offline --no-daemon :platform:minestom:installDist
node --check tools/minestom/mode-separation-test.js
node tools/minestom/mode-separation-test.js
```

另强制重跑以下 8 个关联测试类，存储模块 37 项、Minestom 模块 17 项通过，失败、错误及跳过均为 0。

```sh
JAVA_TOOL_OPTIONS=-Djava.awt.headless=true ./gradlew --offline --no-daemon --no-build-cache \
  :storage:test --rerun --tests '*.RankIndexTest' --tests '*.RestoreDrillTest' \
  --tests '*.ProfileSnapshotTest' --tests '*.ProfileBackupsTest' \
  :platform:minestom:test --rerun --tests '*.CompetitionTest' --tests '*.MarketRulesTest' \
  --tests '*.MarketAccountsTest' --tests '*.BackupConfigTest'
```

本次验收覆盖合成档案、直接登录、正常关服及独立恢复。未使用真实玩家数据、共享代理、真实 INF 客户端或[实机设备登记流程](client-event.md)。未验证界面渲染、线上权限和磁盘部署、跨模式误恢复防护，双服联调也没有注入崩溃或磁盘故障。
