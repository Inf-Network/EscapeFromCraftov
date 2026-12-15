# 生命状态的短屏布局与实机验证（#612）

行动中输入 `/cv`，在行动终端点「伤势详情」。未加载资源包时入口写作「生命状态」。原版的行动终端本身仍可能需要向下滚动。进入详情后，第一排最多三组[恢复用品](condition-actions.md)，另有上一页、刷新状态、下一页和固定的返回按钮。末页不足三组时，原版可能将操作排在同一行。点击用品只选中或移到快捷栏。按 Esc 也可返回行动终端。

## 复现与布局

2026-12-15，在基线 `6994806eb` 的原版 1.21.11 无包客户端上，1280×720 自动缩放并强制 Unicode，实际逻辑尺寸为 320×180。旧页为每行正文单独创建文本块，首屏看不到用品。向下滚到用品行，等待两秒，倒计时更新后画面回到生命和体力行。

新页面把生命与体力、倒地与救援、出血、骨折、计时效果、用品页码合成六行。每行高 9 像素，正文上下留白共 8 像素，按钮区域前间隔 10 像素，两排按钮各 20 像素、间隔 2 像素，总高 114 像素。原版窗口上下各留 33 像素，180 高度正好容纳完整页面。倒计时更新沿用当前页的按钮和返回操作。物品更换、倒地状态切换、手动刷新与翻页仍会重建操作。

## 1.21.11 原版实测

| 窗口与设置 | 逻辑尺寸 | 两排按钮的物理像素纵坐标 | 配套包 | 无包 |
| --- | --- | --- | --- | --- |
| 1280×720，自动缩放，强制 Unicode | 320×180 | 420–499、508–587 | 通过 | 通过 |
| 1280×960，缩放 4，普通字体 | 320×240 | 540–619、628–707 | 通过 | 通过 |

每轮使用独立的本地档案和内置小型试验场。先单独右键使用一件计时用品，剩余 12 组分成四页。脚本从行动终端点击进入，仅在静态终端滚动。用截图检查按钮上下边缘、页码文字和倒计时变化。在首页和末页各等两秒以上，检查翻页、回上一页、页脚返回、Esc、重进及末页手动刷新。点击第 12 组「背包6 肾上腺素」，等待超过使用时间，确认只选中一次。步行撤离后逐格比对配装、数量、UID 和余量，确认末项完整移至快捷栏第 4 格、仅生成一份战报。

专项单测 18 项通过，包含七部位与同时计时的字宽检查、翻页和更新后按钮校验。双人 bot 覆盖旧按钮、重连、搜箱替换和携带数量。四人 bot 覆盖倒地只读、救援、撤离和结算。倒地与多部位同时受伤的画面未做实机截图。未覆盖其他版本、INF、自定义字体或低于 320×180 的窗口。

## 本地复跑

在 macOS 独立工作树中使用 JDK 25、已有的 Gradle 缓存、`tools/bot/node_modules` 和 `build/minestom/pack/craftov.zip`。`PYTHON` 指向已装 Pillow 的解释器，`MC_DIR` 指向已缓存原版 1.21.11 的 `mc` 目录。先确认回环端口 27141–27145 都空闲，再逐条运行。

```sh
lsof -nP -iTCP:27141-27145 -sTCP:LISTEN
JAVA_TOOL_OPTIONS=-Djava.awt.headless=true ./gradlew --offline --max-workers=2 \
  :platform:minestom:installDist :platform:minestom:test --tests '*Condition*Test' --tests '*DialogViewportTest'
node tools/minestom/condition-actions-test.js --short
(export TMPDIR="$PWD/build" && cd tools/minestom && sed 's/26299/27145/g' encounter-test.js | node - --condition)
for height in 720 960; do
  "$PYTHON" -B tools/minestom/short-status-shots.py --mc-dir "$MC_DIR" --height "$height" || exit 1
  "$PYTHON" -B tools/minestom/short-status-shots.py --mc-dir "$MC_DIR" --height "$height" --plain || exit 1
done
```

实机使用 27141 游戏端口、27142 本地包和 27143 截图控制端口。脚本启动前检查端口，连接前复核服务端 PID 和工作目录。双人和四人 bot 分别使用 27144、27145。每轮实机输出目录为 `build/condition-<高度>-<模式>-*/shots/`，`first-live.png` 和 `last-live.png` 为计时刷新后的首页与末页，`selected.png` 和 `settled.png` 为选中和撤离后的画面。
