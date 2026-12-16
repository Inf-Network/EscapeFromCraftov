# 1.9.8 配套服务端的八人两局复测（#761）

八名玩家分成两局移动时，Paper 和 Minestom 的常驻内存（RSS）分别为 2,336.75 MiB 和 438.18 MiB，下降 81.25%。进程 CPU 占用分别为 39.03% 和 12.03%，下降 69.18%。按三轮中位数计算，Paper 的 RSS 和 CPU 占用分别是 Minestom 的 5.33 倍和 3.24 倍。两端都维持约 20 TPS。百倍目标尚未实现。

## 同机测量

2026 年 12 月 16 日，使用 `50dd16ef95a6`，Minestom 程序与当日 `craftov-test` 部署文件的 SHA-256 同为 `82b4db21869ca1c438999bc8adac0b7f152c8760d7b7f57f5df193c7b490be3b`。Paper 1.21.11 build 133 使用同一提交构建的旧版插件，以及 CraftEngine 26.9.2 和 BetterHud 2.2.0-SNAPSHOT-449。独立进程依次运行，每对共用八个随机离线角色。每轮每秒读取进程 RSS，取窗口内均值。CPU 时间差除以实际经过时间，100% 对应一个逻辑核。下表分别取每端三轮的中位数。

| 窗口 | Paper RSS（MiB） | Minestom RSS（MiB） | Paper CPU | Minestom CPU |
| --- | ---: | ---: | ---: | ---: |
| 空服 10 秒 | 2,274.34 | 415.11 | 8.49% | 1.40% |
| 机库 30 秒 | 2,322.50 | 427.78 | 29.06% | 5.57% |
| 两局移动 30 秒 | 2,336.75 | 438.18 | 39.03% | 12.03% |

## 每轮负载核对

每个移动窗口分三段，每段 10 秒。按玩家分别计数，只有同一标题中同时带生命、手持和准星图层才计为一次。六轮包含 144 个玩家时段。每人每段最小值取本轮 24 个计数中的最小值。

| 配对 | 进程 | RSS（MiB） | CPU | 游戏刻 | 局内玩家刻 | 人均移动（格） | 平均实体数 | 完整标题数 | 每人每段最小值 |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 1 | paper | 2,336.75 | 37.53% | 600 | 4800 | 101.016 | 181.0 | 2409 | 100 |
| 1 | minestom | 440.25 | 12.03% | 600 | 4800 | 101.015 | 164.0 | 970 | 33 |
| 2 | minestom | 436.42 | 12.27% | 600 | 4800 | 101.013 | 164.0 | 986 | 29 |
| 2 | paper | 2,278.01 | 39.63% | 600 | 4800 | 101.008 | 179.0 | 2410 | 100 |
| 3 | paper | 2,392.12 | 39.03% | 600 | 4800 | 101.137 | 179.0 | 2416 | 100 |
| 3 | minestom | 438.18 | 10.47% | 600 | 4800 | 101.205 | 164.0 | 1056 | 27 |

六轮每轮都记录到 600 个游戏刻和 4,800 个局内玩家刻。每人累计水平移动约 101 格，`tiny` 和 `jumps` 均为零。最大输入时序误差为 12 ms，最大 JVM 时钟偏差为 1.717 ms，窗口时长与 `ps` 采样时长的最大偏差为 0.75 ms。144 个玩家时段均收到完整标题，最低为每 10 秒 27 次。Paper 的标题发送频率更高。仅凭这组计数无法判断画面是否等效。

Paper 各轮在开始移动前分别记录了 70、69、70 条 `moved too quickly` 警告。正式移动窗口内两端均无此类警告，未发现 BetterHud 罗盘警告。网络隔离期间，Paper 每轮有 4 次外部公钥或版本查询失败。

## 测试范围与局限

在同一台 macOS arm64 机器上，两端均使用 Java 25、G1、`-Xms512m -Xmx4096m`、视距 6、相同的 24 个地形与地图文件，以及 SHA-1 为 `afb44bcd178975815b37ce43fd02200d736357f7` 的资源包。测试使用 Node v24.12.0 和 Mineflayer 4.39.0，仅连接本机回环端口 26434 和 26435。八名模拟玩家进入两局，每局四人，在 30 秒内每隔 500 ms 同步切换前进与后退。

客户端使用原版 1.21.11 协议，模拟资源包回执，未开启 INF 增强 HUD。两端的 AI、实体数量和 HUD 发送频率仍有差异。测试没有覆盖图形渲染、真人长局、持续高频操作和长期内存变化，不能据此推算线上容量或吞吐量提升。

相较[前一次复测 #733](paired-733.md)，Minestom 在移动阶段的 RSS 从 443.58 MiB 降至 438.18 MiB，减少 5.40 MiB。CPU 占用从 11.47% 升至 12.03%，增加 0.56 个百分点。两次测量均未独占机器，程序、地图与资源包摘要有变化，无法将差异归因于某项改动。若将本次 Paper 移动阶段的 RSS 降至百分之一，目标为 23.37 MiB。Minestom 在空服阶段已占用 415.11 MiB。

## 计时异常与复测

共运行 14 次，其中 2 次计时超限，按整组或整对排除共 8 次。所有样本都沿用原校验阈值。

1. [首次六轮记录](paired-761-clock-rejected.json)及[逐刻轨迹](paired-761-clock-rejected.zip)中，第 3 次运行的 Minestom 在第 1,935 个采样刻首次超过时钟偏差限制，峰值为 11.535 ms，要求小于 10 ms。其局内窗口时长与 `ps` 采样时长之差为 −7.56 ms，绝对值超过 5 ms。整组六次排除。
2. 保留相同的空服种子和构建，重新运行完整六次。前两对通过，第三对 Paper 的机库窗口时长之差为 −6.49 ms。按 [#653 的整对复测方式](paired-653.md)排除这一对。[配对记录](paired-761-rejected.json)及[逐刻轨迹](paired-761-rejected.zip)保留了首次尝试，标记为 `status=rejected-pair`、`pair=3`、`attempt=1`。
3. 更换临时账号，按原顺序重测第三对。第二批的前两对与重测的第三对共同通过校验，构成正式样本。

## 离线复算

下载[正式数据](paired-761.json)和[六份逐刻轨迹](paired-761.zip)，与以上两组排除文件一同放在 `docs/benchmarks`。在仓库根目录执行以下命令。

```sh
python3 -B tools/minestom/perf/counts/report.py --graphics docs/benchmarks/paired-761.json
python3 -B tools/minestom/perf/counts/test_report.py docs/benchmarks/paired-761.json
python3 -B tools/minestom/perf/counts/check_rejected.py docs/benchmarks/paired-761-rejected.json docs/benchmarks/paired-761-clock-rejected.json
python3 -B tools/minestom/perf/counts/test_rejected.py
node --test tools/minestom/perf/graphic-title-test.js
```

重新测量时，按 [#456 复跑说明](paired-456.md#离线复算与复跑)在独立工作树准备空服、两端构建和相同资源包，再运行 `PAIRED_GRAPHICS=1 bash tools/minestom/perf/counts/run.sh`。
