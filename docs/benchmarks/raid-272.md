# #272　原地图对局负载与模板回收

2026-12-14，Apple M4 Max，macOS，Zulu 25，Node 24.12.0，Mineflayer 4.39.0，Minestom 2026.05.17-1.21.11。比较 #264 合并点 `1894210f` 与 `e585c3f3`。每版三个独立 JVM，表内各列取三轮中位数。[原始分轮数据及汇总](raid-272.json)含 jar 指纹和 JVM 参数。

**最明显的收益是空闲模板能恢复到预热规模。** 8 人离局后继续留在大厅，三个原图模板和大厅的区块总数原来一直维持在 1,833–1,850 个，改后约 6.1 秒回到 501 个。最后单独执行一次 GC 后，已用堆从 49.61 降到 32.15 MiB，进程 RSS 从 427.36 降到 410.00 MiB。进程还保留了 JVM 已提交的内存。

## 进程与 tick

| 8 人场景 | 局内实体 | 平均 RSS MiB，前 → 后 | CPU %，前 → 后 | tick p95 ms，前 → 后 |
| --- | ---: | ---: | ---: | ---: |
| 开局前大厅，5 秒 | 0 | 346.28 → 342.96 | 7.80 → 7.99 | 0.48 → 0.39 |
| 锈港一局，10 秒 | 234 | 391.09 → 388.67 | 9.50 → 11.90 | 0.90 → 0.86 |
| 三图四局，10 秒 | 750 | 410.35 → 391.70 | 9.00 → 8.60 | 0.96 → 0.92 |
| 重开四局，10 秒 | 750 | 418.85 → 392.36 | 8.20 → 9.00 | 0.94 → 0.70 |
| 最后离局后的大厅，15 秒，含回收 | 0 | 425.26 → 404.48 | 4.93 → 7.00 | 0.24 → 0.53 |

**CPU 没有稳定下降。** 空闲回收需要重新读取预热区块并移除旧分区，15 秒窗口中最长 tick 的中位数从 0.47 升到 5.40 ms，优化版三轮最慢一次为 6.41 ms。单看最后 5 秒，tick p95 为 0.235 → 0.248 ms。并发重开阶段的 p95 从 0.94 降到 0.70 ms，三轮范围分别为 0.92–1.59 和 0.67–0.86 ms。短窗口受 JIT、GC 和同机其他任务影响，不能据此推算长期容量。

`ps` 每秒仅采样本轮服务端 Java PID，RSS 取窗口均值，CPU 用累计用户态和内核态 CPU 时间增量除以实时时长，100% 表示占满一个逻辑核。`ServerTickMonitorEvent` 给出服务器 tick 的执行毫秒数，不含等下一 tick 的时间。每个窗口按最近秩计算 p95，局内每轮约 200 个样本。开始计时前等最后一名玩家到达后再等 1.5 秒。探针逐 tick 核对在线人数、局内人数、注册对局与父模板引用数。区块只统计父容器一次。

## 开局与离局

| 场景 | 服务端开局 ms | 客户端含匹配等待 ms | 开局窗口最长 tick ms | 离局至回收 ms |
| --- | ---: | ---: | ---: | ---: |
| 四队满员同局 | 149.62 → 149.30 | 334.90 → 317.89 | 16.08 → 16.08 | 301.45 → 326.43 |
| 四池首次并发 | 101.17 → 100.03 | 2373.66 → 2398.02 | 10.74 → 11.37 | 361.37 → 339.92 |
| 四池再次并发 | 100.26 → 100.28 | 2388.68 → 2391.91 | 6.44 → 6.42 | 351.18 → 360.08 |

- 服务端开局从 `InstanceRegisterEvent` 到该局最后一个 `PlayerSpawnEvent`，并发取最慢的一局。注册前的模板准备、网络和客户端绘制均不在这个数内。客户端计时从发排队指令到八人都收到行动简报，包括排队、档案写入和传送，脚本轮询间隔为 25 ms。
- 8 个原版协议账号组成 4 个双人队。首先排锈港普通，随后各队分排锈港普通、锈港机密、赤渊绝密、试验场普通，再重复一次。满员直接开局，单队池使用相同的 2 秒匹配等待。每轮共开 9 局。地图、出生点、视距 8、实体数量、档案读写以及物资箱生成逻辑保持一致。
- 局内每 0.5 秒交替按前进和后退，受实际地形碰撞约束。最后八人同时 `/cv leave`，等所有人收到放弃提示且所有实例注销。三轮均确认在线 8、活动对局 0、保留席位 0。**负载窗口覆盖开局、移动和离局。** 箱内物资按首次搜索生成，计时窗口没有主动搜箱、实战 AI、战斗、资源包下载或代理转发。另用内置试验场验证搜箱、撤离入库、放弃和重启读档，功能测试不计入性能数据。

## 定位与处理

1. 另选前后各一轮录制 JFR `profile`，不混入计时表。`Entity.tick` 栈下分配采样权重合计约 195.99 → 33.64 MiB，其中 `Entity.movementTick` 为 161.09 → 9.22 MiB。四局的 750 个实体含 8 名玩家和 742 个箱子交互体及模型。Minestom 的 `Entity.tick` 即使关闭重力也会走运动求解。固定箱体现在跳过移动积分和方块接触，保留点击范围、显示、调度和观察者同步。采样权重估计整轮分配量，父子栈有重叠，不能当作常驻内存相加。
2. `InstanceManager` 注册共享实例时会再次提交已有区块，`ThreadDispatcherImpl.processLoadedPartition` 会按分区去重。没有证据表明同一地形被按对局数重复 tick，所以没有改调度器。`TickSchedulerThread.waitUntilNextTick` 在前后两轮分别占 142、150 个执行采样，进程 CPU 包含这部分等待成本。
3. 按各图 `bounds` 的闭区间限制玩家下一步位置，保留边缘正常视距。无矩形的大堂和旧图禁止走入整列为空的区块。此限制作用于玩家移动，服务端主动加载和传送仍须自行选用有效坐标。测试覆盖同一区块内越过边界、负坐标、空区块及原图出生点。
4. 最后一局退出且在途加载结束后，父模板等待 100 tick。仍有探索区块时，异步准备只含原出生点、常驻撤离点和箱体区块的替代模板，检查落点后在 tick 线程切换。预热中若重开，原模板继续服务。每个退休模板每 tick 最多卸载 32 个区块，最后注销整个容器，连同 `EntityTrackerImpl` 的区块观察者缓存一起释放。回收期间两代会短暂共存。未在仍被任意对局引用的模板上逐块驱逐。两次并发测试之间的间隔短于 5 秒，重开测的是热缓存。测试另覆盖预热期间重开和回收后重新打开。

## 复跑

在独立 Git worktree 根目录准备一份 `build/world-content`，包含三张原图的 `maps/` 和含大厅的 `templates/`。可复制已有的只读导出，或使用项目的 `tools/minestom/export_maps.py`。安装 JDK 25、Node、Python 3 和 `lsof`。每次运行仅启动本 worktree 的独立 Minestom，默认 26190，可指定 `PORT=26191`。端口已占用会退出。`build/baseline-lib` 已备好时可跳过基线构建。

```bash
# 在本 worktree 的 build 下从 git 对象构建原版基线，不切换分支。
mkdir -p build/baseline-src
git archive 1894210f | tar -x -C build/baseline-src
(cd build/baseline-src && ./gradlew :platform:minestom:installDist)
cp -R build/baseline-src/platform/minestom/build/install/craftov/lib build/baseline-lib
./gradlew :platform:minestom:installDist :platform:minestom:test
(cd tools/bot && npm ci --ignore-scripts --no-audit --no-fund)
for version in before after; do
  for round in 1 2 3; do node tools/minestom/perf/run.js "$version" || exit 1; done
done
```

每轮打印独立的 `build/raid-…` 目录。将本次六个目录作为参数传给 `python3 tools/minestom/perf/report.py`，输出 JSON。每个目录里的 `report.json` 是该轮汇总，`server.log` 含每 tick 数值、开局、入局与注销记录。GC 只在全部计时结束后用 `jcmd` 对本轮 PID 执行一次。

```bash
# 单独采样，分别使用 before、after。将 run_dir 设为刚输出的目录。
PROFILE=1 node tools/minestom/perf/run.js after
"$JAVA_HOME/bin/jfr" print --events jdk.ObjectAllocationSample,jdk.ExecutionSample \
  --stack-depth 24 --json "$run_dir/sample.jfr" | python3 tools/minestom/perf/profile.py
```
