# Minestom 商人、免费补给和系统邮件（#283）

这三个入口使用 Minestom 自己的测试档案。玩家在大厅且未排队时可以使用。匹配、传送、行动、结算和上一笔交易保存期间暂停操作。原版客户端无需握手。加载资源包的客户端复用 `ui/screens.json` 的 `trader` 背景和现有图标。

## 玩家操作

| 入口 | 操作 |
| --- | --- |
| `/cv trader` | 打开军需处。底部切换分类。上方左键买一件，弹药买 30 个。右键按物品堆叠上限购买。下方点随身物品询价，Shift 点击出售整组。 |
| 商人 → 服务 | 查看免费补给的战备值、总资产、门槛与冷却，点击领取。也可打开系统邮件、仓库，或一键出售随身的物资类物品。收藏品不参加一键出售。 |
| `/cv kit` | 直接尝试领取一次免费补给。条件不符时显示原因。 |
| `/cv mail` | 系统邮件每页 45 封，最新在前。悬停看正文与附件。点击未读邮件领取或标为已读。Shift 点击已读邮件删除。底部可以翻页、全部领取、打开暂存箱、返回仓库或删除已读邮件。 |
| `/cv stash` | 底栏增设商人和系统邮件入口。原有 `/cv mailbox` 仍用于领取暂存物品。 |

## 结算规则

- 商品沿用 `items.yml` 顺序、可交易标记和 `trader.max-rarity`。默认最高紫色。单件购买价为参考价乘 `trader.buy-multiplier` 后四舍五入，默认 1.15，再乘购买数量。物品优先穿戴或补入随身格，剩余部分占用仓库格。余额或空间不足时撤销整笔，已能合并到随身格的数量也不会提前发出。
- 收购沿用 Paper `ItemFactory.tradeValue` 的耐久折价、堆叠数量、附带物资和嵌套内容计算。整组价值乘 `trader.sell-multiplier` 后四舍五入，默认 0.55。收入累加到 `stats.sold_value`。试用品、档案刀、未知物品和固定界面格不能出售。免费补给的物品本体收购价为零，附带的有价内容另计。整组报价为零时保留物品并提示玩家。
- `free-kit.max-value` 默认为 15,000，`free-kit.max-assets` 默认为 200,000，恰好等于上限可领。战备值不计档案刀。资产包括余额、护航托管、配装、仓库、暂存箱、安全箱和在途理赔。当前 Minestom 没有交易行挂单数据。接入交易行时应像 Paper 一样把玩家未售挂单也计入总资产。
- `free-kit.items` 每次建立全新记录，写入 `kit` 标记。整套物资都放得下才发放，并把领取时间以毫秒写入 `stats.free_kit_at`。冷却使用 `free-kit.cooldown-minutes`，默认 20 分钟，跨重登和重启生效。
- 系统邮件按 ID 领取。领取前递归检查附件及所有内层物品。任一 ID 不在当前物品表中时，整封邮件保留未读，原附件和块币不变，物品表恢复后可重新领取。附件按 `footprint()` 递归计算仓库空间，整封放不下则不发物品、不发块币、保留未读。纯块币附件无需空格。全部领取按旧到新顺序处理，遇到第一封无法领取的邮件时停止，之前成功的邮件一起落盘。重复 ID、异常附件或金额溢出不会重复付款。邮件正文使用普通文本显示。

## 整合时保留的保护

1. `trader/Trader` 和 `trader/Letters` 负责规则，`TradeMenu` 负责窗口与点击。`CargoMenu` 过滤不匹配的窗口 ID。选中操作回到游戏线程时再次检查窗口、档案、配装和邮件列表是否仍是当前版本。已提交的页面不能再次发单，关闭后不会被异步回调重新打开。
2. `trader/Trade` 使用临时 `Profile` 试算，只有余额、统计、配装、仓库和系统邮件五个字段参与提交。其他系统的字段保留在原档。`Accounts.trade` 只接受已加载的同一份大厅档案，调用一次 `ProfileStore.save`。同步异常和异步写盘失败都回滚，保留旧档案。失败后停止当前连接，沿用存储层的失败保护。
3. `Game.submitTrade` 与对局共用 `settling`，防止写盘中重复操作、排队或重登加载旧档。落盘成功才重建 `lobby` 中的 `Cargo`、刷新原版物品栏并通知玩家。合并时保留 `resumeLogin` 对等待重连的处理，以及 `Accounts.shutdown` 在账号锁外排空写入队列的顺序。

本次范围是商人买卖、免费补给和系统邮件。仓库扩容、安全箱升级、维修、交易行与外部货币未接入。

## 本地验证

需要 JDK 25、Node、`tools/bot` 依赖和本工作树的 `build/world-content` 地图导出。

```sh
(cd tools/bot && npm ci --offline --no-audit --no-fund)
./gradlew --offline :core:test :storage:test :platform:minestom:test :platform:minestom:installDist :jar
node tools/minestom/trader-test.js
python3 tools/art/guiview.py --check
```

脚本只连接自己启动并确认就绪的 `127.0.0.1:26210`，在 `build/trader-*` 下创建临时目录和随机离线账号。邮件与低资产样例仅在独立子进程退出后写入。故障场景在临时档案旁建立 `.unsaved`，验证写盘失败时没有成功提示、原文件字节不变、重新启动后余额与配装不变。脚本停服后清理临时目录。

## 旧窗口点击保护（#566）

商人和系统邮件使用与仓库、交易行共用的连接内窗口版本。切换页面后，旧点击不会触发当前页面的购买、出售、领取、删除或扩容操作。编号重复但版本不一致时，服务端重新同步当前窗口。现有余额和物品检查继续生效。

在独立工作树准备导出地图、资源包、`tools/bot` 依赖和 `:platform:minestom:installDist`，依次运行以下回环场景。

```sh
PORT=26210 node tools/minestom/trader-test.js --reused
PORT=26210 node tools/minestom/trader-test.js
PORT=26210 node tools/minestom/trader-test.js --armor
node tools/minestom/hideout-test.js
```

`--reused` 从一个仓库页面开始，实际打开后续窗口直到商人或系统邮件再次使用同一编号。旧版会误扣 ◈920 或误领 ◈350 的测试邮件。回归同时检查旧版本与零版本被拒绝，随后用当前版本重复点击。重连后只有一次购买和一次领取，余额为 ◈149,430。
