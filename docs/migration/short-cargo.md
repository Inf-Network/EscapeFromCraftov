# 三行暂存箱和安全箱（#574）

在大厅输入 `/cv menu compact`，从三行终端打开暂存箱、安全箱或仓库。也可以在六行仓库点击标有 **3** 的箱子。直接输入 `/cv mailbox`、`/cv secure` 同样沿用当前仓库行数。两个子页的底栏中央都能返回仓库。

默认六行布局保留。仓库右上角标有 **6** 的箱子可以单独切回六行，两个子页一起切换。按[三行终端偏好](compact-terminal.md)规则，同一服务器进程中重登时按终端选择恢复行数。只在仓库改过行数的玩家重登后恢复默认六行。行数不写进物资档案。

## 暂存箱

- 三行模式每页 12 条，前两行的左侧六列显示待领物品。标题显示当前页和总页数，底栏两端翻页。右侧四个穿戴格保留原有入库操作。
- 左键或右键点击单条记录入库。底栏第 4 格「全部领取」从最早的记录开始，跨页处理。遇到整件放不下或编号冲突时停止，仍可单独领取后面的合法物资。
- 底栏第 5 格返回仓库，第 6 格刷新暂存箱并可悬停查看在途理赔，第 7 格打开安全箱。领取不会提前取走理赔。详见[暂存箱与理赔](mailbox-bulk.md)。

## 安全箱

点击下方随身物品存入，点击上方物品或其占用格取回。标题显示已用格数和实际容量，悬停底栏第 7 格可看精确占用。超过 9,999 格的旧档标题简写为 `9999+`。超容量时需先取出物品，仍按原有容量和堆叠规则处理。

超过九格的旧档按每条记录一个图标显示。三行模式每页最多 18 条，六行模式仍为 45 条。末页清空后回到最后一个有效页。第 18 格仍可取物，仓库的分类选择只在仓库页生效。未知和异常记录沿用[安全箱取回与暂存](secure-overflow.md)规则。

行动中打开安全箱也沿用当前行数，底栏中央返回[同行数的行动背包](short-bag.md)。行动内转往暂存箱的旧物品等结算时处理，对局作废仍按出发快照恢复。

## 隔离验证

在独立工作树准备 JDK 25、Node.js、`lsof`、本地依赖和 `build/world-content`。脚本使用临时合成档案和回环地址。

```sh
npm ci --offline --ignore-scripts --no-audit --no-fund --prefix tools/bot
JAVA_TOOL_OPTIONS=-Djava.awt.headless=true ./gradlew --offline --no-daemon --max-workers=3 --no-build-cache :platform:minestom:installDist :core:test :storage:test :platform:minestom:test
PORT=27021 node tools/minestom/mailbox-bulk-test.js --short
PORT=27022 node tools/minestom/mailbox-bulk-test.js
PORT=27023 node tools/minestom/secure-overflow-test.js --short
PORT=27024 node tools/minestom/secure-overflow-test.js
```

- `StashMenuTest` 核对两个子页来回切换、底栏边界、旧版点击、超大旧叠、穿戴格保存与内容复核。
- 三行暂存箱使用 61 条带独立 UID 的记录。第 1 页和第 6 页实际复用编号，重放旧右键后核对重同步和原档。当前右键连点只领出末条一次，随后从中间页批领余下 60 条，逐项核对顺序、扩展字段、在途理赔和重启后的物资。另测三行终端直达、仓库单独切换、重登恢复与满仓部分成功。
- 三行安全箱使用 55 条旧记录，覆盖第 18 格、末页回退、重复及过期输入、占用格、超容禁存、部分补叠和局内作废。默认六行另测冲突投递、写入失败、断线重连、正式局损失和正常关服恢复。

## 真客户端

macOS 图形会话需 Python 3、Pillow、`build/clients/mc` 中的原版 1.21.11 及其依赖、字体与语言资源，以及 `build/minestom/pack/craftov.zip`。依次运行以下命令，游戏、资源包与输入代理使用回环 27025、27026、27027。

```sh
python3 -B tools/minestom/short-cargo-shots.py
python3 -B tools/minestom/short-cargo-shots.py --plain
```

从三行终端点击进入仓库，第二页单领 1 条，再批领 12 条。返回后把快捷栏物品存进安全箱、取回并返回仓库，核对落盘物品、余额与顺序。每轮截图保留在脚本输出的 `shots/` 目录。1280×720、自动缩放、强制 Unicode 下逻辑尺寸为 320×180，`mailbox.png` 与 `secure.png` 的边框均从第 24 至 687 物理像素行，折合 166 个逻辑像素。有包和无包均核对了底栏及悬停提示。
