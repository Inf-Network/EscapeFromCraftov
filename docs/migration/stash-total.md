# 仓库总价值（#555）

在大厅输入 `/cv stash`。标题中的格数后面显示全仓估值，达到一万或一亿时使用「万」「亿」，最多保留两位小数。悬停底栏中央的仓库图标可查看精确到个位的金额。原版六行窗口在 320×180 逻辑尺寸下可能遮住标题，此时仍可直接查看底栏提示。

## 计算范围

沿用 Paper `StashMenu.total` 调用 `ItemFactory.value` 的规则。Minestom 每次打开或重绘仓库时，`StashActions.appraise` 对本次仓库列表中的每条记录调用一次 `LootCatalog.carriedValue`。标题和底栏使用同一份结果。分类、排序、翻页和多选只改变展示与操作对象，空分类也显示全仓金额。

- 堆叠物品按单件估值乘数量。耐久、剩余用量和次数按原表折算，先将单件价值四舍五入，再计算整叠。已装入的物品与容器内容按记录递归计入，每件只算一次。
- 免费套装按物品价值计入，原有出售、上架限制保持不变。试用品和物品表无法识别的记录连同其内容按零计。已转为外观解锁的旧物品不占仓库格，也不增加金额。
- 只计当前仓库。随身、穿戴、安全箱、暂存箱、待赔记录、投保时的副本、市场挂单和块币余额都不额外计入。理赔到账后，实际从暂存箱领入仓库的部分才计入。
- 携带价值、战备值、商人收购价、多选出售报价、市场参考价及手续费继续各自计算。全仓估值只用于显示，不写入档案。旧档数量过大导致总额超出整数范围时，界面提示估价超限。

## 操作与刷新

存取、部分补叠、带内容容器换装和确认出售后，重绘使用更新后的仓库记录。按[交换副手键（默认 F）](stash-listing.md)直接定价，取消并返回原页时总额不变。确认上架成功后，按移出的整组物品价值扣减仓库估值，手续费只影响余额。

## 本地复测

使用 JDK 25、Node.js、Python 3、PyYAML、`lsof` 和本工作树的 `build/world-content`。下面的脚本分别创建临时档案和本地回环服务，逐条执行。确认对应端口空闲后再启动。

```sh
npm ci --offline --ignore-scripts --no-audit --no-fund --prefix tools/bot
JAVA_TOOL_OPTIONS=-Djava.awt.headless=true ./gradlew --offline --no-daemon --max-workers=3 --no-build-cache :core:test :storage:test :platform:minestom:test :platform:minestom:installDist
node tools/minestom/stash-actions-test.js             # 26291
node tools/minestom/stash-actions-test.js --carrier   # 26861
node tools/minestom/stash-actions-test.js --partial   # 26867
PORT=26676 node tools/minestom/market-test.js --stash
node tools/minestom/load-summary-test.js              # 26423
node tools/minestom/load-summary-test.js --pack       # 26423
PORT=26182 node tools/minestom/loot-test.js
```

- `StashActionsTest` 检查嵌套、试用品、旧物品、免费套装、保险副本、耐久折算、空仓、亿级和溢出。`StashMenuTest` 验证没有匹配物品的分类仍显示全仓总额，并排除账户余额、随身物品、安全箱、暂存箱和待赔物品。
- 回环验证跨页选中与出售、旧点击、写入失败及重启。嵌套换装后从 ◈15,900 变为 ◈19,730。空间只够取一件时，仓库估值从 ◈3,380 减至 ◈3,080。局内背包仍只展示原随身摘要。
- F 键回环使用 28 条仓库记录，含一份价值 ◈380 的免费物品。筛选、调价再返回仍为 ◈151,880。确认上架后变为 ◈148,805。上架价 ◈2,614，扣费 ◈52，重复输入未多扣。

### 原版客户端

在 macOS 图形会话准备 Pillow、`build/clients/mc` 的原版 1.21.11 客户端及资源和 `build/minestom/pack/craftov.zip`。以下命令仅使用回环 26955、26956、26957，按顺序运行，截图在每轮输出的 `shots/` 目录。

```sh
python3 -B tools/minestom/market-compact-shots.py --stash-total --tall
python3 -B tools/minestom/market-compact-shots.py --stash-total --plain
python3 -B tools/minestom/market-compact-shots.py --stash-total
```

实机档案使用 27 条记录。`stash-all.png` 和 `stash-filtered.png` 分别显示全部分类与防具第 2 页，精确金额同为 ◈151,500。按 F 进入定价、切到三行、返回原页再确认上架后，`stash-after-listing.png` 显示 ◈148,425。有包 320×240 可以同时看到标题与提示。有包和无包 320×180 均可在底栏读取总额。
