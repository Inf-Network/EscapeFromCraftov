# 安全箱旧档取回与暂存（#349）

## 玩家操作

在大厅或局内打开 `/cv secure`。点击上方物品或相邻的占用格取回，点击下方携行栏存入。旧档超出当前容量时仍能逐件取回，降到容量以内前禁止存入。总占格超过 9 时，每条记录显示一个图标。超过 45 条时可翻页，移走最后一页的末条会自动退回有效页。

- **正常物品**每次最多取一组。优先补齐携行栏里可合并的物品，再用可用空格。取走多少就扣多少。比如安全箱有 13 个螺丝，当前每组上限 5，携行栏只差 1 个就满时，本次取出 1 个，原格还剩 12 个。完全放不下时两边不变。
- **未知物品**显示原编号和数量，点击后整条转入暂存箱。大厅可通过 `/cv mailbox` 查看。按相同方式保留数量异常、内含子物品或拆分会复制唯一编号的旧记录。数量非正的记录停留在暂存箱，禁止用入库操作将其消掉。
- **局内操作**保留在本局独立背包内。断线重连沿用原进度。撤离和阵亡都会把待暂存记录写入档案。阵亡时，已取到身上的普通物品照常失去，安全箱剩余数量保留。对局作废恢复出发前快照，待暂存记录不会再发一份。

## 对照与持久化

Paper 的 `SecureMenu.take` 按交付前后的差额扣减，`CarryService.secureLayout` 在超过九格时紧凑显示，缺少物品定义时经 `CarryService.mail` 暂存。Minestom 复用 `Cargo` 的格位、堆叠及容量规则。仅安全箱取回允许部分合并，搜箱仍需整组放下，商人交付保留原有仓库溢出规则。

`CargoMenu` 对安全箱保存本次显示的记录引用。窗口、当前背包及原记录均匹配时才能执行。部分取回会用新记录保存余量，旧点击无法再次扣减或取走移到同一位置的下一件。转暂存时直接复制档案记录，保留数量、UID、嵌套内容和扩展字段，沿用既有试用品过滤、局内投保标记清理和旧外观转换。不会从菜单图标反推档案。

大厅沿用现有异步存档。写失败时服务器断开该玩家，磁盘仍为上一次成功提交的内容。移除故障后同一进程仍拒绝读取该失败档案，需重启后再操作。局内暂存与普通携行溢出分开，随 `Accounts.settle` 一同提交。写失败会恢复结算前的档案引用，重启按未结对局作废处理。

## 验证记录

2026-12-14，基线 `ae16972b0`。从工作树根目录执行，使用本树已有 `build/world-content` 地图与本地缓存依赖。

```bash
./gradlew --offline :platform:minestom:installDist :platform:minestom:test --rerun \
  --tests '*.SecureOverflowTest' --tests '*.Cargo*Test' --tests '*.loot.*Test' \
  --tests '*.TraderTest' --tests '*.HideoutTest' --tests '*.PresetsTest' \
  --tests '*SettlementTest' --tests '*.SalvageTest' --tests '*.LuckInsuranceTest' \
  --tests '*.MarketAccountsTest' --tests '*.RewardsTest'
npm ci --offline --ignore-scripts --no-audit --no-fund --prefix tools/bot
node tools/minestom/secure-overflow-test.js
```

- 21 个 JUnit 类共 149 项通过，无跳过。新增 `SecureOverflowTest` 9 项，覆盖大堆叠、旧字段、防重复、满包、极端数量、撤离、阵亡、作废和结算写失败。故障测试对比磁盘原字节和内存档案，连续两次重开后确认只发生一次作废补偿。
- mineflayer 脚本仅启动自己的 `127.0.0.1:26292` 子进程，在本树 `build/` 下临时生成六份随机离线账号档案。验证双击与旧窗重放、占用格、46 条旧记录翻页、部分取回和满包拒绝。插入临时 `.unsaved` 标记触发写失败，确认断线、拒绝重登、重启后仅成功转入一次。另在导出试验场验证局内重连、放弃结算和关服作废。脚本结束后关闭自己的进程并清理临时档案。
