# 仓库和行动背包的负重与估价（#423）

大厅输入 `/cv stash`，正式行动中输入 `/cv bag`。把鼠标移到窗口上半部分最后一排正中的「仓库」或「行动背包」按钮（从 0 起算第 49 格），无需点击。原版客户端不加载资源包时，这个按钮显示为箱子。仓库里仍可右键打开商人。

## 怎样读明细

| 显示 | 计算范围 |
| --- | --- |
| 负重、舒适和超载阈值 | 读取本服的移动规则。按当前随身物品、穿戴栏和容器里的物品称重。固定外观按移动规则计重一次，终端、仓库、暂存箱和安全箱不计重。 |
| 行动中负重减速 | 大厅显示当前配装进入行动后的预估值。只显示负重产生的减速。默认 32 kg 以内为轻装，超过 32 kg 为超重，超过 50 kg 为超载且无法冲刺。阈值随服内配置变化。 |
| 携带价值和战备值 | 随身物品按物品表估价，考虑数量、耐久、附加物和容器内容。固定外观、终端、试用品和安全箱不贡献战备值。免费补给沿用出发估价，商人收购另计。局内显示当前数值，出发时的扣款和战备记录保持原样。 |
| 安全箱内 | 单独估算当前安全箱内容。把物资从行动背包移入安全箱后，随身重量和估价下降，安全箱估价上升。 |
| 投保 | 大厅提示出发时可投保。行动中仅统计本人本局已投保、与投保快照匹配的随身装备。最终理赔仍由原归属和结算规则决定。 |

对照旧服 [CarryInfo](../../src/main/java/net/infnetwork/snowball/craftov/inventory/CarryInfo.java#L187)。[LoadSummary](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/encounter/movement/LoadSummary.java) 复用 [MovementRules](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/encounter/movement/MovementRules.java) 和 [LootCatalog](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/loot/LootCatalog.java) 的只读计算。穿戴的容器按已展开的格子统计，打包容器沿内容逐层统计。局内试用品依现有移动规则参与称重，估价为零。

明细在页面打开或重绘时计算。存取成功后页面会重绘。若其他事件改变了携带状态，重新打开页面即可查看当前值。没有新增定时刷新、槽位或点击动作。

## 查看单件装备的保险

在行动背包、三行背包的穿戴预览和物品栏中，把鼠标放到装备上即可查看「✔ 本局已投保」。装在背包里的已投保胸挂仍单独计件。穿戴预览和下方物品栏可能展示同一件装备，总数只按实际格内的记录计算。

投保提示按本局付款后保存的玩家编号、行动号、物品编号与唯一编号核对。其他玩家或其他局的保单、缺少原件快照的记录以及试用品均不显示标记。标记只表示本局已经投保，找回仍按撤离结果和保险规则处理。

## 隔离验证

在独立工作树根目录，使用已缓存的 JDK 25、Gradle 和 Node 依赖。两轮脚本依次使用 `127.0.0.1:26423`，只连接本次子进程，使用随机离线名和临时档案，结束时清理。

```sh
npm --prefix tools/bot ci --offline --ignore-scripts --no-audit --no-fund
./gradlew --offline --no-daemon -Djava.awt.headless=true :platform:minestom:installDist :platform:minestom:test --tests '*LoadSummaryTest'
node tools/minestom/load-summary-test.js
node tools/minestom/load-summary-test.js --pack
```

[专项单测](../../platform/minestom/src/test/java/net/infnetwork/snowball/craftov/minestom/encounter/movement/LoadSummaryTest.java) 4 项通过，覆盖固定外观、试用品、免费补给、嵌套与展开、物品身份、安全箱隔离和负重边界。50 kg 显示超重及 14.4% 减速，52 kg 显示超载及 19.4% 减速。

[假人测试](../../tools/minestom/load-summary-test.js) 的无包和模拟加载成功两轮均通过。仓库战备值与 `/cv quote NORMAL` 一致，右键商人仍可用。局内显示两件已投保物品。将两件螺丝钉盒移入安全箱后，负重由 5.55 kg 变为 4.35 kg，携带价值和战备值由 ◈146,600 变为 ◈146,000，安全箱由 ◈1,800 变为 ◈2,400。余额和出发快照未变，结束后安全箱内容仅保存一份。

`--pack` 只模拟资源包回执并核对图标和说明数据。另用加载资源包的 1.21.11 原版客户端，在 1280×960、GUI 缩放 4 下复核仓库和行动背包的完整明细，两张页面均未发生横向裁切。
