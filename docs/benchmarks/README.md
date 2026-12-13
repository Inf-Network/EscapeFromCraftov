# Paper 与 Minestom 大厅空闲负载基准（#259）

用同一套 Mineflayer 客户端，分别测量本机服务端 JVM 在空服和 8 人大厅静置时的开销。**Paper 加载完整插件，Minestom 运行迁移中的测试壳。** 两边都使用真实大厅，但区块处理、插件任务、资源包流程和 JVM 堆参数都不同。数据适合给各自实现留基线，不能据此推算完整迁移后的节省比例、对局容量或真人进服速度。

## 2026 年 12 月 14 日的样本（北京时间）

先跑 Paper，再跑 Minestom，各一次。RSS 单位为 MiB，表中给出均值和采样范围。CPU 为整个窗口内进程消耗的 CPU 时间占比，100% 表示持续占满一个逻辑核。

| 实现 | 大厅人数 | RSS 均值（最小–最大） | CPU |
| --- | ---: | ---: | ---: |
| Paper | 0 | 3033.38（3033.31–3033.52） | 5.27% |
| Paper | 8 | 3066.15（3063.78–3067.56） | 15.47% |
| Minestom 测试壳 | 0 | 329.95（327.89–330.25） | 2.93% |
| Minestom 测试壳 | 8 | 331.19（330.88–331.47） | 4.80% |

登录等待以毫秒计。每组 8 个新账号，给出中位数和最小至最大值。两列都从调用 `createBot` 前开始计时，包含本地客户端初始化和协议交互时间。`login` 指客户端收到进入游戏的登录包，`spawn` 指 Mineflayer 首次报告出生，均不保证地形、资源包或界面已就绪。

| 实现 | 到 `login` | 到首次 `spawn` |
| --- | ---: | ---: |
| Paper | 292.2（193.0–297.9） | 296.2（196.1–301.6） |
| Minestom 测试壳 | 142.5（116.4–156.6） | 147.3（122.0–164.1） |

### 测试条件

- 本机为 Apple M4 Max，16 个逻辑核，128 GiB 内存，macOS 27.2.1 arm64。客户端与服务端同机，直连 `127.0.0.1`，离线登录。Node.js 24.12.0、Mineflayer 4.39.0、Minecraft 1.21.11。客户端请求视距 8，保留默认物理模拟，不主动移动、不发指令、不进入对局。收到资源包请求只回复协议状态，不下载或渲染。
- [Paper 原始记录](paper.json) 从 01:23:24 开始，进程已运行 1 分 53 秒。Paper 1.21.11 build 132（`c5eb079`），Craftov 1.0.0（分支基线 `d0cd6afc`）、CraftEngine 26.9.2、BetterHud 2.2.0-SNAPSHOT-449。Zulu 25，`-Xms2G -Xmx4G -XX:+UseG1GC`。`craftov_lobby` 大厅，服务端报告视距 10，模拟距离 8，空服不暂停，每个客户端收到 1 次资源包请求。
- [Minestom 原始记录](minestom.json) 从 01:29:05 开始，进程已运行 16 秒。Minestom `2026.05.17-1.21.11`，#259 开发中的迁移测试壳。Zulu 25，`-Xms256m -Xmx1536m -XX:+UseG1GC`。加载导出的真实大厅和三张地图（`chiyuan`、`proving`、`rustport`），服务端报告视距 10。客户端只进入大厅，未收到资源包请求。

每服都先测空服，再测 8 人。已加载的区块、JIT、GC、后台任务和进程运行时长都可能影响结果。RSS 包含 JVM 堆外的常驻内存，短窗口的差值也包含登录时留下的分配。仅凭一次空服和一次 8 人采样无法估算每增加一个玩家的固定成本。没有测跑图、匹配、AI、对局、存档压力或长时间稳定性。

## 复测

在 macOS 的独立 Git worktree 根目录运行。使用系统 `lsof`、`ps` 与 `tools/bot` 的锁定依赖（首次运行前在 `tools/bot` 下执行 `npm ci`）。分别启动空测试服，等服务端和地图准备完毕，避免其他客户端和后台测试干扰。复现本次部署时按上面的配置启动，Minestom 的 `CRAFTOV_CONTENT` 指向包含大厅模板和三张地图的导出目录。若要单独考察平台差异，应先对齐功能、堆参数、资源包条件和预热时长，再交替顺序多跑几轮。

[采样脚本](../../tools/minestom/bench.js) 每服约 70 秒，不负责开关服。进度写入标准错误，测试成功后才向标准输出写 JSON。[离线复算脚本](../../tools/minestom/bench-report.js) 只依赖 Node.js。

```sh
# 在该 worktree 的 server/run 中启动本地 Paper，端口 26141，等就绪后执行
node tools/minestom/bench.js paper > docs/benchmarks/paper-new.json

# 关掉 Paper，在同一 worktree 中启动本地 Minestom，CRAFTOV_AUTH=local、CRAFTOV_PORT=26142
node tools/minestom/bench.js minestom > docs/benchmarks/minestom-new.json

# 传入新文件验证和复算，省略参数则复算仓库中的样本，无需启动服务端
node tools/minestom/bench-report.js docs/benchmarks/paper-new.json docs/benchmarks/minestom-new.json
```

1. `lsof` 按固定端口、监听 PID 和工作目录校验本地 Java 进程。Paper 开了白名单时，需要同一进程的本地 RCON 26151，脚本临时添加随机账号，结束时移除。
2. 每服用新 Node 进程。先让一个随机账号出生，停留 3 秒后退出，再等 5 秒。这个账号的等待时间单独记在 `warmup`。采集 15 秒空服数据，包含首尾共 16 个读数。
3. 依次登录 8 个随机新账号，上一个 `spawn` 后等 1 秒再连下一个。最后一个出生后等 10 秒，采集 30 秒静置数据，共 31 个读数。窗口前后检查连接数，客户端被踢、意外断开或 20 秒内未出生则整轮失败。退出后检查连接归零。
4. `points` 每秒记录一次窗口内单调时钟毫秒、`ps` 进程 RSS（KiB）和累计 CPU 秒。RSS 各点除以 1024 后取算术均值。CPU 用首尾累计 CPU 秒之差除以实际间隔秒数，再乘 100。只读监听端口的 JVM，不计 Node 客户端或 Gradle 进程。登录和等待阶段均在两个采样窗口之外。

离线复算会检查账号数量和唯一性、登录与出生顺序、窗口样本数、时钟偏差和累计 CPU 时间。读数偏离计划时间达 500 毫秒，或复算的平均 RSS、CPU 与文件中的汇总不符时，检查失败。
