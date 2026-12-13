# #288　带守卫的 8 人对局性能

2026-12-14 在 Apple M4 Max、macOS、Zulu 25、Node 24.12.0 和 Mineflayer 4.39.0 上比较已部署基线 `fc412ede` 与优化版 `7ae3ef10`。两端使用相同的 1.21.11 原图导出、JVM 参数和客户端脚本。下方数据来自各三个独立 JVM，按基线、优化版交替串行运行。每列取三轮中位数。[分轮结果](raid-288.json)保留每轮指标、服务端 jar 指纹和实际观察到的守卫数量。

## 结果

**首局开局窗口的最长 tick 中位数从 43.37 ms 降至 17.86 ms，下降 58.8%。** 三次基线为 43.37、43.58、41.29 ms，优化后为 20.22、17.86、17.14 ms。启动日志 `Done` 的时间中位数为 743 → 742 ms。此前 `enc-perf.log` 的 55.19 ms 是单次观测。本机额外复跑的三个未预置新号基线分别为 41.61、42.08、38.72 ms，均未并入正式对照。

| 8 人阶段 | 最长开局 tick，ms | 局内 tick p95，ms | 服务端 CPU，% | 平均 RSS，MiB | 10 秒内固定箱体位置更新 |
| --- | ---: | ---: | ---: | ---: | ---: |
| 锈港同局 | 43.37 → 17.86 | 1.12 → 1.11 | 11.90 → 11.50 | 392.99 → 393.77 | 7,460 → 0 |
| 三图四局 | 9.03 → 8.91 | 0.89 → 0.73 | 9.40 → 8.80 | 419.30 → 401.14 | 5,520 → 0 |
| 重开四局 | 6.50 → 7.08 | 0.80 → 0.60 | 8.50 → 8.40 | 423.29 → 422.90 | 5,520 → 0 |

| 阶段 | 服务端注册至最后入局，ms | 客户端排队至全员收到简报，ms | 放弃至回城和注销，ms |
| --- | ---: | ---: | ---: |
| 锈港同局 | 156.14 → 152.00 | 540.93 → 355.50 | 301.54 → 307.11 |
| 三图四局 | 100.83 → 101.19 | 2,398.22 → 2,403.10 | 343.42 → 356.20 |
| 重开四局 | 100.48 → 100.60 | 2,371.45 → 2,363.56 | 368.93 → 339.65 |

开局窗口从发排队指令到八人收到简报。服务端入局时长从实例注册算起，并发取最慢实例。客户端等待还包含匹配轮询相位和网络时间。优化的主要收益集中在首次部署的单个长 tick。四局重开的最长开局 tick 略有上升，进程 CPU 和 RSS 未显示稳定的大幅下降。优化版首次四局的局内 p95 在 0.71–1.59 ms 间波动，三轮短测试不足以推断长期容量。

六轮共 54 局都已注销。每阶段八人在线，局内各窗口的客户端可见守卫数为 5–9 个。最后八人全部留在大厅，保留席位为零。两版均在最后一局注销后约 6.1 秒回到 501 个区块，回收窗口 tick p95 为 0.40 → 0.39 ms。GC 后已用堆为 33.99 → 32.76 MiB，RSS 为 425.69 → 424.31 MiB。

## 证据与改动

1. 基线在首次 `Actions` 构造时重复读取生命、体力、物品和守卫配置。`ContentTables` 让这些系统与 `LootCatalog` 共享一次解析的只读 `config.yml` 和 `items.yml`，保留原键类型和顺序。守卫点位和出生、撤离信息在读取地图时一同构造。每局继续独立抽取人数、首领及掉落。
2. 单独的同档案 JFR 对照中，服务端开始 tick 后，基线有 8 个地图 YAML 文件读取事件（同一文件可能分多次读取），优化版为 0。包含 `Yaml.load` 的分配采样权重为 23.38 → 0.00 MiB，`Actions.<init>` 为 24.09 → 0.42 MiB，`Game.launch` 为 35.99 → 13.03 MiB。剩下的一大项是创建物资箱交互体和展示实体，`Crates.<init>` 为 11.58 → 11.99 MiB。
3. Minestom 的 `Entity.tick` 默认每 20 tick 周期性同步实体位置和速度。固定箱体从生成到回收都不移动，保留首次校正后，将这两类标记的周期延至局外。新观察者仍接收生成包，玩家和守卫同步频率不变。表中统计 8 个客户端对 `interaction` 和 `item_display` 收到的 `sync_entity_position` 包，计时从部署稳定后开始，不包括生成阶段。`Entity.synchronizePosition` 分配采样权重为 3.21 → 1.86 MiB。`Entity.tick` 为 36.46 → 32.02 MiB，`Entity.movementTick` 为 10.63 → 14.90 MiB，移动路径仍有成本。
4. Core、Storage、Minestom 共 185 项测试通过，无跳过。另在隔离端口复跑守卫、搜箱、入库、重启读档、倒地救援和撤离回归。守卫可接近激活、独立计分，另一局不受影响。固定物资箱可正常搜索，普通物品带出后入库，放弃时不入库。

## 测了什么

- 8 人组成四个双人队，视距 8。先在锈港普通满员开一局，再分别排锈港普通、锈港机密、赤渊绝密、试验场普通四池，随即把并发阶段再跑一次。每轮 9 局。四池各一队，等 2 秒匹配计时结束。每局立刻锁定名单。
- 最后一名玩家到达后等 1.5 秒，在 10 秒计时窗口内每 0.5 秒交替前进、后退。每次均经 `/cv leave` 放弃，回到大厅补齐下次配装。最后的大厅窗口为 15 秒，包含模板回收。测量进程为被测服务器的 PID。RSS 取 `ps` 每秒样本的均值，CPU 取进程累计 CPU 时间与经过时间的比值，100% 表示占用一个逻辑核。tick 用 `ServerTickMonitorEvent` 的执行时长，p95 按最近秩计算。强制 GC 只用于结束后的堆观测。
- 客户端按实体 ID 去重统计看到的守卫。守卫分布和难度随机数保留原有规则，实际数量会浮动。移动主要在出生区附近，覆盖 AI 激活、实体跟踪和更新，时间大多仍在出生保护内。持续交战、主动搜箱和完整撤离的开销不在这些窗口里。未开代理、资源包下载或图形客户端。

## 临时档案与 #287

`fc412ede` 放弃行动会清空配装。为兼容 #287 的机密门槛 60,000、入场费 32,000 和绝密门槛 250,000、入场费 43,000，脚本先用单独的 JVM 在新建的 `build/raid-*/` 里生成 8 份离线测试档案。沿用各自 jar 的 `LootCatalog.starter` 和 `Cargo`，把余额设为 1,000,000，口袋 5 放一件原表 `quantum_cpu`（量子处理器，价值 420,000），仓库另放两件。生成器拒绝已有 `minestom-data` 的目录。

后两次部署前，假人通过 `/cv stash` 取出备份。脚本等仓库界面刷新并核对落盘的口袋和余额后才开始计时。启动后的档案写入全部由游戏完成。原测试的新账号后两轮为空装，预置版增加了实际携带物品和两次仓库往返，故本表两端都用预置版。上表的六轮性能对照完成于 #287 合入前，原始 JSON 保留当时的结果。

### 合入 `5483a51f` 后的门槛回归

合并提交 `4f8bfa53` 保留了主线的入场、保险、商人和邮件规则。原有 8 人脚本和启用逐人核对的脚本各跑一轮，每轮均完成 24 人次部署、9 局回收。四个双人队第一局都进锈港常规，随后各队在固定池中再进两局，自动投保保持关闭。

| 后两局的匹配池 | 每人战备门槛 | 每人每次入场费 | 每人最终余额 |
| --- | ---: | ---: | ---: |
| 锈港常规、试验场常规（各 2 人） | 0 | 0 | 1,000,000 |
| 锈港机密（2 人） | 60,000 | 32,000 | 936,000 |
| 赤渊绝密（2 人） | 250,000 | 43,000 | 914,000 |

启用核对时，逐人检查 `/cv quote` 报价、部署快照中的地图、难度、入场费、零保费，以及离局后的余额和部署标记。两轮均确认最后在线 8、活动对局 0、保留席位 0。另用本地端口副本跑通[保险回归](../migration/insurance.md)和[商人回归](../migration/trader.md)，覆盖不达标拒绝、关服和崩溃退款、理赔、交易去重、补给、邮件及写入失败。Core、Storage、Minestom 共 213 项测试通过，无跳过。

在准备好下节所列依赖、地图和合并版发行目录后，可单独复跑门槛检查。它增加了报价请求，汇总工具会排除这类运行。旧基线不支持报价，默认关闭此选项。

```bash
PORT=26216 CHECK_ADMISSION=1 node tools/minestom/perf/run.js after
```

## 复跑

在独立 worktree 中准备 `build/world-content/maps` 以及 `templates` 下的大厅和三张原地图。需要 JDK 25、Node、Python 3 和 `lsof`。下列命令适用于首次构建，之后可复用已保存的 `build/baseline-lib`。`after` 来自当前工作区的 `installDist`，集成其他功能后重测应另存数据。

```bash
mkdir -p build/base-src
git archive fc412ede | tar -x -C build/base-src
(cd build/base-src && ./gradlew :platform:minestom:installDist)
cp -R build/base-src/platform/minestom/build/install/craftov/lib build/baseline-lib
./gradlew :platform:minestom:installDist :platform:minestom:test
(cd tools/bot && npm ci --ignore-scripts --no-audit --no-fund)
for n in 1 2 3; do
  PORT=26215 node tools/minestom/perf/run.js before || exit 1
  PORT=26216 node tools/minestom/perf/run.js after || exit 1
done
```

将这六次打印的运行目录作为参数传给 `python3 tools/minestom/perf/report.py`。汇总时检查正常停服、活动对局和保留席位归零、JVM 参数以及口袋物品价值。只汇总无 JFR 的同一组构建。

另外各录制一个独立 JVM，用第一条 `tick` 日志的时间排除启动过程。`run_dir` 指向对应的 JFR 运行目录。采样权重只估计该调用栈的累计分配，父子栈会重叠。

```bash
export JAVA_HOME=$(/usr/libexec/java_home -v 25)
"$JAVA_HOME/bin/jfr" configure --input "$JAVA_HOME/lib/jfr/profile.jfc" --output build/ticks.jfc \
  'jdk.ExecutionSample#period=2ms' 'jdk.FileRead#threshold=0ms' \
  'jdk.FileRead#enabled=true' 'jdk.FileRead#stackTrace=true'
PORT=26215 PROFILE=build/ticks.jfc node tools/minestom/perf/run.js before
PORT=26216 PROFILE=build/ticks.jfc node tools/minestom/perf/run.js after
"$JAVA_HOME/bin/jfr" print --events jdk.ExecutionSample,jdk.ObjectAllocationSample,jdk.FileRead \
  --stack-depth 40 --json "$run_dir/sample.jfr" | python3 tools/minestom/perf/profile.py "$run_dir/server.log"
```

## 与成长、排位和保险合并后的核对

`29bd342e` 合入后，在 26216 端口打开 `CHECK_ADMISSION=1` 重新验证。3 轮合计 24 人次均核对了实际扣费、入场快照和结算余额。客户端分别看到 7、8、7 个守卫，固定标记的稳定期位置更新为 0。9 场活动全部销毁，回到大厅后最后 100 tick 持续保持 501 个预热区块。脚本会在守卫缺失、优化版继续发送静止标记、每轮结束仍有席位或最终未恢复预热规模时失败。该轮包含额外费用核对，不计入前面的对照表。
