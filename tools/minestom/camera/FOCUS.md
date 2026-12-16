# #725 第一人称主手与世界 FOV 的同帧诊断

在 macOS 独立工作树的 `tools/minestom/camera/` 中运行。每次启动一个临时 Minestom 服和一个 1.21.11 Fabric 客户端。进 `/cv range` 后选第一格，站定，重复右键按住 1.2 秒、放开 1.2 秒，最后 `/cv leave` 并核对原配装恢复。默认 3 轮，`--cycles` 可选 3 到 12 轮。960×540，垂直同步和视角晃动关闭，基础 FOV 70°，视野特效 100%，默认上限 120 FPS。`--fps` 还支持 180 和 240。

## 运行

沿用 `run.py` 的本地 JDK 25 和离线依赖，另需 `overlay_shots.py` 使用的 Pillow、已有 `platform/minestom/build/install/craftov`、`build/world-content`、`build/minestom/pack/craftov.zip` 与客户端缓存。无需 Gradle。服务端、资源包和 GLFW 控制端口依次为回环 27851、27852、27853。每次单独运行，启动前检查占用，验证监听进程，结束后检查释放。临时文件均在 `camera/.runs/`。不要发布整个临时目录或客户端日志。

```sh
cd tools/minestom/camera
python3 -B -m unittest test_focus_measure test_measure
python3 -B focus.py 1.9.3 \
  --sha256 e0a7962dd31270f9b83fb7f3d1f98dc740b8a64a68d85bd2a2deed8a821a1069 \
  --mrpack-sha256 db00dba80bac49e33247d7a54af48694893af28596cc60359674ee3e03b8e303
python3 -B focus.py 1.9.4 --sha256 "$JAR_SHA256" --mrpack-sha256 "$MRPACK_SHA256"
```

`--sha256` 必填，传入待测 JAR 的 SHA-256。`--mrpack-sha256` 可选，传入该构建的整合包摘要。始终核对版本、mrpack 内嵌 JAR、临时安装的 JAR、游戏、加载器和下载到客户端的资源包。默认从 `client/build` 取样，另存的构建可用 `--client-build /path/to/archive` 指向包含 `libs/` 与 `distributions/` 的只读目录。每次实机运行都会打印自己的输出目录。

```sh
# 只读离线复算，参数为一轮或多轮成功录制的目录
python3 -B focus_measure.py .runs/focus-1.9.3-XXXXXXXX .runs/focus-1.9.4-YYYYYYYY
```

## 取样与判读

- `RenderTrace` 在 `GameRenderer.renderLevel` 第一次调用 `getFov` 后记录世界投影角度 F。`FocusTrace` 在同一次 `renderLevel` 返回时以 E 标记帧尾，并保留主手提交层数。
- `renderArmWithItem` 限定第一人称主手。靶场默认模型的主体为第 0 层。`LayerRenderState.submit` 内的 `ItemTransform.apply` 把带符号的模型平移传给 `Pose.translate` 时记录 X，原样传回实参。该读取发生在 `renderItem` 对 `ItemStackRenderState.submit` 的调用内部，能观察提交前刚改写的 transform。X 的单位是模型 JSON 平移量除以 16，不含整只手的视角矩阵或屏幕像素位置。
- 临时 Fabric 桥只给测试代理自己投递的右键事件标记 `System.nanoTime()`，与 `Samples` 共用 JVM 时钟。没有桌面截图、系统输入监听或逐帧 PNG。`client/camera.bin` 沿用大端 `>cqf` 格式，`edges.json` 为合成按放的时间戳，`trial.json` 记录版本、摘要和运行参数。
- `focus.json` 的 `steps` 按按下 `in`、松开 `out` 交替排列。每条 `curve` 覆盖事件前 180 ms 到后 1000 ms。各列依次为世界帧相对事件的毫秒数、X、世界 FOV（度）、同帧 X 读取比 F 晚的毫秒数、主手层数。有效区间内每帧必须恰有一个主体 X。缺帧标记、重复 X、端点不稳、帧间隔中位数大于 16.67 ms 或最大间隔达到 50 ms 会拒绝分析。
- 每次按放用事件前和事件后 800–1000 ms 的端点中位数分别归一化两条曲线。`extraLayerFrames` 记录每次输入后 1000 ms 内主手出现多层的帧数。只有默认靶场物品、单独按放右键时才期望始终单层。`maxStep` 是相邻帧最大行程占比，`intermediateFrames` 是进度在 1% 至 99% 之间的帧数，重复姿态也计帧。`maxProgressGap` 是同帧进度差的最大绝对值，`maxProgressGapMs` 记录发生时间。
- `t10Ms`、`t50Ms`、`t90Ms` 按首次到达该进度的世界帧计时，`before90Ms` 等保留前一帧时间。`xMinusFov90Ms` 为 X 的 T90 减去 FOV 的 T90，正值表示 X 较晚。计时包含客户端和本地服务器调度，未插帧，也未测量显示器延迟。工具保留跳变和不同步作为诊断数据，成功采集只说明取样有效。
