# 随身物资整理与同类入库（#420）

## 玩家操作

| 在哪里 | 按键 | 结果 |
| --- | --- | --- |
| 大厅 `/cv stash` 或 `/cv loadout` 的任一分类首页 | 点击左下角「一键整理」 | 合并胸挂和背包中的半叠，按类别、品质和整叠价值重新排列。合并腾出格子时提示数量。 |
| 局内 `/cv bag` | 点击左下角「一键整理」 | 只整理当前行动的胸挂和背包。快捷栏、穿戴位、安全箱保持原样。 |
| 大厅仓库下方的随身物品，或右侧快捷栏镜像 | Shift + 左键或右键 | 从随身格按格号依次存入相同物品 ID 的记录。遇到放不下的余量时停止，显示实际入库和剩余件数。 |
| 大厅仓库下方的随身物品 | 普通点击 | 只存这一格。满仓仍可补齐已有半叠。 |

整理按钮沿用 `craftov:ui/info_tidy`，占用上方窗口从零计数的第 45 格。仓库第二页起该格仍是「上一页」。仓库物品上的 Shift 继续用于选择出售，底栏排序只改变仓库视图。`E` 中的 Shift 沿用大厅单格入库。行动中不能把物资存入仓库。

## 与 Paper 的对应关系

- [CarryService.tidy](../../src/main/java/net/infnetwork/snowball/craftov/inventory/CarryService.java#L707) 的操作范围是已解锁的胸挂格 9–17 和背包格 18–35。独立服复用 `Cargo.route` 和物品表，常用补给优先进胸挂，其余物品优先进背包。合并后按类别顺序、品质降序、整叠价值降序放回。相同排序键优先保留原来就在首选区域的记录，连续整理不会来回换位。放不下时保留原布局。
- [StashMenu.onBottomClick](../../src/main/java/net/infnetwork/snowball/craftov/gui/StashMenu.java#L578) 以物品 ID 选出随身栏 0–35 中的同类物品。跳过固定格，不卸下当前穿戴的容器，也不单独取出打包容器中的子项。普通穿戴位单击仍沿用整件打包入库。
- Paper 在入库前按整件占格预检。独立服先补已有半叠，再计算新增占格。满仓有一叠 4/5、身上有一叠 3 时，能存入 1 件，其余 2 件留在原格。后续格不越过这一格继续入库。
- Paper 的个人合成格和搜索菜单也有整理入口。本次在独立服现有仓库和行动背包的空槽提供按钮，没有改原版合成格、搜箱窗口、重量和估价说明。

## 数量、来源与窗口

合并沿用 `Cargo.canMerge`。UID、耐久、附加字段、保险记录、嵌套内容等不能拆开或合并。普通、免费补给和试用来源分开。同类入库先核对来源记录和嵌套 UID，若待移动的 UID 与其他记录重复则拒绝整批。打包容器按 `footprint()` 连同内容一起计格。整理不改变出发保留数量，试用品仍按原规则结算。

`CarrySnapshot` 在开窗时记录各格引用和内容，包含旧档扩展字段。执行前复核当前玩家的 Cargo、窗口、光标和随身快照。任一格被替换或原地改变后，旧操作失效。打开新窗口时旧点击不再生效。整理或入库会解除待确认的出售报价，补齐过的已选堆叠需要重新选择。

一次有效的大厅改动只调用一次现有保存入口。重复整理未改变格位时不写盘。提示反映内存中的实际转移，异步写失败沿用已有断开连接及档案恢复流程。局内只改本局背包，断线重连沿用整理结果，未结算时停服按出发快照作废恢复。

## 本地回归

2026-12-14，在 `f8defef96` 基线上使用 JDK 25、Node 和本树导出的 `build/world-content`。从工作树根目录运行。

```sh
npm ci --offline --ignore-scripts --no-audit --no-fund --prefix tools/bot
./gradlew --offline -Djava.awt.headless=true :platform:minestom:installDist :platform:minestom:test --rerun \
  --tests '*.CarryOrder*Test' --tests '*.CargoMenuTest' --tests '*.Stash*Test' --tests '*.loot.*Test' \
  --tests '*.SecureOverflowTest' --tests '*.MailboxBulkTest' --tests '*.ExitSettlementTest' \
  --tests '*.Trade*Test' --tests '*.SalvageTest' --tests '*.SquadFeedTest' --tests '*.RewardsTest' \
  --tests '*.LuckInsuranceTest' --tests '*.RaidOwnershipTest'
node --check tools/minestom/carry-order-test.js
node tools/minestom/carry-order-test.js
```

- 关联 JUnit 共 27 个类、201 项通过，无跳过。其中 `CarryOrderTest` 8 项、`CarryOrderMenuTest` 4 项，覆盖嵌套 UID、整件占格、旧档扩展、不同来源、余量、重复整理、关闭与延迟点击、光标占用和保存次数。
- Mineflayer 1.21.11 使用随机离线账号及工作树 `build/` 下的临时档案，确认子进程独占 `127.0.0.1:26420` 后才连接。两轮完整脚本均通过。实测整理腾出 2 格，同类 8 件入库 7 件，余下 1 件保持原位。旧出售确认无效，嵌套物品、扩展字段、余额和格位经重登及进程重启复核一致。
- 同一账号进试验场，整理后断线重连，胸挂与背包保持整理结果，磁盘出发快照不变。停服重启后原格位与物资恢复。脚本使用模拟资源包回执核对协议窗口和槽位，未启动图形客户端，未模拟存储故障。
