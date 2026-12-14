# 从已揭示物资直存安全箱（#380）

在搜索界面按住 Shift 左键点击已揭示的物品，会直接放进本局安全箱，背包已满也能使用。可拆分的物资只存入能放下的部分，其余留在原箱。没有足够空间时不会改放进背包。普通点击和「全部拾取」仍放进行动背包。

`CrateMenu` 只在物资箱页面接收这项操作。服务端在同一游戏 tick 核对页面、可交互状态、格位、共享版本和个人奖励归属，再用 `Cargo.protectFromCrate` 的实际件数更新箱内余量。部分存入保持该格已揭示，完整取走才移除计时项。个人奖励仅允许按原编号完整领取一次。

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

## 联网验证

执行 `node tools/minestom/direct-secure-test.js`，脚本使用独立的 26301 回环端口。双人测试覆盖满包直存、部分存入、隐藏格拒绝、旧窗口失效、争抢同一叠、个人奖励归属与成功撤离后的盘点。[两轮记录](../../tools/minestom/direct-secure-test-report.md)列出了实际数量和结算结果。
