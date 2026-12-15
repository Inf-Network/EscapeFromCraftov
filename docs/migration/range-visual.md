# 个人练习场的靶标反馈（#683）

在大厅执行 `/cv range` 进入个人实例。左侧固定靶显示单靶命中次数，中间复位靶显示剩余点数、倒下后的命中次数和复位倒计时，右侧移动靶显示速度档与单靶命中次数。再次输入 `/cv range` 可打开个人菜单，`/cv leave` 返回大厅。重新进入会清空本次展示。

## 显示与判定

`Practice.Target` 保留原来九个实体、移动间隔、目标选择、命中计数和复位期限。`RangeVisual` 仅接收已经确认的事件。每个靶标有独立的靶面、底座和文字展示实体，均不加入可选目标集合。`/cv training` 的三个训练目标仍使用原来的点亮流程。没有新增环数、命中率或奖励，也没有修改物品或档案。

- 有包时使用现有 `craftov:fx/target_bullseye` 和 `craftov:fx/target_silhouette`。无包时使用原版标靶方块。回执晚到时在下一次命中或靶场更新切换外观，保留计数、姿态和复位期限。
- 固定靶面按实体宽度缩至 0.5 格。复位和移动靶按实体宽度约 0.6 格显示。包内剪影最宽处占模型单位的 `4.8/16`，横向缩放按这个比例换算。无包方块直接使用实体宽度。这里核对的是正面投影的最大横向边界，原有判定框高度保持不变。
- 移动实体每两刻更新一次，靶面、底座和标签同步使用相同的目标坐标，位置插值设为零。复位动画单独使用变换插值。倒下时依次倾斜、落下、轻微回弹、落平，在原复位期限的最后 8 刻开始起身，期限到时恢复显示。默认 100 点、3 秒复位。
- 确认命中后靶面亮起 3 刻，固定靶出现纸屑，复位和移动靶出现火花。只向练习者本人发送靶面音效。有包时使用 `craftov:impact.wood` 和 `craftov:impact.metal`，无包时使用原版木质和金属方块声音。倒下、回弹和起身各有一声。离场直接移除展示实体，不留延迟任务。

## 个人练习的单行计数（#708）

`/cv range` 每次命中后，练习者在动作栏看到一行「命中复位靶 · 共 4 次」。靶名取自本次命中的靶标，数字是本人本轮练习的累计次数。聊天栏不再逐次追加消息，各靶标旁的独立数字照常更新。

`Practice` 在处理输入的同一游戏刻，等物品和界面更新完成后发出最新确认。连续命中从最后一次重新计时。30 刻（正常节拍约 1.5 秒）后重新读取 `objective()`，恢复当前引导步骤或最新累计数。离场清空动作栏，没有跨实例的延迟回调。

有包和无包都按实际发送的物品提示推迟目标刷新。`ItemActions` 发出物资用尽、已补满、无可用物资、补充中、完成或取消等动作栏消息后，通过 `RaidAccess.itemHintSent` 通知个人练习场。`RangeBar` 从本刻起留出 30 刻，避免同刻的周期目标覆盖消息。只有图形变化或操作静默时，原刷新期限保持不变。训练课程和正式行动沿用原有提示逻辑。

实机自动化可在隔离 JVM 使用 `-Djava.util.logging.config.file=/绝对路径/logging.properties`。`java.util.logging.Logger` 名为 `net.infnetwork.snowball.craftov.minestom.Practice`，级别为 `FINE`，默认启动不输出逐次确认。以下配置让控制台每次只输出日志正文，便于按整行匹配。

```properties
handlers=java.util.logging.ConsoleHandler
java.util.logging.ConsoleHandler.level=FINE
net.infnetwork.snowball.craftov.minestom.Practice.level=FINE
java.util.logging.SimpleFormatter.format=%5$s%n
```

日志正文与动作栏完全一致，不带账号或实例标识。按日志计次时应让隔离 JVM 同一时间只有一名练习者操作。多人测试按连接读取 `action_bar` 包。

## 短屏与实机验收

中央三排标签按世界坐标向右移动 5.25、9.75、14.25 格。右侧中远排的标签另行抬高。按默认出生点、初始朝向、16:9 画面和 90 字体像素的标签宽度估算，1280×720 下标签左缘到准星的水平距离如下。

| 垂直视野 | 近排 | 中排 | 远排 |
| --- | ---: | ---: | ---: |
| 70° | 177 px | 192 px | 198 px |
| 80° | 147 px | 160 px | 165 px |

这些是投影计算值。实机建议对照 1280×720 强制 Unicode 的 320×180 逻辑窗口和 1600×900 常用缩放。先在出生点检查准星竖线与三排标签，再看近排点数变化、倒下与起身、远排移动靶折返时的对齐。有包和无包各检查一次。视野设置、自由转向、窗口比例、不同客户端的渲染帧和声音混合仍需要实机确认。

## 复跑

使用 JDK 25、缓存的 Gradle 依赖、`tools/bot/node_modules` 及本树 `build/world-content` 内的地图和模板。展示专项还需要本树的 `build/minestom/pack/craftov.zip`，独占回环端口 `27820` 和 `27821`。

```sh
export JAVA_TOOL_OPTIONS=-Djava.awt.headless=true
./gradlew --offline --max-workers=2 :platform:minestom:installDist :platform:minestom:test \
  --tests '*RangeVisualTest' --tests '*GuideTest' --tests '*TrainingSummaryTest' \
  --tests '*PracticeRangeBarTest' --tests '*PracticeSocialTest' --tests '*PracticeWorldTest' \
  --tests '*PeerAudioTest' --tests '*ActionCuesTest' --tests '*ItemActionsTest'
node tools/minestom/range-visual-test.js
PORT=27908 node tools/minestom/training-test.js --range-counter
PORT=27908 node tools/minestom/training-test.js
```

#708 定向 JVM 测试 54 项通过，覆盖即时提示与周期刷新同刻、连续延期、补充取消、静默操作和重复输入。`--range-counter` 使用两个原版协议连接，模拟匹配包加载和拒绝，验证引导步骤变化、连续计数、提前退出、重进归零和 6 条逐字匹配的 FINE 日志。常规训练脚本验证默认日志静默、无包动作提示、实例隔离、课程完成、断线和重启。bot 不渲染画面或播放音频。

原 #683 的 6 项 `RangeVisualTest` 仍覆盖模型宽度、标签位置、移动折返、高亮、包状态、复位和清理。`range-visual-test.js` 直接读取 `action_bar`，验证有包和拒包时「已补满」跨过下一次周期刷新后仍可见，随后恢复常规目标。逐次计数、聊天静默、九个原目标、移动显示、单靶计数、六次旋转更新、音效隔离和重新进入均通过。
