# #625 原版世界相机阶跃测量

在 macOS 的独立工作树内，用 1.21.11 游戏、Fabric Loader 0.20.1 和真实 GLFW 渲染循环，对照两个 INF 生产 JAR。测试观察器只加载到临时游戏实例。`CameraHost` 包装 `Server.main`，等待空大厅里唯一一个临时离线玩家连续 40 刻保持位置和朝向不变。之后每 30 刻交替将 `player.setFieldViewModifier` 设置为初值的两倍和初值，最后再保持 30 刻。整个过程站立不动，FOV 特效为 100%，不进行物品操作。

## 运行

需要 JDK 25、Python 3、`lsof`、`sandbox-exec` 和本仓库的 shots 驱动。准备好 `platform/minestom/build/install/craftov/lib`、`build/world-content`、`build/clients/mc`、`build/clients/fabric`。`client/build/libs` 和 `client/build/distributions` 需要对应版本的独立 JAR 和 mrpack。若将旧版另存，可在旧版命令加 `--client-build /path/to/client/build` 只读指定目录。无需构建、部署、下载、登录或操作系统输入。

```sh
cd tools/minestom/camera
python3 -B test_measure.py
python3 -B run.py 1.8.1 --cycles 6 --fps 60
python3 -B run.py 1.8.2 --cycles 6 --fps 60
# 可将 --fps 改为 30 复测。每次使用新目录，完成后按实际路径复核。
python3 -B measure.py .runs/camera-1.8.1-AAAA .runs/camera-1.8.2-BBBB
```

服务端端口 27191、GLFW 控制端口 27192 均使用本地回环，串行运行。启动前检查占用，连接前验证服务 JVM 的 PID 与工作目录，控制端口由 shots 驱动验证，退出后核对端口释放。客户端沙盒仅允许连接该回环服。驱动从构建目录复制指定版本到临时目录，通过现有 `inf_fixture` 核对 mrpack 内嵌 JAR、Fabric 库与 API，并核验临时实例中实际加载的 JAR。`measure.py` 固定两版 SHA-256，其他构建会被拒绝。

运行目录位于 `.runs/`，每轮打印实际路径。`server.log`、`client/camera.bin` 和 `trial.json` 可用于离线重新分析。`steps.json` 是本轮结果。不要发布临时游戏目录、账号或日志。随工具附带的 [steps-625.json](steps-625.json) 只包含正式测量元数据、每次阶跃的汇总和最初 350 ms 的逐帧曲线。

## 计时与有效性

`RenderTrace.java` 使用 1.21.11 的 intermediary 名称，仅在测试客户端运行。`Samples.java` 在渲染线程记录同一 `System.nanoTime()` 时钟下的三个事件。每个二进制记录按大端排列，含单字节事件、8 字节时间和 4 字节浮点数。

- A 在 `handlePlayerAbilities` 应用能力包返回时取 walking speed。`fromPacketMs` 从这里计时，未计入网络传输。
- T 在 `tickFov` 读取 `getFieldOfViewModifier` 时记录特效设置生效后的目标。`fromTickMs` 从首次读到新目标计时。
- F 取 `GameRenderer.renderLevel` 内第一次 `getFov` 的返回值，这是世界投影使用的角度。手部和其他调用点不计。观察器原样传回两个浮点值。

本轮阶跃为 0.1 → 0.2 → 0.1，实际目标倍率为 1 → 0.75 → 1，世界视野为 70° → 52.5° → 70°。T90 取第一帧达到或超过 90% 变化的时刻，收窄阈值为 54.25°，回正阈值为 68.25°。`precedingMs` 保留阈值前一帧相对 T 的时刻。`curve` 每行依次为相对 T 的毫秒数和世界 FOV 角度。所有时长均为离散渲染帧观测，未插值，未测显示器实际呈现或输入延迟。

分析拒绝缺失或多余能力包、目标错误、起始不稳、超长帧间隔、反向变化和过冲。每次变化后 800–1000 ms 内的全部观测帧须回到目标 ±0.01° 内。只统计验证过 INF 握手、LOBBY 状态和正常退出的完整轮次。

## 实测

1280×720，GUI 缩放 3，关闭垂直同步和视角晃动。60 FPS 上限按新版、旧版、旧版、新版顺序各启动独立进程。30 FPS 上限另按旧版、新版顺序运行。每轮 6 次往返，每一列为对应方向全部有效样本的中位数，单位为毫秒。

| FPS 上限 | INF | 每方向次数 | T 到收窄 T90 | T 到回正 T90 | A 到收窄 T90 | A 到回正 T90 |
| --- | --- | ---: | ---: | ---: | ---: | ---: |
| 60 | 1.8.1 | 12 | 194.78 | 193.39 | 210.05 | 211.63 |
| 60 | 1.8.2 | 12 | 69.06 | 69.17 | 87.22 | 87.35 |
| 30 | 1.8.1 | 6 | 188.19 | 170.78 | 206.14 | 205.67 |
| 30 | 1.8.2 | 6 | 68.32 | 69.10 | 69.53 | 69.80 |

60 FPS 组每步帧间隔中位数约 17.4–17.6 ms，30 FPS 组约 34.1–34.3 ms。能力包到达与游戏刻、渲染帧的相位差会影响 A 到 T 的等待。不要将两档的几毫秒差异解释为更低帧率使动画更快。

所有 72 次阶跃都达到相同目标并稳定。正式数据排除静止保护加入前的基线试跑，以及一次初始定位仍在变化、未发出阶跃即停止的尝试。本夹具覆盖静止大厅内的持续阶跃和回正。未模拟快速切换维度、替换玩家对象或断线转场。
