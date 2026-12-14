# 八人多局的初始堆对照（#371）

2026-12-14 在 macOS arm64 上使用 `2c7aca929` 的同一份 Minestom 发行库。**初始堆从 128 MiB 降至 64 MiB 后，重新开四局时的进程平均 RSS 中位数减少 31.18 MiB（8.3%）**。进程 CPU 时间中位数增加 0.12 秒，样本范围重叠。两组全部计时轮次都没有超过 50 ms 的 tick。测试服保留 128 MiB，等待更长时间、更多人数的对照。

[十轮原始记录和统计](raid-371.json) 中 `before` 为 128 MiB，`after` 为 64 MiB。每轮启动新进程，运行约 65 秒。两组均使用 JDK 25、G1、最大堆 1024 MiB、区块视距 6，无图形界面。各轮启动八个独立假人、四支小队，依次经过大厅、锈港同局、三图四局、重新开四局和回收阶段。每轮共九局，24 次进入对局，回收后连续一百 tick 仅余预热的 365 个区块。两组各含 12 局夜场。

| 每组五轮的中位数 | 128 MiB | 64 MiB |
| --- | ---: | ---: |
| 大厅平均 RSS（MiB） | 350.15 | 320.53 |
| 锈港同局平均 RSS（MiB） | 360.29 | 333.70 |
| 三图四局平均 RSS（MiB） | 366.26 | 341.69 |
| 重开四局平均 RSS（MiB） | 376.61 | 345.43 |
| 回收阶段平均 RSS（MiB） | 377.38 | 346.07 |
| 强制 GC 后 RSS（MiB） | 340.05 | 328.66 |
| 强制 GC 后存活堆（MiB） | 32.63 | 31.29 |
| 全程累计堆分配（MiB） | 257.09 | 253.32 |
| JVM 进程 CPU 时间（秒） | 10.61 | 10.73 |
| 三图四局 tick p95（ms） | 2.70 | 3.04 |
| 每轮最长 tick（ms） | 38.365 | 28.893 |
| 实际 TPS | 20.003 | 20.003 |

进程 RSS 包含堆外内存和已触碰的堆页。累计分配量包含已经释放的对象，不能当作常驻内存。CPU 时间范围分别为 9.58–11.03 秒、10.07–11.27 秒。十轮中最长单次 tick 是 43.017 ms。仅测试回环主机及本地档案，未计共享代理、客户端、正式玩家库和整场 30 分钟行动。本轮没有同等功能的 Paper 对照，不能推算到百倍性能或内存目标。

## 样本和排除条件

按顺序取得的有效样本为 128、64、64、128、128、64、64、128、128、64 MiB。共尝试 14 次。第一次 64 MiB 前有一次、第四次 64 MiB 前有两次、第五次 128 MiB 前有一次未观察到同局守卫。四次都在 `same` 阶段失败，保留原断言并重试同组。两组按相同规则检查守卫、静态实体更新、在线人数、入局与关局次数、席位释放、区块回收及关服错误。报告限定同一服务端 JAR，启动器两组仅使用当前 `installDist` 的库目录。

另在较早的 `bf3c83c8c` 上用默认基准参数尝试过两种区块解码优化。复用空白分段时累计堆分配中位数从 285.02 降至 269.56 MiB，CPU 从 10.38 增至 11.13 秒。只复用解压缓冲区时分别为 283.91 MiB 和 11.33 秒。两版 6,739 个区块包均与参考逐字节一致，整体收益不足，均已撤回。此组试验和上表使用的堆参数、视距及主机代码不同，结果只作探索记录。

## 复跑

准备独立工作树、`build/world-content` 和 `tools/bot` 依赖。在仓库根目录执行以下命令，两组共用一份服务器。任一轮失败时先核对日志，保留失败原因。仅在缺失可见守卫时重试同组。

```sh
set -eu
./gradlew --offline :platform:minestom:installDist
out=$(mktemp -d "$PWD/build/heap-runs-XXXXXX")
for label in before after after before before after after before before after; do
  if [ "$label" = before ]; then port=26215; else port=26216; fi
  while true; do
    log=$(mktemp "$out/attempt-XXXXXX")
    if HEAP_TRIAL=1 PORT=$port node tools/minestom/perf/run.js "$label" > "$log" 2>&1; then
      head -1 "$log" | sed 's/ [0-9]*$//' >> "$out/accepted"
      break
    fi
    grep 'had no visible guards' "$log" || { cat "$log"; exit 1; }
  done
done
python3 -c 'import subprocess,sys; subprocess.run(["python3","tools/minestom/perf/report.py","--heap-trial",*open(sys.argv[1]).read().splitlines()],check=True)' "$out/accepted" > "$out/results.json"
```
