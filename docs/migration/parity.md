# Paper → Minestom / INF 玩家迁移验收清单（#408）

> 这是 `4e3f5a17d` 的历史清单。请先查阅[当前迁移验收记录](acceptance.md)，其中区分已部署、隔离实测和仍待核对的项目。

**核对基线 `4e3f5a17d`，2026-12-14。** 旧行为取同一提交中仍保留的 Paper 源码。普通玩家可以用原版客户端从机库进入对局、搜取物资并结算。INF 提供额外的显示和快捷键。迁移时优先处理误放弃、断线期间的对局公平和队友识别。若入口使用 UniversalAuth，还要先确认允许进入的版本。

本次只读源码和仓库内的验证记录，未启动客户端、服务器或代理。**已验证**只认有明确结果的具体场景，标出实机、假人或离线检查。**部分可用**表示入口可达，仍有限制或缺实测记录。**尚缺**列出旧操作在此提交无法完成的部分。**非移植范围**说明由谁承接。下文的待验动作均未计为通过，历史结果不能直接当成本提交的全量回归。

**其他分支不计入。** #392 的可选箱式终端与部署页、#393 的名牌与队友轮廓，以及 #404–407 涉及的小队动态、排队反馈、配置覆盖和长时间对局测试，均需合入后另验。此处只认冻结基线里的实现和证据。

## 基线之后的变化

以下更新单独列出，方便判断下表哪些问题仍需处理。表内证据对应上面的原始版本。

- #392 的[箱式终端](chest-terminal.md)和 #393 的[队友轮廓与名牌](squad-view.md)已合入并部署。原版 1.21.11、26.4 在同一代理下验证了异队隐藏、同队名牌和轮廓。隔墙画面仍需单独核对。
- #404 的[匹配进度](queue-feedback.md)和 #407 的[外部玩法配置](config-override.md)已部署到独立测试服，默认配置保持不变。
- #406 的[持续负载报告](../benchmarks/raid-406.md)记录了同一进程的 41 轮测试。没有同玩法 Paper 配对数据，无法推算相对性能倍数。

- #405 通过三人转手与六人分队回归，详见[小队物资与状态播报](squad-feed.md)。#409 的[无包物品栏](inventory-fallback.md)已核对原版显示、存取及加载后的刷新。
- #414 让 `/cv leave` 先显示[放弃确认页](terminal.md)，明确输入 `/cv leave confirm` 才直接放弃。已验证取消、重连旧页面和重复确认。下表中的旧版误放弃问题保留作差距记录。

- #419 和 #424 恢复了[原局重连保护](rejoin-grace.md)与[断线角色状态](disconnect-avatar.md)。重连保护覆盖已有的持续失血，离线角色与本人共用原局生命和结算。完整装备外观、守卫主动选择留场角色及范围效果仍待补齐。
- #420 和 #423 恢复了[一键整理和同类入库](carry-order.md)及[负重估值明细](load-summary.md)。操作入口在仓库和行动背包，同类批存限大厅仓库。
- #421 的[伤势详情](condition-actions.md)会随状态变化刷新，可选中随身恢复用品。#422 的[个人回顾](raid-recap.md)在当局结算页显示最近 12 条变化，历史战报只保留摘要。

- #431 的[地面交接](ground-handoff.md)和 #432 的[搜箱数字键](crate-keys.md)已恢复普通物资不经共享箱的转交和满包换位。光标拖放及带内容的容器换装仍有差距。
- #433 的 [INF 1.4.1](inf-ui.md) 调整了窄屏布局。#435 增加了[多尺寸选图实测](terminal.md)，#436 为[场景物资箱](crate-visual.md)增加了无包外观。
- #434 的[同机配对报告](../benchmarks/paired-434.md)对比八人进入两局后的短时移动开销，未覆盖长局及完整结算负载。
- #453 的[独立认证入口复验](limbo.md#264-候选构建复验453)保留旧版拒绝 26.4 的对照。候选版七个客户端均显示注册提示，26.3 和 26.4 通过两次站地检查。
- #463 的[隔离认证对局](auth-play.md)验证两个端点版本的注册、转服、同队匹配、原局登录和单次放弃结算。共享代理未切换。
- #470 以相同的候选认证组合分别核对七个原版客户端的单人注册、重连和唯一放弃结算。[七次独立运行记录](evidence/auth-matrix-470.txt)各包含两次转入和两次退出，未覆盖正版绑定和成功撤离。

## 先验这几项

| 优先级 | 玩家影响和现有证据 | 通过条件 |
| --- | --- | --- |
| P1 误放弃 | [Paper 的 `/cv leave`](../../src/main/java/net/infnetwork/snowball/craftov/command/CraftovCommand.java#L81) 只取消匹配。主线在[可操作的正式对局](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/Game.java#L1388)中[直接结束行动](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/Game.java#L838)，未保护物资会丢失。排队可用 `/cv cancel`。只有[终端按钮](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/TerminalMenu.java#L101)先展示后果。 | 在排队末秒发送取消，分别让服务端在开局前、落地后收到。前者退队，后者应提示或要求确认。取消确认不结算，明确放弃只记一场。分别回归练习退出和停止观战。 |
| P1 断线留场 | [Paper 替身可独立受击](../../src/main/java/net/infnetwork/snowball/craftov/raid/RaidManager.java#L2018)。当前[留场角色](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/DisconnectAvatar.java#L81)只展示，原有状态仍计时。[已知差异](disconnect-avatar.md#L25)还包括重连后两秒双向保护。 | 普通断线后，分别在留场角色存活、阵亡、重连期限届满时尝试续局。核对只能续局或结算一次、遗留物只出现一份、重连保护按期结束。另测倒地和交战断线立即结算。 |
| P1 小队识别 | [Paper 同队标识](../../src/main/java/net/infnetwork/snowball/craftov/match/SquadViewService.java#L96)覆盖场景内角色。[主线 Tab](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/SquadTab.java)管理名单与显示名。[双端实机](versions.md#L48)已观察到异队名牌仍可见。 | 同图开两局，同局分两队。检查同队轮廓、异队名牌隐藏、不同局互不可见。重连、观战切换、转场和返厅后逐项查残留，并确认代理页眉仍在。 |
| P1 采用该认证入口时 | [离线代理七版通过](versions.md#L5)的范围大于[实测 UniversalAuth 首屏](limbo.md#L3)。该构建明确拒绝 26.4，另六版只看到注册提示。 | 对外列明入口和版本限制。若要承诺某版本可玩，需有该组合进入后端、完成一局和重连的记录。不能用看到提示或脚本按预期复现拒绝代替。 |
| P2 持续反馈与整理 | 队友动态、匹配进度、携带物整理和伤势操作仍有缺口。 | 见下方「尚缺」，先验常用动作，再验展示细节。 |

## 从哪里进入

- Paper 从[插件注册](../../src/main/java/net/infnetwork/snowball/craftov/CraftovPlugin.java#L132)、[命令](../../src/main/java/net/infnetwork/snowball/craftov/command/CraftovCommand.java#L45)和[菜单分发](../../src/main/java/net/infnetwork/snowball/craftov/gui/MenuService.java#L85)追到[大厅](../../src/main/java/net/infnetwork/snowball/craftov/gui/MainMenu.java#L145)及[局内终端](../../src/main/java/net/infnetwork/snowball/craftov/gui/TerminalMenu.java#L88)。同名按钮还要核对实际执行的操作。
- Minestom 的[交互与命令注册](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/Server.java#L192)接 `/craftov`、`/cv`、`/sdz` 和 `/party`、`/squad`。[右键机库站点](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/Game.java#L352)和[命令分流](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/Game.java#L777)按玩家所在实例、连接和阶段决定是否能操作。回放、练习先接管指令。正式局的 `/cv` 打开[行动终端](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/TerminalMenu.java#L86)，大厅打开[战术终端](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/TerminalMenu.java#L116)。
- [INF 1.4.0](inf-ui.md)对应 Minecraft 1.21.11 Fabric。[客户端入口](../../client/src/main/java/net/infnetwork/snowball/craftov/client/InfClient.java#L45)注册[菜单按键](../../client/src/main/java/net/infnetwork/snowball/craftov/client/MenuKeys.java#L54)，最终仍向服务端发命令。以下普通服验收均应保留无模组路径。拒绝资源包、未装 INF 和未通过比赛登记是三种独立条件。

## 已验证 · 只覆盖表中结果

| Paper 玩家操作 | 主线入口与可核对结果 | 留存证据及限制 |
| --- | --- | --- |
| [简报、机库、部署](../../src/main/java/net/infnetwork/snowball/craftov/gui/DeployMenu.java) | 关闭简报，`/cv` → 开始行动 → 锈港切到试验场 → 匹配 → 查看地形、HUD 和终端 → 放弃 → 关结算页 → `/cv status` 确认已回大厅。每份档案一条放弃战报，无活动快照。 | [七版实机](versions.md#L3)在 `8e20c8557`、`7cfdc530f` 两轮覆盖 1.21.11、26.1、26.1.1、26.1.2、26.2、26.3、26.4。26.2 另验原局原队重连。只走离线代理和放弃路径。 |
| [组队及行动名单](../../src/main/java/net/infnetwork/snowball/craftov/match/MatchService.java) | [大厅组队](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/Parties.java#L82)前后各打一局，同局异队各列自己，小队消息隔离，同队则互列且双向可见。两次返厅各两份战报。 | [1.21.11 与 26.4 同场实机](versions.md#L43)，含大厅进退提示。世界内名牌见 P1。 |
| [搜箱与安全箱](../../src/main/java/net/infnetwork/snowball/craftov/raid/LootMenu.java#L337) | [逐格揭示](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/loot/Crate.java#L162)后点击拾取，满包仍可 Shift 左键[直存安全箱](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/loot/Crates.java#L261)。一轮共享 32 件，甲只补 1 件，乙取余下 31 件。两人步行撤离，重读档案数量一致。 | [两轮假人明细](../../tools/minestom/direct-secure-test-report.md#L5)含搜索暂停、重连、未揭示格、旧窗口和同时点击。覆盖真实撤离，与七版放弃测试分开计。 |
| [物资交接](../../src/main/java/net/infnetwork/snowball/craftov/raid/RaidManager.java#L3573) | 仅验[共享箱交接](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/loot/SharedDeposit.java#L79)。普通箱或落地空投中，Shift 左键点击下方携行栏，放回本局新获的整叠普通物品。另一人部分取走再直存，余量 5 → 4 → 3。队友先带出，原玩家作废不复制物资。 | [假人数量及归属](shared-deposit.md#L18)。箱子也向其他队开放。出发存量、个人奖励、试用品、投保物和带唯一编号的物品、装有内容的容器等不开放交接。 |
| [交易行](../../src/main/java/net/infnetwork/snowball/craftov/gui/MarketMenu.java) | `/cv market` 进入[搜索框](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/MarketSearch.java#L67)，输入「螺丝」，重开保留关键词，Esc 和返回回到筛选结果。另核对翻页、过期页面、离线卖家和并发购买。 | [1.21.11 无包实机及假人](market-search.md#L27)，未验其他版本输入法。成交另见[市场规则](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/market/MarketRules.java#L99)。 |
| [藏身处](../../src/main/java/net/infnetwork/snowball/craftov/economy/HideoutService.java) | `/cv hideout` 或 `/cv expand` 查看[设施](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/HideoutMenu.java#L43)和[扩容](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/trader/Hideout.java#L128)，核对四项设施、仓库与安全箱容量及报价。 | [1.21.11 带包实机](hideout.md#L48)确认页面。离线产出、旧草稿与失败回滚另有脚本。 |
| [任务](../../src/main/java/net/infnetwork/snowball/craftov/task/TaskService.java)、[赛季](../../src/main/java/net/infnetwork/snowball/craftov/rank/SeasonService.java)、[收藏](../../src/main/java/net/infnetwork/snowball/craftov/rank/CollectionService.java) | `/cv tasks`、`/cv season`、`/cv collection` 进入[奖励页](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/RewardsMenu.java)。原版换任务、领物品、翻页，INF 领块币。收藏页只读，成功带出才收录。 | [原版和 INF 实机](reward-ui.md#L37)在 1600×900、缩放 3 下核对，另验原版拒包与旧包的文字回退。 |
| [护航](../../src/main/java/net/infnetwork/snowball/craftov/escort/EscortService.java) | `/cv escort` → [委托与托管](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/escort/Contracts.java#L208) → 退队、失踪、成功分账、失败退款。中断重启两次，已发布的付款或退款只入账一次。 | [护航结果表](escort.md)含 9 组假人与分步中断测试。部署时序部分由单测覆盖。 |
| [保险](../../src/main/java/net/infnetwork/snowball/craftov/economy/InsuranceService.java)与[个人运气](../../src/main/java/net/infnetwork/snowball/craftov/luck/LuckService.java) | 原主阵亡离线，其他人带出遗留物。[归属处理](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/Salvage.java)按开局关系撤销相应待赔，独立搜到的同类物资保留收益，关局后重复启动不重发。 | [同队、异队假人账目](salvage.md)使用临时固定产出和测试费率。不能据此推定正式经济平衡。 |
| 旧档登录与[市场成交](../../src/main/java/net/infnetwork/snowball/craftov/economy/MarketService.java) | [离线转换](../../tools/minestom/offline-import/PaperImport.java)后用合成档案成交，买家支付 50,000，离线卖家收 47,500，重启后物品唯一编号、扩展字段、余额与挂单一致。 | [19 组离线回归和两人假人](offline-import.md#L66)。转换后市场文件 128 MiB 可发布，多 1 字节拒绝。只证明合成样本。 |

## 部分可用 · 入口已接，以下仍需验收

表内链接指向处理代码、复跑脚本或专项说明。「待验」描述下一轮判据。脚本存在只说明可以复跑，不能据此给该场景打勾。

### 从新手到开局

| Paper 路径 | 当前实际可达 | 待验动作与证据 |
| --- | --- | --- |
| [个人引导](../../src/main/java/net/infnetwork/snowball/craftov/lobby/TutorialService.java#L366) | [首次进服](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/Game.java#L427)或 `/cv guide` 打开三页简报。`start` 开启[个人站点提示](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/GuideWaypoints.java#L51)，`skip` 静音后仍能积累六步。 | 两人选不同目标，一人静音。转身、到站、开菜单、转场和重连，互不显示旧提示。[引导脚本](../../tools/minestom/guide-waypoint-test.js)模拟包回执，[箭头间距与缩放](guide-waypoint.md#L31)待实机。 |
| [训练与结束页](../../src/main/java/net/infnetwork/snowball/craftov/raid/TrainingService.java) | `/cv training` 需训练模板，完成引导后仍可用命令进入。`/cv range` 进入个人练习。[结束处理](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/Game.java#L747)只在训练成功、主动退出、超时时展示[六课结果](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/TrainingSummary.java#L23)。 | [早期练习联测](training.md)已记录通过。按[训练清单脚本](../../tools/minestom/training-summary-test.js#L241)再验中途断开不补弹、两次成功只奖一次、无正式战报。练习期间旧挂单成交，返厅保留货款与原配装，试用品清零。 |
| [邀请与报名](../../src/main/java/net/infnetwork/snowball/craftov/match/MatchService.java) | `/party` 的[邀请页](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/PartyMenu.java)和[补全](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/CommandCompletion.java#L128)受大厅状态约束。队长从[部署预览](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/TerminalMenu.java#L211)报名。按[地图和难度](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/Game.java#L1064)入池，[普通和排位共池](../../core/src/main/java/net/infnetwork/snowball/craftov/core/match/MatchQueue.java#L17)，按报名选择结分，[补位](../../core/src/main/java/net/infnetwork/snowball/craftov/core/match/PartyQueue.java)不开放中途加入。 | 旧邀请、同一人重邀、最后一席并发、预览后换队、名单变化重确认。异队混排后查各自积分，进局后补全不暴露其他局。[邀请脚本](../../tools/minestom/party-menu-test.js)、[补全脚本](../../tools/minestom/completion-test.js)、[匹配流程](../../tools/minestom/smoke.js)。 |
| [保险与入场](../../src/main/java/net/infnetwork/snowball/craftov/economy/InsuranceService.java) | 大厅 `/cv quote SECRET` 查报价，`/cv insurance on` 开启。[入场规则](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/DeploymentPolicy.java#L115)配合[出发存档](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/Accounts.java#L389)，不足以支付保费时仍可不投保入场。 | [保险规则](insurance.md)与[专项脚本](../../tools/minestom/insurance-test.js)。报名后改变余额，核对出发复查、单次扣款、断线续局不重扣。第一局待赔时开第二局，理赔到期只移入一次暂存箱。 |

### 行动、退出和结算

| Paper 路径 | 当前实际可达 | 待验动作与证据 |
| --- | --- | --- |
| [地图事件](../../src/main/java/net/infnetwork/snowball/craftov/raid/RaidEvents.java) | [局内覆盖](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/world/RaidBlocks.java)、[事件](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/RaidEvents.java#L155)与[守卫搜箱](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/encounter/ai/Guards.java#L416)依赖地图内容。小平台无法代表导出地图的路径和交互。 | 同图双局，一局开门、改动临时方块、触发事件，另一局与新局保持原状。守卫与玩家争取同一条物资，合计只有一份。[地图脚本](../../tools/minestom/mapplay-test.js)、[守卫脚本](../../tools/minestom/npc-loot-test.js)。 |
| [干员](../../src/main/java/net/infnetwork/snowball/craftov/gui/OperatorMenu.java)、[体力](../../src/main/java/net/infnetwork/snowball/craftov/combat/StaminaService.java)与救援 | 大厅 `/cv operator` 选角色，局内 `/cv skill`。通过[行动处理](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/encounter/Actions.java#L47)、[技能](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/operator/Skills.java)和[体力](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/encounter/movement/Endurance.java)判断状态，右键倒地队友救援。 | 同队保护、倒地禁止撤离与技能、救援中断、负重变化、断线和下一局冷却。见[遭遇](../../tools/minestom/encounter-test.js)、[移动](../../tools/minestom/locomotion-test.js)和[干员](../../tools/minestom/operator-test.js)脚本。待验原版与 INF 同场反馈。 |
| [撤离点](../../src/main/java/net/infnetwork/snowball/craftov/raid/ExtractPoint.java) | `/cv exits` 或终端 → [撤离点情报](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/Game.java#L649)。详情手动刷新，[公共窗口与个人资格](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/RaidExits.java#L149)独立判断，打开页面仍会计时。 | 两人争最后一席、余额不足、本人携带限制、电闸重复操作、离圈重进、倒地和倒计时同刻到达。核对只有有效撤离者付费并占额。[撤离脚本](../../tools/minestom/exits-test.js)、[情报脚本](../../tools/minestom/raid-info-test.js)。 |
| [断线与重连](../../src/main/java/net/infnetwork/snowball/craftov/raid/RaidManager.java#L3292) | [断开处理](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/Game.java#L558)保留普通席位，倒地或交战退出走阵亡，超时失踪。首次部署未完成、等待写盘和观战属于不同阶段。 | [断线脚本](../../tools/minestom/disconnect-avatar-test.js)覆盖转场、超时和故障。复核加载中再断开不延长时限，[结算成功](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/Game.java#L1823)前无遗留物，已结算后重登无第二份战报。独立受击差异见 P1。 |
| [悬赏](../../src/main/java/net/infnetwork/snowball/craftov/economy/BountyService.java)及跨档案结算 | `/cv bounty` 追加，[悬赏规则](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/bounty/Bounties.java#L66)区分玩家出资与榜首奖励。[结算入口](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/Game.java#L1759)等待归属确认，[账号结算](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/Accounts.java#L551)与[作废恢复](../../storage/src/main/java/net/infnetwork/snowball/craftov/storage/RaidRecovery.java#L65)分别处理。 | [悬赏](../../tools/minestom/bounty-test.js)、[遗留物](../../tools/minestom/salvage-test.js)、[护航](../../tools/minestom/escort-test.js)、[恢复](../../tools/minestom/storage-test.js)有分项检查。待同局叠加三笔，延迟确认后中断两次。核对总账、已转移物扣除、已结算者不回退、未结算者恢复出发状态并退费、只补偿一次且不理赔。 |
| [回放](../../src/main/java/net/infnetwork/snowball/craftov/replay/ReplayService.java)与[结算页](../../src/main/java/net/infnetwork/snowball/craftov/gui/SettlementMenu.java#L90) | 阵亡有有效记录才进[独立回放](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/replay/ReplayRoom.java#L104)，随后跟随开局同队的在场成员。Shift 跳过，`/cv leave` 结束观看。返厅看[结算摘要](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/SettlementScreen.java#L40)。 | [回放脚本](../../tools/minestom/replay-test.js)、[结算脚本](../../tools/minestom/settlement-screen-test.js)。同图并行，切换队友、断开和返厅，无跨局角色或旧镜头。检查小屏滚动及旧按钮，不能因重看重复发放。回放只重建有限场景。 |

### 背包、长期进度与客户端

| Paper 路径 | 当前实际可达 | 待验动作与证据 |
| --- | --- | --- |
| [仓库](../../src/main/java/net/infnetwork/snowball/craftov/gui/StashMenu.java)及[邮件](../../src/main/java/net/infnetwork/snowball/craftov/gui/MailMenu.java#L73) | 大厅 `/cv stash`，行动中 `/cv bag`，两处可按状态打开 `/cv secure`。`/cv mail` 领系统邮件，`/cv mailbox` 管物品暂存。[批量领取](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/loot/Cargo.java#L467)按整条入库，遇到放不下的条目即停。 | [仓库](../../tools/minestom/stash-actions-test.js)、[暂存箱](../../tools/minestom/mailbox-bulk-test.js)、[满仓](../../tools/minestom/secure-overflow-test.js)。旧记录、嵌套内容、重复编号、跨页连点、写入失败后重登，检查物品总量、附加字段及原顺序。 |
| [商人](../../src/main/java/net/infnetwork/snowball/craftov/economy/TraderService.java)、[方案](../../src/main/java/net/infnetwork/snowball/craftov/gui/PresetMenu.java)与[外观](../../src/main/java/net/infnetwork/snowball/craftov/gui/SkinMenu.java) | `/cv trader` 提供买卖和[维修](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/trader/Trader.java#L113)，`/cv kit` 补给。`/cv presets` 进入[方案处理](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/cosmetic/Presets.java#L88)，`/cv skins` 进[静态预览](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/CosmeticMenu.java#L34)。 | 旧报价、余额不足、缺货、重复购买和重启后确认选择。按[交易提交](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/trader/Trade.java#L136)核对失败回滚。见[商人脚本](../../tools/minestom/trader-test.js)、[外观脚本](../../tools/minestom/cosmetic-test.js)。点券取本地档案。 |
| [排位页](../../src/main/java/net/infnetwork/snowball/craftov/gui/RankMenu.java) | `/cv rank` 只回文字。终端 → 排位战绩 → [最近 20 场](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/RankPanel.java#L137)，或 `/cv report 1` 查最新。榜单用[档案索引](../../storage/src/main/java/net/infnetwork/snowball/craftov/storage/RankIndex.java)。 | [排名脚本](../../tools/minestom/rank-panel-test.js)。翻页和重返列表位置正确，旧战报无净收益字段也可读，显示名与榜单更新正确，其他玩家不能打开本人的明细。 |
| [原版状态提示](../../src/main/java/net/infnetwork/snowball/craftov/hud/HudService.java)与 INF 增强 | [原版 HUD](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/hud/RaidHud.java#L101)按连接配合[能力协商](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/ClientLink.java#L37)及[INF 绘制](../../client/src/main/java/net/infnetwork/snowball/craftov/client/RaidOverlay.java)。确认接管后隐藏重复项，局内 60 tick 未续期先清屏再回退。M 打开终端，B 在大厅进仓库、排队无动作、局内进背包。 | [原版检查](vanilla-hud.md)、[模拟协商](../../tools/minestom/inf-hud-test.js)与[按键单测](../../client/src/test/java/net/infnetwork/snowball/craftov/client/MenuKeysTest.java)分开看。待 1.4.0 实机验长按、聊天和练习限制、握手过期、与原版同队、倒地、重连及返厅。七版原版记录不覆盖 Fabric。 |

## 尚缺 · 除上述 P1 外，按影响排序

| 旧版具体操作 | `4e3f5a17d` 的差异 | 补齐后怎样验 |
| --- | --- | --- |
| P2 [小队动态](../../src/main/java/net/infnetwork/snowball/craftov/raid/RaidManager.java#L2162)和[高品质发现提醒](../../src/main/java/net/infnetwork/snowball/craftov/raid/RaidManager.java#L3782) | 现有[个人确认和大厅收藏公告](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/Game.java#L1830)、受限的悬赏提示和小队状态，仍缺覆盖队友与观战者的完整行动动态。 | 同队、异队、正在观战和大厅各一人，分别核对归属、稀有发现与重复通知。大厅只收应公开的带出结果。 |
| P2 [排队实时进度](../../src/main/java/net/infnetwork/snowball/craftov/match/MatchService.java#L394) | 有[报名提示](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/Game.java#L1097)、取消页和[匹配中状态](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/Game.java#L898)。看不到连续更新的等待时间、同池人数、队数上限和出发倒计时。 | 两个难度同时排，中途有人退队。池内数字及时更新，取消、开局和掉线后不残留。 |
| P2 [携带物一键整理](../../src/main/java/net/infnetwork/snowball/craftov/inventory/CarryService.java#L707)、[同类批存](../../src/main/java/net/infnetwork/snowball/craftov/gui/StashMenu.java#L590)、[估值和负重](../../src/main/java/net/infnetwork/snowball/craftov/inventory/CarryInfo.java#L187) | [仓库排序](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/StashActions.java)改变视图，[单格移动](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/CargoMenu.java#L188)不能完成原批量操作。[原版侧栏](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/hud/StatusPanel.java#L44)显示正常或超载，缺原随身总重和估值明细。 | 混合半叠与不可合并物品，分别执行整理、存同类、重开窗口，核对实际格位、总数量、重量与估价。 |
| P2 [地面交接](../../src/main/java/net/infnetwork/snowball/craftov/raid/RaidManager.java#L3573)与[搜箱快捷操作](../../src/main/java/net/infnetwork/snowball/craftov/raid/LootMenu.java#L354) | [掉落被取消](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/CargoMenu.java#L125)，交接需找共享箱。[搜箱点击分支](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/loot/CrateMenu.java#L76)没有完整的数字键换位和光标拖放。 | 无共享箱处能否交接普通物品，满包换位、关窗和断线能否保留光标物品。若保留限制，向玩家明确可交接的类别与位置。 |
| P2 [旧 `/cv mod` 入口](../../src/main/java/net/infnetwork/snowball/craftov/command/CraftovCommand.java#L95) | Paper 允许在[游戏菜单](../../src/main/java/net/infnetwork/snowball/craftov/gui/MenuService.java#L199)调整自有物品。主线[命令分发](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/Game.java#L904)落到帮助，现有[练习试装](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/Practice.java#L260)只作用于临时物品。 | 核对大厅与对局内的个人物品编辑入口，重登后保留正式选择，练习选择不带出。 |
| P2 [伤势页选取物品并自动刷新](../../src/main/java/net/infnetwork/snowball/craftov/gui/HealthMenu.java#L125) | [伤势详情](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/ConditionMenu.java#L43)只能手动刷新或返回。`/cv vitals` 提供文字，不能从该页直接把物品换到手中。 | 让状态变化时页面保持打开，检查实时更新、可选物品与操作后的实际持有格。 |
| P2 [阵亡详情](../../src/main/java/net/infnetwork/snowball/craftov/gui/SettlementMenu.java#L90) | [结算摘要](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/SettlementScreen.java#L40)和[历史战报](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/RankPanel.java#L137)可查结果与收益，缺当场逐次受伤记录。 | 多次受伤后结束，核对记录顺序及最后一次事件，下一局不沿用。 |
| P2 [箱式终端和部署](../../src/main/java/net/infnetwork/snowball/craftov/command/CraftovCommand.java#L45) | `/cv menu chest` 仍开对话框。`/cv deploy chest` 进入[报名参数解析](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/Game.java#L1064)，把 `chest` 当地图。无包文字按钮和仓库箱窗已可用。 | 拒绝资源包后用两条旧命令切换，能完成预览、报名、取消和局内返回，重复点旧窗口无效。 |
| P3 [入场演出](../../src/main/java/net/infnetwork/snowball/craftov/raid/RaidManager.java#L692)与外观预览 | [部署直接转场](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/Game.java#L1546)。[外观选择](cosmetic.md#L8)有静态预览，缺原动态展示。 | 对照首局与重连的呈现、跳过和清理。检查预览退出不改变已有选择。 |

## 运维与第三方插件的验收边界

| 状态 | 实际责任与证据 | 切换前仍需核对 |
| --- | --- | --- |
| 已验证 · 隔离代理 | [Velocity 桥](../../platform/velocity/src/main/java/net/infnetwork/snowball/craftov/velocity/CraftovBridge.java)与[后端频道](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/LobbyNetwork.java)配合。真实 TrChat、LuckPerms 和 TAB 有[六账号及双端记录](proxy44.md#L118)。`/ac`、`/sc`、`/bc` 按权限转发，`/nc` 回本地。大厅与小队分流。 | [版本对照](proxy44.md#L7)中 Velocity 4.4.0 build 1、ViaVersion 5.13.0、PacketEvents 2.15.1 与 VelocityScoreboardAPI 2.1.2 有通过记录。2.14.0 曾导致 26.4 断开。混合实机使用临时昵称应答器，真实 Meta 另做空库启动，认证首屏见 P1。 |
| 部分可用 · TAB 与侧栏 | [分服页眉](proxy44.md#L65)留出顶部 HUD 空间，测试时 TAB 只负责页眉页脚，Craftov 负责名单和昵称。Velocity 模式下[原版侧栏默认关闭](vanilla-hud.md#L7)。 | 逐服核对实际布局、名称改写、全服名单与侧栏归属。检查进局、回厅、切服和 INF 接管。仅依赖加载成功不能证明显示兼容。 |
| 部分可用 · Paper 大厅 | [独立 Paper 扩展](../../platform/paper-bridge/src/main/java/net/infnetwork/snowball/craftov/paperbridge/CraftovPaperBridge.java#L51)用 PlaceholderAPI 读取[公开计数](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/PublicStatus.java)，[有效期](../../core/src/main/java/net/infnetwork/snowball/craftov/core/network/PublicCounts.java)五秒，比赛服不发布。 | 按[真实 PAPI 脚本](../../tools/minestom/papi-test.js)检查大厅、排队、行动、练习、离线席位和过期归零。仅[人数与可用性](paper-bridge.md)，不提供个人资料和交易写入。 |
| 部分可用 · 普通服和比赛服 | [启动分流](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/Server.java#L66)区分普通数据根与 `competition/`。普通服允许原版，比赛另有[名单与 INF 登记要求](client-event.md)。 | 用同一合成玩家分别核对普通与比赛入口、档案、榜单、市场和备份隔离。客户端界面协商与参赛资格分别验收。 |
| 部分可用 · 存档 | [旧档离线导入](../../tools/minestom/offline-import/import_paper.py)、[新档备份](../../storage/src/main/java/net/infnetwork/snowball/craftov/storage/ProfileBackups.java#L76)和[独立恢复](../../storage/src/main/java/net/infnetwork/snowball/craftov/storage/RestoreDrill.java)分别处理。市场与档案必须对应，备份不含地图、包和代理配置。 | 核对[导入约束](offline-import.md)和[恢复演练](profile-backup.md)。用副本区分首次建服与有历史记录的市场文件丢失，检查未决事务和损坏快照。验证恢复后首次登录的作废与再次重启，避免新旧服务同时写同一数据。 |
| 部分可用 · 内容与发行 | [内置内容表](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/ContentTables.java#L17)、[启动设置](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/Settings.java#L27)、[导出地图](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/world/Worlds.java#L45)和[资源包](../../platform/minestom/src/main/java/net/infnetwork/snowball/craftov/minestom/pack/PackOrigin.java)分别加载。[发行包](../../tools/minestom/bundle_release.py)与[暂存复用](../../tools/minestom/stage-test.sh#L40)有[本地模拟检查](../../tools/minestom/test_stage.py)。 | 按[发行清单](../../tools/minestom/release.md)核对机库、地图、资源包摘要和运行依赖。空模板的小平台、单独构建服务端、暂存成功均不能证明完整可玩。[八人约 65 秒的短测](../benchmarks/raid-371.md)未覆盖长时间运行。 |

## 非移植范围

- **宿主插件与管理工具。** Bukkit 事件、Paper 插件加载、CraftEngine 托管、BetterHud 渲染、旧跑服脚本、地图编辑器和[测试物品目录](../../src/main/java/net/infnetwork/snowball/craftov/gui/CatalogMenu.java)属于旧宿主或制作工具。玩家能否使用地图、下载资源、看到状态和操作菜单仍在验收范围内。
- **旧配置原地升级。** [Paper 默认值迁移](../../src/main/java/net/infnetwork/snowball/craftov/ConfigMigration.java)处理旧插件目录。独立服按本提交实际支持的内容表与设置核对，旧服手改内容需逐项比对。新增配置覆盖另按合入版本验收。
- **群组外部服务。** 全局点券结算、第三方账号系统、全服聊天和跨服名单由对应系统承接。此表只验 Craftov 的本地选择、入口、消息范围与显示。当前档案点券不能作为外部扣款凭证。

后续复验时，每项附提交号、客户端或假人版本、是否加载资源包、入口组合、场景结果和证据位置。涉及余额或物资时同时记下结算前后与重启后的数量。只有复现了表中对应的操作和结果，才更新该项结论。
