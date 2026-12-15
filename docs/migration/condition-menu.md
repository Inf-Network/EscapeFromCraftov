# 行动终端的伤势详情（#370）

正式对局中打开 `/cv`，点击「伤势详情」（无包时为「生命状态」）。倒地期间仍可从行动终端查看。点击「刷新状态」重新读取本局角色数据。点击「返回行动终端」或按 Esc 回到当前行动终端。`/cv vitals` 保留原来的文字回复。

## 页面内容

- 生命、体力、本局倒地次数。角色倒地时显示剩余秒数，队友救援进行中另列救援剩余秒数。
- 出血按程度列出部位，骨折另列一行。同一部位可以同时出现在两行。
- 力竭、严重超重显示在体力旁。计时效果一行列出止痛和肾上腺素的剩余秒数。
- [恢复用品](condition-actions.md)每页三组。倒地期间只可查看、刷新和返回。

每 20 刻检查一次状态。剩余秒数向上取整，倒计时变化保留本页按钮。主动刷新、翻页、退出、结算或换局后，旧按钮失效。正文合并成一个宽 288 像素的文本块，最多两排操作按钮，返回按钮固定在页脚。见 [#612 短屏布局及实测](short-status.md)。

## #370 本地回归记录

在独立工作树中运行。下面的离线命令需要已缓存依赖。

```sh
(cd tools/bot && npm ci --offline --no-audit --no-fund)
./gradlew --offline :platform:minestom:installDist :platform:minestom:test \
  --tests '*ConditionMenuTest' --tests '*VitalsTest' --tests '*DialogViewportTest'
node tools/minestom/encounter-test.js --condition
```

2026-12-14 在 `bf3c83c8c` 基线上完成编译。`ConditionMenuTest` 2 项、`VitalsTest` 29 项、`DialogViewportTest` 3 项全部通过，覆盖伤势变更、快照隔离、计时效果过期、两次倒地及救援和窄屏控件宽度。

`--condition` 在 `127.0.0.1:26299` 启动临时本地图。四名离线 bot 分成两队。两轮均通过正常和倒地详情、刷新后倒计时减少、他人按钮与旧按钮无效、返回终端、结算后页面失效，以及 `/cv vitals` 正常、倒地和大厅回复检查。原有救援、撤离、结算和物资保留检查也通过。

此轮验证覆盖对话框数据和服务端行为。后续原版客户端验证见 [#612](short-status.md)。
