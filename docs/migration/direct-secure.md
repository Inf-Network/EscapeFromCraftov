# 从已揭示物资直存安全箱（#380）

本分支提供 `Cargo` 的存入逻辑。Shift 左键的识别、已揭示格校验、箱内余量提交与界面刷新由 #379 统一接入。当前分支尚未启用该点击入口。

## 接线约定

`public int Cargo.protectFromCrate(@Nullable ItemRecord source)` 可用作 `ToIntFunction<ItemRecord>` 回调，即 `bag::protectFromCrate`。方法只接受局内背包，直接改动本局安全箱，返回**已存入的件数**。调用时不需要背包空位或手持槽位。它不会改动或保留传入的记录，也不碰箱子、搜索时钟、个人奖励台账和出发快照。

1. 只在当前有效页面的箱内已揭示格、空光标、Shift 左键分支使用。调用前复核当前席位、未倒地、距离和可交互状态、视图版本、目标格及归属。用箱中实际记录，不能从界面图标重建。
2. 在同一游戏 tick 的受保护转移回调里调用一次。所有可能拒绝转移的检查放在调用前。直存有实际副作用，不能拿它试算，也不能在回调外先直存再检查箱子版本。
3. 共享物资按下表提交。成功后使旧视图失效并重绘。部分转移与全部转移都只推进一次共享修订号。不要重置其他物资的揭示进度或重复计入首次搜索。

| `moved` | 原箱槽位 | 搜索与版本 |
|---|---|---|
| `0` | 原记录不变，不尝试转入携行栏 | 不移除、不推进修订号 |
| `0 < moved < source.amount` | `rest = source.copy()`，仅设置 `rest.amount = source.amount - moved`，替换同一槽位 | 保持该格已揭示，不调用 `clock.remove`，推进修订号 |
| `moved == source.amount` | 移除该条记录 | 按 #379 的整条取走流程同步时钟和修订号 |

基线 `Crate.View.transfer(index, Predicate<ItemRecord>)` 在回调返回 `true` 时会删除整条记录。**共享物资不能把直存结果转换成 `moved > 0` 或 `moved == source.amount` 交给旧布尔回调**。部分成功时前者丢余量，后者留下整条原物资，都会破坏数量守恒。

个人保底奖励由 `PersonalLuck` 创建，数量为 1，带唯一 UID。保留原本的私有领取路径，在校验所有者和原奖励引用后执行 `item -> item.amount == 1 && bag.protectFromCrate(item) == 1`。失败后原奖励仍属于该玩家，成功只消费这一次个人领取机会。不要把个人奖励放回共享列表，也不要扣除共享条目或重发搜索进度。

## 物品与结算规则

- 对照 Paper `LootMenu.intoSecure` 和 `CarryService.secureStore`，与原 `Cargo.protect(int slot)` 共用存入逻辑。按 `size`、`secure-stack` 和安全箱等级计格，先补同源同类已占格，再开新格。刚好满格仍可补齐现有堆叠，超容量旧档则不能再放入。
- 未知、空记录、非正数量、试用品、装备类、带内容的容器均拒绝。单件物品数量异常时，即使没有 UID 也不拆分。普通可拆堆叠按实际容量部分存入。
- UID、附加状态、保险来源、未知扩展等随原记录复制。带此类信息的物品必须能整组装入一个安全箱堆叠，不合并、不拆分。空白 UID 或本局已有同 UID 的记录拒绝直存。免费补给与普通物品分开计算。
- 延续局内独立副本与现有结算流程。阵亡保留安全箱，撤离只计实际存入的增量，作废恢复原配装和安全箱。不要在点击时额外写玩家档案、计收益或发奖。

## 离线验证

2026-12-14，基线 `8e20c8557`。从工作树根目录执行以下回归。

```bash
./gradlew --offline :platform:minestom:test --rerun \
  --tests '*.loot.*Test' --tests '*.SecureOverflowTest' --tests '*.CargoMenuTest' \
  --tests '*.DeploymentPolicyTest' --tests '*.SalvageTest' --tests '*.ExitSettlementTest' \
  --tests '*.LuckInsuranceTest' --tests '*.LuckSettlementTest' --tests '*.RankSettlementTest' \
  --tests '*.RewardSettlementTest' --tests '*.RewardsTest'
```

19 个测试类共 139 项通过，无跳过。`DirectSecureTest` 11 项覆盖满背包、不同来源、旧档超容、异常单件、元数据和 UID、保底奖励失败重试、旧视图、阵亡、撤离及作废。四档安全箱共检查 744 种已用量与来源数量组合。部分直存样例中原始数量 60，补齐已有格 9，新格存入 30，回调返回 39，原箱应留下 21。

共享余量的真实提交、逐格揭示、双人竞争和 Shift 左键的数据包验证待 #379 合并后在本机 26301 执行。本次没有启动服务器或 bot。
