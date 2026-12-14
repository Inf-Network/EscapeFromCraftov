# 行动结算的个人受伤回顾（#422）

正式行动结束后，在「行动结算」点击「受伤记录」，每页最多五条。点「返回结算」回到本局摘要。按本局经过时间从早到晚排列，同一秒内沿用实际发生顺序。最后一条标注「末次」，离线期间的变化标注「离线」。每个席位最多保留最近 12 条，超出时页面会注明截断。没有记录时显示「无」。

## 记录范围

- 生命下降、倒地、倒地期间再次受伤、阵亡、起身及实际恢复生命的变化。时间使用 `Vitals` 的对局 tick 减去 `Seat.started`，按每秒 20 tick 换算。显示值保留至多一位小数，内部保留原值。
- 游戏来源取自已有事件，例如干员交战、守卫名称、区域事件、坠落和失血。来源文本清除控制符并限制在 16 个 Unicode 码点内。回顾不增加其他玩家的身份信息。原有击败者一栏继续沿用结算归属，最后一次状态变化的来源可以与它不同。
- 倒地期间再次受伤只缩短倒地时间时，页面直接说明这一点。阵亡时角色状态被移除，终值显示「阵亡」。拒绝的事件、重复移除、原地读数、无生命变化的恢复操作均不增加记录。主动放弃等结算原因沿用原摘要，不补造伤情。

## 离线状态和整合接口

- `Actions.recap(UUID id)` 转发 `Vitals.recap(UUID id)`，返回 `encounter.vitals.InjuryRecap`。`total()` 为当局累计记录数，`entries()` 是不可修改的有序快照。每条 `Entry` 包含 `tick()`、`source()`、`before()`、`after()`、`result()`、`offline()`。阵亡时 `after()` 为 `null`。尚无记录或对局已经关闭时读取返回 `InjuryRecap.EMPTY`。
- `Vitals.disconnect` 保留席位状态。已有离线变化经过 `damage(State, UUID, double, String)` 时自动记账一次。`Vitals` 内部辅助方法 `record(State s, String cause, double before, Result result)` 读取当前状态，按 `s.player == null` 标记离线。若后续新增独立离线分支，在结果已确定、状态移除前记录一次即可。共用 `damage` 时无需额外调用。直接结束断线席位且未产生生命状态变化的路径不新增条目。
- `Vitals.remove` 后仍能取得本局记录，供异步结算成功后使用。`Game.resultScreen` 从该席位所在的对局按本人 UUID 取快照。`SettlementScreen` 当场固定文本，经过回放或观战后仍核对本人、连接和战报。`Vitals.close` 清空当局缓存。记录不保存玩家对象，也不写入档案或 `/cv report`。
- 沿用原有页面展示条件。行动作废、存档写入失败、离线失踪、训练和练习不新增结算入口。记录页和结算摘要使用同一份快照，每次翻页和返回都重新生成一次性操作令牌。

## 验证

在独立工作树准备 `build/world-content` 和 bot 依赖后执行以下命令。

```sh
(cd tools/bot && npm ci)
./gradlew :core:test :storage:test :platform:minestom:test :platform:minestom:installDist
node tools/minestom/raid-recap-test.js
```

`InjuryRecapTest` 覆盖无效事件、同 tick 顺序、快照与容量、离线失血和重连、倒地超时、队友救援、自救、恢复和原击败归属。`RaidRecapScreenTest` 检查本人战报校验、相对时间、离线标记、来源文本、末次与截断提示。

专项 bot 使用 `build/` 下临时试验场副本、三个随机离线账号和 `127.0.0.1:26422`。测试副本调整出生与撤离位置并移除随机遭遇。验证本人回放和观战结束后才收到一次结算，队友及对手页面无串入，下一局正常撤离时历史已清空。bot 检查原版对话框数据和档案，未验证客户端实际排版。
