# #321　8 人对局的地图加载与内存分配

**五轮对照中，每轮 JVM 累计堆分配中位数从 298.50 MiB 降至 251.29 MiB，减少 47.21 MiB（15.8%）。** 收益集中在读取原图外围的未完成区块。五次优化版的累计分配量为 250.00–254.13 MiB，五次基线为 297.62–301.59 MiB。进程 CPU 时间和 GC 后常驻内存变化小，未观察到 100 倍提速或容量提升。

[逐轮报告和中位数](raid-321.json) · [样本取舍、JFR 调用栈、构建指纹和回归结果](raid-321-evidence.json)

| 每次启动一个全新服务端，5 轮中位数 | 基线 | 优化 | 变化 |
| --- | ---: | ---: | ---: |
| 锈港同局开局分配，MiB | 71.26 | 50.77 | −28.8% |
| 三图四局开局分配，MiB | 62.07 | 37.24 | −40.0% |
| 重开四局开局分配，MiB | 7.51 | 7.18 | −4.4% |
| 全程累计堆分配，MiB | 298.50 | 251.29 | −15.8% |
| 全程服务端 CPU 时间，秒 | 9.61 | 9.56 | −0.5% |
| 全程墙钟时长，秒 | 64.74 | 64.49 | −0.4% |
| GC 后存活堆，MiB | 34.24 | 33.91 | −1.0% |
| GC 后 RSS，MiB | 429.72 | 424.58 | −1.2% |
| 回到预热区块数，ms | 6099 | 6099 | 相同 |

| 阶段，基线 → 优化 | 开局最长 tick，ms | 阶段 tick p95，ms | CPU，单核 % | 平均 RSS，MiB | 入局，ms |
| --- | ---: | ---: | ---: | ---: | ---: |
| 大厅 | — | 0.83 → 1.01 | 8.19 → 8.80 | 350.80 → 348.98 | — |
| 锈港同局 | 31.68 → 20.74 | 2.06 → 2.31 | 15.30 → 14.40 | 398.34 → 399.25 | 152.17 → 151.88 |
| 三图四局 | 14.15 → 11.50 | 2.02 → 1.04 | 9.59 → 9.80 | 410.15 → 403.59 | 100.58 → 101.03 |
| 重开四局 | 12.33 → 6.60 | 0.97 → 1.24 | 9.60 → 10.40 | 428.24 → 404.31 | 100.54 → 100.64 |
| 回收窗口 | — | 0.60 → 1.01 | 6.20 → 7.46 | 428.61 → 417.68 | — |

**波动与限制。** 前三个合格样本的全程 CPU 时间中位数为 8.95 → 9.60 秒（+7.3%），因此两边各追加两轮，并保留全部合格数据。五轮 CPU 时间范围分别是 8.78–10.90 和 8.58–9.84 秒。锈港同局、重开四局及回收窗口的 tick p95 有上升，三图四局的 p95 有下降。两端都维持约 20 TPS，所有计时轮均未出现超过 50 ms 的服务端 tick。短窗口、随机生成、夜局差异和同机调度会影响结果，无法据此断言 CPU、常驻内存或长期尾延迟稳定改善。

正式计时从 16 次尝试中得到基线和优化版各 5 次完整运行。按时间顺序为基线、基线、优化、基线、优化、优化、优化、基线、基线、优化。原脚本要求每个局内阶段都看见守卫，不能关闭此断言来凑样本。两端各有 3 次未满足该条件，保留失败窗口记录。5 次在夜间锈港同局中断，1 次在含 2 个夜局的并发阶段中断。合格样本中基线共 8 个夜局，优化版 7 个，各阶段可见守卫 1–9 个。全部 90 局均注销，240 人次入局，每轮最终在线 8 人、活动局和保留席位各 0，最后 100 tick 均为 501 个预热区块，静止箱体的稳定期位置更新仍为 0。

## 测量条件

2026-12-14，Apple M4 Max、macOS 27.2.1、Zulu 25、Node 24.12.0、Mineflayer 4.39.0。基线为 `83ac7e534`，候选服务端为 `1c69f7994`，两端均使用 `336a5ba93` 的观测代码。所有客户端、服务端及数据都在本机。端口仅监听 `127.0.0.1`，每次只启动一个被测 JVM，脚本核对监听 PID。每轮重新播种档案，使用同一批原图导出、G1、`-Xms256m -Xmx1536m` 和 1.21.11 客户端。没有改动视距、tick 频率、生成密度、预热规模、区块回收规则、事件或网络同步策略。

沿用 [#288 的对局脚本](raid-288.md)。8 个协议客户端组成四个双人队，客户端视距为 8。先在锈港常规同局，再分别进入锈港常规、锈港机密、赤渊绝密、试验场常规四局，最后重开同样四局。通过仓库窗口补充物品，每阶段 8 人交替前进和后退 10 秒，每次放弃后核对活动局和席位清零。每个 JVM 共 24 人次、9 局。脚本覆盖真实匹配、区块传输、守卫、移动、结算和回收，未模拟持续交战、搜箱、高延迟网络或客户端渲染。首轮与 #288 的历史结果有版本及玩法差异，本文只比较本次同探针对照。

- `RaidProbe` 从第一条 tick 到最后一个 15 秒回收窗口结束记录 JVM `ThreadMXBean.getTotalThreadAllocatedBytes` 和 `OperatingSystemMXBean.getProcessCpuTime` 的差。包含登录、转场、开局、移动、回城和回收，排除进程启动、强制 GC、关服和 Node 客户端。分配量是整个区间创建的堆对象字节数估计，许多对象很快被回收。每秒采样的进程 RSS 和 GC 后存活堆另列。
- 开局窗口从发出排队指令到八人收到简报，分配量取覆盖窗口的服务端 tick 计数器差，存在 tick 边界误差。入局用时从实例注册到最后一人进入，多局取最慢实例。局内 CPU 按 `ps` 进程时间差除以墙钟时长，100% 表示一个逻辑核。tick p95 按各阶段单轮的 tick 用时计算，汇总再取各轮中位数。
- 原 `report.py` 在最后一次注销后遇到第一条名单就截止。当前脚本在注销后和回收窗口结束后各查一次名单，现取强制 GC 前的最后一条名单。保留至少 290 tick 的窗口和最后 100 tick 预热规模检查，并核对 9 次注册、24 次入局、9 次注销、回收期在线数和实例引用。不同探针版本、重复目录、带 JFR 或报价检查的运行不混入正式计时。

## 热点和改动

先用 JFR 定位到 `Terrain.loadChunk` 中的 NBT 解码。导出的地图边缘保留了 Paper 尚未生成完成的区块。原逻辑为每块建立完整的 NBT 对象树，稍后才据根 `Status` 丢弃非 `minecraft:full` 的内容。`RegionTags` 在每个地图来源内保留至多 16 份已确认未完成区块的字节样本，样本总长上限 128 KiB。它不保存实际区块、玩家、实例或完整可玩地形。

小于等于 512 字节的 zlib 记录尝试在 8 KiB 内解压。仅跳过无名根复合标签开头的整数、长整数和空列表，例如坐标和空的更新列表。任何可能的字符串 `Status` 都在剩余字节中。只有这些字节与已由原读取器完整解析过的未完成区块逐字节相同时才能省去建树。数组长度只用于选择槽位，碰撞时仍比对完整内容。大记录、其他编码、解压失败或不识别的头部走原有的有界读取器。并发替换用原子引用发布不可变副本。没有跨玩家复用可变状态。

另启两个 JVM 录制 JFR，使用同一 `profile.jfc` 加 2 ms 执行采样和文件读取事件，排除第一条 tick 前的启动阶段。下表是同一调用栈内的分配采样权重，父子栈重叠，不能相加。采样受线程与时间点影响，每版各一次，仅用于归因。

| 调用栈 | 基线 MiB | 优化 MiB | 执行样本数，基线 → 优化 |
| --- | ---: | ---: | ---: |
| `Terrain.loadChunk` | 128.90 | 100.10 | 30 → 23 |
| `BinaryTagReaderImpl.read` | 96.28 | 52.98 | 23 → 8 |
| `Terrain.decode` | 20.73 | 19.68 | 4 → 7 |
| `PlayerSocketConnection.flushSync` | 43.77 | 43.84 | 71 → 71 |

`TickSchedulerThread.waitUntilNextTick` 两轮各有 706 个执行采样。修改调度等待可能改变服务端节拍，故保持 Minestom 原行为。地形热加载优化对已经加载完成的场景帮助有限。

## 独立校验

`check-terrain.sh` 每次先同步执行 `./gradlew --offline --rerun-tasks :platform:minestom:installDist`。基线加载器取自 `83ac7e534`，编译时仅改类名。检查器从 JVM 实际加载的 `Terrain.class` 找到候选 JAR，核对它与本次 `build/libs/minestom.jar` 的 SHA-256 一致，并检查候选 JAR、加载器类的指纹分别与基线不同。本次复核得到的候选 JAR 指纹与五轮计时中记录的 `56714d50…0758a801` 一致。后续重建其他版本时会输出实际指纹供对照。

比较前按[证据文件](raid-321-evidence.json)核对模板集合、文件数及输入清单 SHA-256。本次固定输入包括 4 份地图定义和 20 个区域文件。检查器只遍历通过摘要校验的区域清单，在同一无监听 JVM 中逐块编码 `ChunkDataPacket` 并用 `Arrays.mismatch` 比较，最后按模板核对实际覆盖的区块数。大厅 2,209 个、赤渊 1,296 个、试验场 930 个、锈港 1,521 个、训练场 783 个。共 6,739 个区块、14,688,194 字节全部一致，涵盖方块、群系、高度图、光照和方块实体。

复核时在隔离目录将旧基线 JAR 放入 `installDist`，入口脚本成功重建候选。另用临时副本分别测试 7 种异常，分别为直接加载基线、加载与新构建不符的旧包、重新打包的基线加载器、缺失整个锈港模板、缺失单个区域、同名替换区域以及修改地图定义。七项均以对应的错误退出，没有报告全图一致。

`RegionTagsTest` 检查相同长度的不同状态、嵌套同名标签、并发读取、超长解压输出、多种压缩格式和截断数据。Core 30、Storage 32、Minestom 316 项测试通过，零跳过，Paper `:jar` 编译通过。

另用 `CHECK_ADMISSION=1` 单独跑优化版一次，三阶段共 24 人次均核对报价、部署记录、扣费、零保费和最终余额。这轮和 JFR 轮均未混入计时。测试数据保存在工作区 `build/` 下。提交的证据包含分轮记录、失败阶段、JFR 栈汇总与校验值，未提交含临时账号和进程信息的原始日志、JFR 二进制或地图数据。输入指纹按相对路径排序，对 `build/world-content` 下每个 `.yml` 和 `.mca` 拼接 `路径 空格 文件SHA256 换行`，再做一次 SHA-256。

## 本地复跑

在独立 Git 工作树根目录执行，准备 `build/world-content` 的地图和模板。以下基线命令适用于还没有 `build/base-src` 和 `build/baseline-lib` 的目录。若已有基线，先与 [分轮数据](raid-321.json) 中的 `jar` 指纹核对。两次构建使用相同的 JDK 和 Gradle 依赖。

```bash
mkdir build/base-src
git archive 83ac7e534 | tar -x -C build/base-src
(cd build/base-src && ./gradlew --offline :platform:minestom:installDist)
cp -R build/base-src/platform/minestom/build/install/craftov/lib build/baseline-lib
./gradlew --offline :core:test :storage:test :platform:minestom:test :platform:minestom:installDist :jar
(cd tools/bot && npm ci --offline --ignore-scripts --no-audit --no-fund)
bash tools/minestom/perf/check-terrain.sh
```

如需同时复测检查器的拒绝路径，准备好上述 `build/baseline-lib` 后执行 `python3 -B tools/minestom/perf/test-terrain-check.py`。脚本先重建候选并做一次完整比对，再在 `build/` 的临时目录运行反例。检查器绑定 #321 的原始输入清单，地图重新导出后若摘要改变，应先核对差异并单独记录新基准。

使用本次顺序串行运行。仅当脚本明确报 `had no visible guards` 时，在同一位置重试并保留失败日志。每个成功目录只传一次给 `report.py`。脚本会拒绝使用已占用的监听端口。

```bash
set -e
out=$(mktemp -d "$PWD/build/rounds-XXXXXX")
for build in before before after before after after after before before after; do
  if [ "$build" = before ]; then port=26215; else port=26216; fi
  while true; do
    log=$(mktemp "$out/attempt-XXXXXX")
    if PORT=$port node tools/minestom/perf/run.js "$build" > "$log" 2>&1; then
      head -1 "$log" | sed 's/ [0-9]*$//' >> "$out/accepted"
      break
    fi
    grep 'had no visible guards' "$log" || { cat "$log"; exit 1; }
  done
done
python3 -c 'import subprocess,sys; subprocess.run(["python3","tools/minestom/perf/report.py",*open(sys.argv[1]).read().splitlines()],check=True)' "$out/accepted" > "$out/results.json"
PORT=26191 CHECK_ADMISSION=1 node tools/minestom/perf/run.js after
```

JFR 另行串行录制，取每次 `run.js` 首行的目录传给 `profile.py`。如遇无守卫样本，重新录制该版本。

```bash
export JAVA_HOME=$(/usr/libexec/java_home -v 25)
"$JAVA_HOME/bin/jfr" configure --input "$JAVA_HOME/lib/jfr/profile.jfc" --output build/ticks.jfc \
  'jdk.ExecutionSample#period=2ms' 'jdk.FileRead#threshold=0ms' \
  'jdk.FileRead#enabled=true' 'jdk.FileRead#stackTrace=true'
PORT=26190 PROFILE=build/ticks.jfc node tools/minestom/perf/run.js before
PORT=26191 PROFILE=build/ticks.jfc node tools/minestom/perf/run.js after
"$JAVA_HOME/bin/jfr" print --events jdk.ExecutionSample,jdk.ObjectAllocationSample,jdk.FileRead \
  --stack-depth 40 --json "$run_dir/sample.jfr" | python3 tools/minestom/perf/profile.py "$run_dir/server.log"
```
