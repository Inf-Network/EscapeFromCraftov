# 小队菜单与邀请（#356）

## 玩家操作

在大厅打开战术终端的「小队」，也可以直接输入 `/cv party`、`/party` 或 `/squad`。页面显示队长、队员、自己和当前人数。单人可以直接邀请其他玩家。

- 队长在可邀请列表里查看编号和全名，点击对应的「邀请 1」等按钮。每页最多 6 人，按显示名排序，支持翻页和刷新。已组队、行动、练习、回放、交易或转场的玩家不会出现在候选列表。仍在大厅独自等待匹配的玩家可以收到普通邀请。
- 收到邀请后，可点击聊天中的绿色「接受」，或在小队页点「接受邀请」。已打开的小队页可点「刷新」查看新邀请和剩余秒数。沿用原包的 `craftov:ui.invite` 提示音。无资源包时仍可用文字和原版对话框操作。
- 每队最多 3 人。队长可以移除指定队员，成员可以离队。队长离开时，按加入顺序由下一位接任。只剩一人时恢复单人状态。离队和移除沿用护航委托的离队处理。
- 保留 `/party invite <玩家>`、`/party accept`、`/party kick <玩家>`、`/party leave`。这些子命令也可用 `/cv party` 或 `/squad` 前缀。直接输入 `accept` 接受当前最新的有效邀请。

## 有效期与名单

Paper `MatchService.invite` 发送可点击的接受消息，邀请有效期为 60 秒。独立服沿用 `Parties` 的 1200 个服务器 tick，正常 20 TPS 时约一分钟。到期 tick 起拒绝加入。刷新只更新显示，不能延长时限。

聊天链接和菜单接受按钮都绑定接收人及单次邀请编号。新邀请覆盖旧邀请，即使邀请人相同，旧链接也不能接受新邀请。成功加入后清除自己的邀请。离队、在大厅断线或进入练习会清理相关邀请。接受时复核队长身份、在线状态、队伍人数和忙碌状态，两人同时接受最后一个席位时只有一人能加入。

菜单沿用 `TerminalMenu` 的当前连接、页面和实例校验。候选按钮绑定当时的玩家连接，目标重连后要刷新。改动队伍前再核对名单，旧移除按钮不会作用到替补成员。多人匹配或行动中页面只读。独自等待时可以[接受邀请](invite-check.md)，成功才取消自己的匹配。队友忙碌或离线时，已回大厅且空闲的成员可以[自行离队](settled-party.md)，普通邀请和在线移除仍锁定。原局断线等待重连时，另可[接任离线队长及移出离线队员](party-succession.md)。直接用 `/party invite` 操作时保留已打开的部署预览，提交时若名单变化则重新显示并要求确认。

## 320 px 与验证

小队页使用 `TerminalDialog`。正文宽 288 px，全名在正文中换行，固定按钮只显示操作和编号。三列按钮和两处间距合计 `3 × 92 + 2 × 10 = 296 px`，适配 320 px 界面两侧各预留 10 px 的布局。#356 验证覆盖对话框结构和实际下发的数据包。#598 另用原版客户端检查了 320 × 180 下独自排队时的邀请与入队页面。

2026-12-14，基线 `bca544c0c`。从本工作树根目录运行，使用已有 `build/world-content` 地图和本地依赖缓存。

```bash
./gradlew --offline :platform:minestom:installDist :platform:minestom:test --rerun \
  --tests '*.PartyMenuTest' --tests '*.DialogViewportTest' --tests '*.PracticeSocialTest' \
  --tests '*.EscortAccountsTest' --tests '*.SquadTabTest' --tests '*.DeploymentPolicyTest' \
  --tests '*.ContractsTest' :core:test --rerun --tests '*.PartyQueueTest' --tests '*.MatchQueueTest'
npm ci --offline --ignore-scripts --prefix tools/bot --no-audit --no-fund
node tools/minestom/party-menu-test.js
```

- JUnit 共 53 项通过，无跳过。核心匹配 16 项，Minestom 37 项，其中 `PartyMenuTest` 8 项覆盖过期边界、同一人重邀、跨玩家旧链接、离队与接任、最后席位、重连、私有场景、同名长名和分页尺寸。
- mineflayer 只在本树的 `build/` 临时目录生成四名随机离线玩家，等待自己启动的进程确认监听 `127.0.0.1:26293` 后连接。实际读取聊天点击命令和终端按钮，验证重复与跨玩家点击、邀请替换、部署页重新确认、踢人、离队、接任、返回终端和各命令前缀。两人进入导出试验场，活动档案显示同一局，第三人无法中途加入。结束后关闭子进程并删除临时档案。
