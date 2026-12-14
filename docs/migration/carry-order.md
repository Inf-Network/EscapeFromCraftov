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

## 窗口编号回绕复核

Minestom 的窗口编号在 1 到 127 之间循环。旧构建 `4405a6492` 连续打开 127 个新页面后，仓库编号 1 和 `stateId=0` 同时复用。此时重放最早页面下半区的 Shift 点击，实际触发了新页面入库。窗口对象和背包快照只能检查收到点击之后发生的变化，无法单独识别这种历史点击。

- `WindowRevisions` 在每个连接上为每个窗口编号记录下一次可用的版本。仓库、行动背包、安全箱、暂存箱与箱式终端共用计数。该连接第一次使用某编号时，Cargo 页面仍可用 0，箱式终端始终使用正数。其他菜单使用过该编号时也会占用 0，防止旧点击进入后开的 Cargo 页面。换连接重新计数，不写档案。
- 同一页的整窗和单格同步使用相同版本。上、下半区的点击都在分发前校验窗口编号和版本。版本不符时取消操作，若原页仍打开就重发当前内容与光标，重发不换版本。原有的背包快照、实例和席位复核、出售确认与过期点击检查保留。
- 商人、交易行、搜箱等原有窗口仍沿用原协议，本次没有给这些窗口自身增加校验。正数版本到 32767 后从 1 继续。回绕后的点击应使用该页实际收到的 `stateId`，不能一直填写 0。箱式终端此前独立按编号计数，本次只替换其版本分配方式，保留点击检查和页面逻辑。

### 验证结果

- `node tools/minestom/carry-order-test.js` 实际运行两轮各 127 个新窗口。编号 1 的版本依次为 0、1、2，重放历史入库、整理和取出点击均保持当前页及档案原样。终端 11 号槽的旧点击也未取走同编号仓库里的物品。重同步后用 Mineflayer 自带的 `clickWindow` 正常翻页，继续完成入库、重登及作废流程。
- 原有 `cargo-test.js`、`stash-actions-test.js`、`mailbox-bulk-test.js`、`secure-overflow-test.js`、`chest-terminal-test.js` 串行通过。仅在运行时将端口替换为 `26420`，保留原断言和监听检查。箱式终端原有同编号回绕、拒绝旧版和零版本、仓库与安全箱首次使用零版本的断言均通过。
- Minestom 模块除另开随机监听端口的 `PackOriginTest` 外，95 个类共 653 项通过，零跳过。新增窗口测试覆盖同编号复用后的整窗与单格同步、下半区点击、旧页面重同步、普通窗口先占用编号、连接隔离和正数上限回绕。未启动图形客户端。
