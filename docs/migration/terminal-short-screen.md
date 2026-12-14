# 大厅终端的短屏布局（#516）

在大厅打开 `/cv`，加载兼容资源包后，首屏可直接点击「每日任务」「赛季通行证」「排位战绩」「收藏室」。从其中任何一页点击「返回终端」，这四个图块仍完整可见。顶部和底部都能打开邮件、个人战报与暂存箱。320×180 仍要向下滚动才能看到藏身处等后续图块和底部原版按钮。

## 原因与取舍

原版客户端逐行渲染图形面板，每行高 9 个逻辑像素。旧版第一行放快捷入口，第二行绘制整块装饰底板，后面才是可点击图块。在 320×180 下，滚动区在 y=147 截断，任务行有 5 个逻辑像素落在区外。

现在带快捷入口的大厅终端用底板行显示快捷入口。外框和共用底板不再绘制，图块间隙透出游戏背景。卡片图案、字号、图块间距、操作顺序和每块图案下方的点击区域保持原样。其他面板仍绘制底板。客户端无需更新资源包。无包四列按钮、箱式槽位与原有令牌规则见[战术终端](terminal.md)。

## 原版 1.21.11 实测

下表是同一工作树、临时离线玩家在 macOS 上用原版客户端打开大厅终端的结果。像素区间含上下边框，缩放倍数从页脚 150 逻辑像素宽的按钮量出。

| 窗口与选项 | 逻辑尺寸 | 任务行在截图中的纵坐标 | 操作结果 |
| --- | --- | --- | --- |
| 修复前 1280×720，自动缩放，强制 Unicode | 320×180 | 应为 508–607，画面只到 587 | 四个图块下方各少 20 像素 |
| 修复后同一设置 | 320×180 | 472–571 | 初始页和战报返回页都能看见完整边框，底边离裁切线还有 16 像素 |
| 修复后 1600×900，界面尺寸 3 | 534×300 | 444–518 | 四个图块和底部三按钮完整可用 |

带包测试从截图中的「开始行动」边框定位面板，逐个检查任务行四个图块的上下角标，在每个图块顶部以下 23 个逻辑像素处点击，再点页脚返回。随后检查底部三个按钮，短屏先滚动到底。上下两处个人战报对照第一页标题，邮件和暂存箱对照同一片可见物品格。实机图见每轮 `build/result-*/shots/` 下的 `terminal.png`、`report-return.png`、`tasks.png`、`pass.png`、`rank.png`、`collection.png`、`bottom-return.png` 和短屏的 `terminal-bottom-reports.png`。

无包另测两档缩放下的快捷入口和部署往返。常用缩放另保留新手提示，复测既有联测使用的部署点击位置。本轮只实测 1.21.11，未覆盖其他客户端字体包。任务和通行证详情页仍使用原版滚动，六行箱式窗口在短屏上的高度限制也保留。

## 复跑

按[原版客户端回归](versions.md)准备本地客户端缓存、地图及导出包。以下实机命令直连独立回环服，游戏、包源、控制端口分别为 26666、26667、26668。每次使用独立游戏目录，串行运行。另一个箱式终端测试用 26392。

```sh
(cd tools/bot && npm ci --offline --no-audit --no-fund)
JAVA_TOOL_OPTIONS=-Djava.awt.headless=true ./gradlew --offline :platform:minestom:test :platform:minestom:installDist
node tools/minestom/chest-terminal-test.js
for size in unicode normal; do
    python3 -B tools/minestom/settlement-shots.py "$size" 1.21.11 --terminal packed
    python3 -B tools/minestom/settlement-shots.py "$size" 1.21.11 --terminal plain
done
python3 -B tools/minestom/settlement-shots.py normal 1.21.11 --terminal guide
```
