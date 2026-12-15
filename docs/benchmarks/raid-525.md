# 八人多局的调度等待与进程 CPU（#525）

2026-12-15 在 macOS 27.2.1 arm64、Zulu JDK 25、Node 25.8.0 下，用 [#321 的八人流程](raid-321.md) 对照 `7a12ad639a6a` 和 `ef21b1595`。**进程 CPU 时间中位数下降 15.2%，估算的开刻间隔 p99 增加 0.55 ms。** 未观察到常驻内存或累计分配量下降。[六轮计时原始汇总](raid-525.json)和[最终候选同包验证](raid-525-check.json)独立保存。

## 定位

在同一份本地导出地图上运行[八人探针](../../tools/minestom/perf/run.js)。使用 `PACING=1 SPAWN_SEED=96488 PROFILE=1 CHECK_ADMISSION=1` 录制 JFR。分析时只取第一条 `tick` 之后的 `jdk.ExecutionSample` 和 `jdk.ObjectAllocationSample`。基线的 `TickSchedulerThread.waitUntilNextTick` 出现在 158 个执行样本中。该轮计时段约 65 秒，调度线程本身消耗 2.62 秒 CPU。优化版另一次 JFR 联测中 `TickPacer.awaitNext` 出现在 2 个执行样本中，调度线程使用 0.77 秒 CPU。两轮执行样本总数分别为 262 和 145，采样用来定位，正式对照使用进程及线程的 CPU 时间计数器。

核对本树固定的 Minestom `2026.05.17-1.21.11`。在 macOS 上，原调度器反复休眠剩余整毫秒的一半，最后不足 2 ms 的时间循环读取单调时钟。每秒 20 刻，每刻的这段等待都可能耗用 CPU。分配采样中更显眼的地形读取、数据包编码不在此次改动范围内。

[TickPacer](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/TickPacer.java) 按相同顺序启动 Minestom 进程和调度分发器，在一个同名 `MinestomThread` 上调用原 `ServerProcess.ticker()`。每次等待预留剩余时间的八分之一或 100 微秒中较大的值，使用 `LockSupport.parkNanos`，每次醒来重新核对绝对截止时间。最后 100 微秒以内才短暂自旋。下一刻的截止时间仍从前一个截止时间推进，短暂超时按原节拍追赶，超过 `SERVER_MAX_TICK_CATCH_UP` 才重新定基准。没有更改 TPS、视距、AI、地图、发包或玩家流程。

最终候选 `c9b5ff857` 仅在 macOS 默认启用。Linux 默认保留原版，显式传 `-Dcraftov.paced-tick-scheduler=true` 可以试用。macOS 也可传 `-Dcraftov.paced-tick-scheduler=false` 禁用。`-Dcraftov.stock-tick-scheduler=true` 优先级最高，两项都为 `true` 时仍调用原版 `MinecraftServer.start`。其他平台保持原版。启动后检查 `Craftov tick scheduler=stock tps=20` 或 `Craftov tick scheduler=paced tps=20`。Minestom 升级时要重新核对启动顺序、线程类型、异常处理和追赶语义。此处仅实测 macOS。

## 计量口径

- 每轮单独启动服务进程和八个临时离线账号，四支双人队。先在锈港同局，再把八人分到三图四局，最后重开四局。三段各移动 10 秒，结束后观察回收 15 秒。每轮应有 9 次开局、24 次入场和 9 次关局，最后 100 刻应恢复到预热区块数。两版都要求每段可见守卫，原有判定失败时记录原因并重跑该组。固定种子只影响本地出生组，保留随机夜场、守卫及其他事件。
- 所有正式轮关闭 JFR 和额外报价校验，JVM 同为 G1、`-Xms256m -Xmx1536m`，客户端视距 8，服务端保持原探针默认。时间从启动就绪后的首个探针刻到回收观察结束，含登录、切图、结算和实例释放，排除 JVM 启动与末尾的 `jcmd GC.run`。
- 进程 CPU 秒为 `OperatingSystemMXBean.getProcessCpuTime()` 差值，包含编译、GC 和网络线程。调度线程 CPU 秒为同步刻监视回调中的 `ThreadMXBean.getCurrentThreadCpuTime()` 差值，已包含在进程 CPU 中。每刻 CPU 按观察到的刻间隔数归一化。
- 各阶段 RSS 是每秒从服务进程 `ps` 采样的平均值，另列强制 GC 后 RSS 与存活堆。累计分配来自 JVM 全线程分配计数器，包含可回收的短命对象，不能直接推算 RSS。
- `interval*` 是相邻 `ServerTickMonitorEvent` 回调的单调时间间隔，包含每刻工作量差异。`estimatedStart*` 用回调时刻减去 Minestom 的本刻耗时估计开始时刻，再计算间隔。估算含事件分发误差。长刻统计基于 Minestom 报告的工作耗时。各轮先算分位数，再取同版各轮中位数。

## 六轮正式计时

按基线、优化、优化、基线、基线、优化串行执行。六轮有效样本共 54 局、144 人次。基线第一轮之前另有 3 次未达到可见守卫要求，其中锈港同局两次，三图四局一次，均按原探针判失败后重试。初次无固定出生种子的 JFR 定位也遇到一次同类失败。未剔除有效轮内的慢刻。六轮每版的夜场数分别为 5 和 3，出生位置受控，局内随机事件没有固定。

| 每版三轮中位数 | 基线 | 优化 |
| --- | ---: | ---: |
| 计时段，秒 | 65.45 | 65.45 |
| 进程 CPU，秒 | 8.50 | 7.21 |
| 调度线程 CPU，秒 | 2.46 | 0.72 |
| 每刻进程 CPU，ms | 6.489 | 5.508 |
| 实际 TPS | 20.001 | 20.001 |
| 估算开刻间隔 p01 / p50 / p99，ms | 49.983 / 50.000 / 50.019 | 49.419 / 50.001 / 50.569 |
| 刻末回调间隔 p99，ms | 54.27 | 54.73 |
| 重开四局移动阶段刻耗时 p95，ms | 1.21 | 1.47 |
| 三图四局移动阶段平均 RSS，MiB | 411.08 | 409.95 |
| 重开四局移动阶段平均 RSS，MiB | 431.26 | 435.93 |
| 强制 GC 后 RSS，MiB | 435.72 | 438.63 |
| 强制 GC 后存活堆，MiB | 35.21 | 35.44 |
| JVM 累计分配，MiB | 261.27 | 264.43 |

进程 CPU 三轮分别为 8.50、8.97、8.36 秒与 6.88、7.21、7.61 秒。调度线程中位数下降 70.7%。节拍代价表现为开刻时间更分散，刻末回调 p99 增加 0.46 ms。基线第一轮有两次工作耗时超过 50 ms，其余五轮均为零。三次重复无法证明长期尾延迟、手感或 GC 停顿改善。宿主调度、夜场和玩家可见范围仍影响个别轮次。

## 最终候选验证

在增加平台开关和启动日志之后，两次使用相同的 `minestom.jar`，SHA-256 为 `850c713c3dfc6378acc96a5ed68c0170bede70d7452dbd7aec99e97eec2e8924`。两次均传 `-Dcraftov.paced-tick-scheduler=true`，原版验证额外加 `-Dcraftov.stock-tick-scheduler=true`。启动日志分别确认 `stock`、`paced`，默认开关另做了一次 macOS 启停验证，选择 `paced`。

两条路径分别完成 9 局、24 人次。逐人核对报价、入场费、部署标记及结算余额，结算后无残留席位，预热区块数恢复到 507，服务退出码 0，回环端口释放。两轮实际 TPS 都为 20.001。原版、优化版进程 CPU 分别为 8.60、6.84 秒，估算开刻间隔 p99 为 50.011、51.563 ms，刻末回调间隔 p99 为 53.63、58.78 ms。两轮各一次且包含额外的业务校验，单列结果，不并入前六轮。最终全量 JVM 测试通过 984 项（核心 35、存储 120、Minestom 829），另通过 4 项报告脚本测试。

## 本地复跑

准备 `build/world-content`、JDK 25 的 `java`、`javac`、`jcmd`、`jfr`，以及 `lsof`、Python 3、Node、已缓存的 Gradle 和 npm 依赖。本次内容摘要 `b5f2b084819b3822b42212144b0735a9ec42ede5782176661029578591b98234`，按相对文件名排序，将 UTF-8 路径、零字节和文件内容依次送入 SHA-256。在已建的独立检出运行下列命令。

```bash
npm ci --offline --ignore-scripts --no-audit --no-fund --prefix tools/bot
export JAVA_TOOL_OPTIONS=-Djava.awt.headless=true
./gradlew --offline --no-daemon --max-workers=2 :core:test :storage:test :platform:minestom:test :platform:minestom:installDist
python3 -B tools/minestom/perf/test-pacing.py
export PORT=26985 SPAWN_SEED=96488
CHECK_ADMISSION=1 SCHEDULER_TRIAL=1 node tools/minestom/perf/run.js before
CHECK_ADMISSION=1 SCHEDULER_TRIAL=1 node tools/minestom/perf/run.js after
```

把上面两轮首行输出的临时目录交给 `python3 -B tools/minestom/perf/report.py --scheduler-check 原版目录 优化目录`。Linux 做同包正式对照时，保留 `SCHEDULER_TRIAL=1`，去掉 `CHECK_ADMISSION`，按前述顺序每组至少三轮，再使用不带 `--scheduler-check` 的报告脚本。脚本检查启动日志选择、同一 JAR、同一种子和除原版覆盖开关外完全相同的 JVM 参数。Linux 尚未实测，请同时检查节拍分布。

复现最初的跨版本计时可用本地 Git 对象解出构建所需源码。下例要求 `build/baseline-lib` 尚不存在，避免与其他基线混用。用同样步骤构建 `ef21b1595` 可核对其 JAR，最终候选在 macOS 仍使用相同的等待算法。

```bash
set -euo pipefail
base=7a12ad639a6ad644e52a674375419b8f618f1093
src=$(mktemp -d "$PWD/build/525-source-XXXXXX")
git archive "$base" gradle gradlew gradle.properties settings.gradle.kts build.gradle.kts core storage platform src/main/resources/{config.yml,items.yml,loot.yml,skins.yml,ui} | tar -xf - -C "$src"
./gradlew -p "$src" --offline --no-daemon --max-workers=2 :platform:minestom:installDist
test ! -e build/baseline-lib
cp -R "$src/platform/minestom/build/install/craftov/lib" build/baseline-lib
PACING=1 node tools/minestom/perf/run.js before
PACING=1 node tools/minestom/perf/run.js after
```

按前述顺序补齐六轮，逐个记录输出目录。确认监听 PID 属于本次启动的进程。仅在 `had no visible guards` 时保留失败原因并重跑该组。将有效目录依序传给 `python3 -B tools/minestom/perf/report.py`。另做采样轮时加 `PROFILE=1 CHECK_ADMISSION=1`，使用 `jfr print --json --events jdk.ObjectAllocationSample,jdk.ExecutionSample --stack-depth 64 目录/sample.jfr | python3 -B tools/minestom/perf/profile.py 目录/server.log`。原始录制和临时账号日志只留在本地。
