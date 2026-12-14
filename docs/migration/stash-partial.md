# 仓库取出时按剩余容量补叠（#507）

## 玩家操作

在大厅 `/cv stash` 或 `/cv loadout` 的普通取出模式中，点击一叠普通可拆物资。先补已有的兼容半叠，再按原规则寻找空格。能放多少就取多少，剩余数量保留在仓库原条目中。若一件都放不下，随身和仓库都不变。

例如，未穿戴背包和胸挂时，五个口袋中有一叠 4/5 的螺丝钉盒，其余四格都已占用。点击仓库里的 5 件螺丝钉盒后，随身变为 5/5，仓库原叠还剩 4 件。再次点击不会减少库存。腾出一格后可取完剩余 4 件。

- 原有左、右键取出规则适用。Shift 点击与多选模式的左键仍用于选择出售。取出会取消已确认过一次的出价。数量变化的条目需要重新选择，其他未变的选择继续保留。
- 一次最多按物品定义的一叠取出，旧档超量部分留在仓库。容量只计算类型匹配且已解锁的携带格。
- 仅对普通、无绑定且可拆分的多件堆叠开放部分取出。单件、容器、带 UID、耐久、保险、未知扩展或附加内容的记录，以及免费补给和试用品沿用原限制。不会拆开唯一编号或复制附加内容。
- 交易行、商人交付、佣金、整件换装、搜箱和暂存箱的规则不变。

## 保存与旧点击

Paper 的 `StashMenu.takeOut` 按实际放入量扣减。原 Minestom 仓库调用 `Cargo.accept`，无法整叠放下时会拒绝所有补叠。现在仓库从选中条目中扣除实际转移量，随身和仓库都只替换受影响的记录。

仓库页面在显示时绑定原始索引、物品引用和字段快照。执行时核对窗口、版本、玩家档案及随身格。`Trade` 在同一份档案草稿中处理两端，提交时停用旧页面，保存成功后才显示实际取出数和余量。保存失败恢复原引用，按已有存档故障流程拒绝同进程重登。处理存储故障并重启后使用最后一次成功保存的档案。

## 独立回归

准备 JDK 25、Node.js、`lsof`、工作树内的 `build/world-content` 和本地依赖缓存。

```sh
npm ci --offline --ignore-scripts --no-audit --no-fund --prefix tools/bot
mkdir -p build/stash-tmp
JAVA_TOOL_OPTIONS="-Djava.awt.headless=true -Djava.io.tmpdir=$PWD/build/stash-tmp" \
  ./gradlew --offline :platform:minestom:test --tests '*Stash*Test' --tests '*Cargo*Test' \
  --tests '*Carrier*Test' --tests '*TradeTest' :platform:minestom:installDist
node tools/minestom/stash-actions-test.js --partial
node tools/minestom/stash-actions-test.js --carrier
```

`StashPartialTest` 核对不同容量、多个半叠、旧档超量和不可拆记录。`StashMenuTest` 核对点击排队期间的原格变化、同价替换、关窗、重复提交、档案回滚和重开结果。

`--partial` 使用回环 26867 和一次性离线账号。初始随身 4 件，仓库两叠各 5 件。部分取出、重连、取完第一叠、同位置旧窗口重放及重启后，总数始终为 14。故障场景在临时目录创建 `.json.unsaved`，核对没有成功提示或提前重绘，原档字节不变。`--carrier` 在回环 26861 复测仓库原有出售和容器操作。脚本结束后关闭自建进程，删除临时档案。
