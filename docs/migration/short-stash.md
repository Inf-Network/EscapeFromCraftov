# 短屏仓库（#559）

在大厅打开 `/cv stash`。默认六行，每页 24 组。若窗口上下被裁切，点击右侧标有 **3** 的箱子（第三行倒数第二格）。这个按钮占用原先重复展示固定外观的位置，快捷栏中的外观仍在原格。三行模式下，点击右上角标有 **6** 的箱子切回。

当前连接会记住行数。重新打开仓库、从定价页返回或暂存箱返回都会沿用本人的选择。[选择三行终端](compact-terminal.md)后，仓库和交易行一起变成三行，之后可分别调整。重连按终端选择恢复，三行终端对应三行，普通箱式对应六行。自动模式下，INF 1.5.3 可按可用高度选择行数。

## 三行操作

| 位置 | 操作 |
| --- | --- |
| 前两行左侧六列 | 每页 12 组仓库物品。左键取出，右键穿戴，Shift 点击多选，按交换副手键（默认 F）[直接定价](stash-listing.md)。 |
| 前两行第七、八列 | 上排为头部、护甲，下排为胸挂、背包。灰色格表示未穿戴。点击已穿戴物品入库，带内容的容器和里面的物品一并处理。 |
| 第二行最右的指南针 | 悬停看当前分类与仓库格数。点击打开九个分类，选中后从该分类第一页开始。点返回箭头回原页。选择分类期间，点击下方物资、Shift 多选和 F 定价均不生效。 |
| 底栏两端 | 第一页左端为一键整理，后续页面为上一页。右端为下一页。标题显示当前分类、页码及全仓估值。 |
| 底栏第二至四格 | 排序、多选、出售。跨页选择后先查看报价，再点一次确认。切换行数或打开分类选择页会取消待确认报价，保留已选物品。 |
| 底栏中央 | 悬停看[全仓总价值](stash-total.md)、负重与携带估值，右键打开商人。 |
| 底栏第六至八格 | 暂存箱、安全箱和扩容。右键暂存箱进入系统邮件。 |
| 下方随身区与快捷栏 | 点击入库，Shift 点击将同类物资一并存入。 |

## 翻页和物资安全

切换按筛选、排序后的物品位置定位。六行第 2 页从第 25 组开始，切换后三行第 3 页也从第 25 组开始。三行第 2 页切到六行再直接切回，仍回到三行第 2 页。存取或上架后如果末页已空，返回最后一个有效页。

三行视图使用原版潜影盒窗口。`StashPage` 计算行数、页码和格位。`CargoMenu` 只给当前可见的物资格绑定实际仓库记录，穿戴格单独映射，按钮与空位没有物资来源。存取、穿戴、整包交换、出售和定价继续走原有校验与保存流程。布局偏好只存在当前连接上，切换不会写档或产生光标物品。

点击先核对窗口编号和版本，下一刻再核对当前窗口、背包和光标。三行窗口从非零版本开始。保存中的窗口会停止接受操作，异步返回沿用原分类、排序和位置，并从更新后的背包重新绘制。

## 隔离回归

准备独立工作树、JDK 25、Node.js、Python 3、PyYAML、`lsof`、导出地图 `build/world-content` 及离线依赖。以下命令逐条运行，回环场景使用临时档案。运行前确认相应端口空闲。

```sh
npm ci --offline --ignore-scripts --no-audit --no-fund --prefix tools/bot
JAVA_TOOL_OPTIONS=-Djava.awt.headless=true ./gradlew --offline --no-daemon --max-workers=3 --no-build-cache :core:test :storage:test :platform:minestom:test :platform:minestom:installDist
node tools/minestom/stash-actions-test.js --short    # 26985
node tools/minestom/market-test.js --short-stash     # 26984
node tools/minestom/stash-actions-test.js            # 26291
node tools/minestom/stash-actions-test.js --partial  # 26867
node tools/minestom/stash-actions-test.js --carrier  # 26861
PORT=26676 node tools/minestom/market-test.js --stash
PORT=26182 node tools/minestom/cargo-test.js
PORT=26182 node tools/minestom/loot-test.js
node tools/minestom/load-summary-test.js             # 26423
```

- `StashPageTest` 检查两套格位不重叠、空仓、边界页、缩页和来回切换。`StashMenuTest` 覆盖分类页只读、出售确认失效、重复点击、容器内容变化及暂存箱和安全箱返回。
- `--short` 跨页选两件，成交一次获得 ◈413。核对下方快捷栏存取、原编号和嵌套字段。模拟保存失败后逐字节比对原档，重启后复查归属。
- `--short-stash` 用两名玩家检查独立偏好、F 定价返回及成交。上架前后全仓估值由 ◈151,500 变为 ◈148,425，双方余额加手续费和税款仍为 ◈20,000。强制复用窗口编号，重放旧版本和版本零的点击、换行与定价输入，再核对本人档案、另一名玩家的物品及挂单。

## 原版客户端

macOS 图形会话额外需要 Pillow、`build/clients/mc` 下原版 1.21.11 客户端及本机资源和 `build/minestom/pack/craftov.zip`。游戏、资源包和输入代理分别使用回环 26981、26982、26983。按顺序执行，截图在每轮输出的 `shots/` 目录。

```sh
python3 -B tools/minestom/market-compact-shots.py --short-stash --plain
python3 -B tools/minestom/market-compact-shots.py --short-stash
```

1280×720 窗口、强制 Unicode、自动缩放下，逻辑尺寸为 320×180。两轮 `short-stash.png` 中窗口边框均从第 24 到第 687 个物理像素行（从零计），高度 664 ÷ 4 = 166 个逻辑像素。两轮均实际点击切换、分类和翻页，使用默认 F 键定价，核对返回、上架、穿戴、存回与切回六行。六行窗口在这个尺寸下仍会裁切，三行入口可见。此轮未覆盖第三方界面模组。


### 26.4 对照（#572）

在 `f2f5f9f2f881` 上用同一套合成库存复测了 1.21.11 和 26.4，各自加载资源包和不加载资源包各一轮。26.4 需在 `build/clients/mc` 备齐该版离线缓存，在 `build/proxy/input` 放置 `velocity-4.4.0-1.jar` 与 `ViaVersion-5.13.0.jar`。脚本核对摘要，启动只监听回环 26986 的临时代理。后端端口和资源包端口仍为 26981、26982。1.21.11 直接连接后端。

```sh
python3 -B tools/minestom/market-compact-shots.py --short-stash --version 26.4 --plain
python3 -B tools/minestom/market-compact-shots.py --short-stash --version 26.4
python3 -B tools/minestom/settlement-shots.py unicode 26.4 --terminal packed
python3 -B tools/minestom/settlement-shots.py unicode 26.4 --terminal plain
```

此前 #572 在 26.4 从[三行终端](compact-terminal.md)进入部署，返回后点仓库，1.21.11 从 `/cv stash` 开始。#575 后两种版本均从三行终端出发，返回后直接打开三行仓库，按 F 直接使用三行定价。每轮按相同顺序选择防具、排序、翻两页，在第三页按 F 定价、返回、再按 F 上架。上架一件后穿戴另一件同名物品，再存回仓库并切回六行。26.4 额外通过 SDL 核对分类、页码、定价、返回和切回标准模式的实际标题。1.21.11 使用截图、窗口边界和档案变化核对。逐轮结果见[隔离记录](evidence/compact-572.txt)。
