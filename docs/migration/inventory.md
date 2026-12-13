# Craftov 迁移地图

**先固定玩家资产的归属和事件顺序，再替换平台。** 最容易丢东西的边界是光标与配装互换、多人跨档交易、对局结算与关服重叠。迁移时应让同一玩家、挂单和对局各有唯一写入方。新实现可以先读副本、比对结果。

基线为 2026-12-14 本地可见的 Paper 提交 `d0cd6afc7404260adb7f64d47d24c2876c33344e`。以下数字、默认值和方法名均按该提交。目标 worktree 内正在变化的实现另列。只做静态分析，未读取运行服数据，未运行构建、客户端或服务器。

## 目录与依赖

`src/main/java/net/infnetwork/snowball/craftov/` 共 **171 个 Java 文件，57,390 行，根包及 27 个子包**。表中各行只计本目录，B 为直接导入 Bukkit 的文件数，E 为 `@EventHandler` 数。最后一列给出追踪行为的入口和跨包依赖。

| 包 | 文件 | 行 | B | E | 入口与迁移时要保留的行为 |
|---|---:|---:|---:|---:|---|
| `.` | 2 | 957 | 2 | 0 | `CraftovPlugin` 组装服务、注册事件、关服。`ConfigMigration` 维护旧配置。服务通过 plugin 互调，构造时已有定时任务。 |
| `command` | 1 | 848 | 1 | 0 | `CraftovCommand` 统一处理 `/craftov`（`/cv`、`/sdz`）、`/party`（`/squad`）及补全，分发菜单、排队、地图编辑与管理操作。 |
| `security` | 2 | 367 | 2 | 8 | `AdminGuardService` 处理离线模式 OP 登录，覆盖范围有限。`VanillaGuardService` 限制原版收纳与交互，保留自定义菜单和编辑例外。身份、权限交给宿主。 |
| `util` | 7 | 2,628 | 5 | 0 | `AtomicFiles`、`OrderedFile`、`Backups` 管写盘。`Text`、`Notify` 管中文富文本和提示。`Nms`、`SquadPackets` 依赖反射、Netty 及连接生命周期。 |
| `profile` | 3 | 1,293 | 2 | 1 | `Profile` 是 Gson 持久化模型，`ProfileService` 管在线缓存、离线修改、摘要与写队列，`MailService` 管系统信。 |
| `item` | 8 | 2,004 | 3 | 0 | `ItemRegistry` 读定义，`ItemRecord` 表示实例，`ItemFactory`、`Keys` 对接 Paper 组件与 PDC。定义还引用 `combat`、`weapon` 的游戏数据类型。 |
| `inventory` | 3 | 2,015 | 3 | 8 | `CarryService` 负责分区、容量、堆叠、穿脱、溢出和快照。`CarryListener` 处理输入，`CarryInfo` 生成显示格。依赖物品、大厅与局内状态。 |
| `economy` | 7 | 2,162 | 5 | 1 | `TraderService` 负责买卖、资产核算、补给、扩容和维修。`MarketService`、`InsuranceService`、`BountyService` 涉及多档结算。`HideoutService` 按时间生产。`PointsBank` 可替换 `ProfilePoints`。 |
| `escort` | 1 | 410 | 1 | 0 | `EscortService` 把委托绑定组队和实际部署名单，记录托管款，老板结局触发分账。 |
| `cosmetic` | 2 | 415 | 1 | 1 | `SkinDef`、`SkinService` 读内置 `skins.yml`，按档案解锁、试穿、选用。依赖 `KnifeService`、余额和界面。 |
| `task` | 1 | 267 | 1 | 0 | `TaskService` 从地图生成每日合约，处理重抽、搜索及结算进度，奖励连到 `rank` 和档案回滚。 |
| `rank` | 3 | 327 | 3 | 0 | `RankService` 分开计算排位分与经验，`SeasonService` 按赛季同步和领赏，`CollectionService` 在撤离时登记藏品。 |
| `operator` | 2 | 338 | 1 | 0 | `OperatorDef`、`OperatorService` 管档案选择、被动效果、主动技能和冷却，依赖局内、靶场、状态及 AI 服务。 |
| `lobby` | 7 | 3,564 | 7 | 19 | `LobbyService` 管进退服、配装和大厅。`RangeService` 隔离借用品，`RangeTargets` 管靶标。两个 Builder 建场景，`TutorialService`、`Briefing` 管引导。 |
| `match` | 4 | 890 | 3 | 2 | `Party`、`QueueEntry`、`MatchService` 管邀请、排队、补队和局内队伍。`SquadViewService` 按观察者生成队友显示，交给 `SquadPackets`。 |
| `map` | 6 | 1,305 | 4 | 0 | `MapDef`、`Pos`、`ExtractType` 描述地图。`MapRegistry` 读写校验 YAML，`WorldService`、`VoidGenerator` 管模板和实例。 |
| `map/editor` | 2 | 1,196 | 1 | 2 | `MapDraft`、`EditorService` 管草稿、编辑副本、维护和发布。发布校验、地形替换、定义写盘是独立步骤。 |
| `map/gen` | 7 | 4,079 | 5 | 0 | `Blueprint`、`MapGenerator`、`Builder` 和锈港、赤渊、试验场、训练场四个生成器同时产出地形与玩法点位。 |
| `raid` | 13 | 6,732 | 12 | 17 | `RaidManager` 驱动 `Raid`、`RaidPlayer` 和撤离点，协调匹配、世界与结算。另含入场镜头、局内事件、训练、共享容器及其菜单、聊天和 Tab。 |
| `loot` | 2 | 336 | 1 | 0 | `LootService` 按 `ContainerType`、难度、权重与大奖表生成共享内容，也支持固定清单。依赖物品注册表。 |
| `luck` | 3 | 1,006 | 1 | 0 | `LuckSession` 记个人本局，`RaidLuck` 记全局去向，`LuckService` 在搜索、发现、结算、关局和恢复间衔接档案。 |
| `combat` | 11 | 4,546 | 9 | 25 | `DamageService`、`HealthService`、`DownedService` 管游戏生命状态、计时使用、倒地与救援。另有历史采样、体力、滑行和脚步，依赖玩家事件、时钟、对局。 |
| `weapon` | 25 | 8,495 | 16 | 47 | `TriggerService`、`WeaponService`、`SwapKeyService` 处理客户端输入及手持物临时状态。`KnifeService` 管档案解锁。姿态、视角、动画与声画依赖平台和资源包。 |
| `ai` | 4 | 2,345 | 4 | 7 | `AiService`、`DroneService`、`AiDoors`、`Sight` 管 NPC 生命周期、寻路和场景交互，关联地图、实体、掉落和局内事件。 |
| `replay` | 1 | 707 | 1 | 3 | `ReplayService` 按局采样，按观看者播放和清理。回放实体、断线替身、遗体和真人须区分，结束回调衔接观战或结算。 |
| `gui` | 33 | 5,686 | 30 | 3 | `MenuService` 分发箱型菜单和 `DialogMenu`。`MenuListener`、`Menu` 路由点击和刷新。仓库、预设、安全箱、交易等菜单也直接改状态。`PanelLayout`、`UiFont` 读生成布局。 |
| `hud` | 8 | 2,040 | 6 | 1 | `HudData` 聚合读数，`HudService` 发布 `HudSnapshot`、`HudExtra`，`HudFont` 管字宽，`KillFeedService` 管提示。`BetterHudBridge` 实现可选 `BetterHudHook`。 |
| `pack` | 3 | 432 | 2 | 0 | `PackService` 安装资源，`PackRebuild` 观察 CraftEngine 异步合包，`BetterHudState` 隔离可选依赖。 |

132 个文件直接导入 Bukkit，34 个导入 `io.papermc`，35 个导入 Adventure，Netty 和 BetterHud 各 2 个，计数有重叠。其余 39 个未导入 Bukkit 的文件仍要查传递依赖，例如 `MapDef → Pos → Location`、`ProfilePoints → ProfileService`。优先提取 `ItemRecord`、`Profile`、队列规则及有序写入，避免让核心依赖 `Player`、`World`、`ItemStack` 或插件单例。

## 资产和恢复

### 数据位置与写入顺序

以下相对 `plugins/Craftov/`。`data/players/<uuid>.json` 按 UUID 归档。保留身份模式、字段名、缺省值、空值、整型金额、槽号及嵌套记录。改身份来源前先校验 UUID 映射，避免旧档被识别为新号。

- `ProfileService.start/read/normalize` 扫档、建排行榜摘要、补缺省集合并迁移引导。空档、坏 JSON、缺 UUID 时保留原件，按内容另存 `.corrupt-*`。预登录拒绝坏档或有 `.json.unsaved` 的账号。二次读取失败时占位档禁止写入和发新手包。
- 在线修改用 `markDirty`，每 200 tick 刷新。`saveNow` 在调用线程取 JSON 快照并立即**排队**。`unload` 与离线 `edit` 把正在写的 `Pending` 留在内存，连续编辑与快速重登沿用同一份。`peek` 只读。锁档时 `edit` 追加人工处理的变更说明，修复后须按序核对再解除锁定。`tryEdit` 对锁档返回失败让调用方保留资产，完全缺失账号则只记日志并返回成功。
- 玩家和 `data/market.json` 共用 `Craftov-ProfileIO` 单线程。`OrderedFile.take/write` 按文件编号，拒绝比已写版本旧的副本。`AtomicFiles` 使用同目录唯一临时文件、`force(true)`、原子替换，不支持时退回普通替换。跨文件没有整体提交或自动重放，进程中断可能留下部分结果。`.unsaved` 也不覆盖一般写盘失败。
- `Backups` 按间隔及关服分别保留 ZIP，覆盖 `data/` 和旧位置 `players/`、`market.json`。定时备份会与写入并行，恢复演练应同时校验各档与挂单。地图、世界模板、配置及资源另行保全。

### 物品的三种表示

1. `ItemRecord` 记录实例 ID、数量、状态、嵌套 `contents`、`kit`、`insured/insuredAs` 等。`ItemFactory.VERSION=23` 是物品重建版本。`toRecord` 过滤靶场借物、档案刀和试验物资，`packRecord` 保留试验标记，断线用 `copyCarried` 克隆完整栈。三者互换会改变物品能否带出。
2. `CarryService` 使用零基槽号。0–1 为主装备，2 为档案刀，3–7 为口袋，8 为终端，9–17、18–35 受 37、36 的容器容量限制，38–39 为护具，40 不进配装快照。卸下容器时收起内容，恢复时先穿装备再填格。`apply` 把无法重建的旧 ID 从布局移出并寄回一次。普通溢出局内落地、局外进物品邮箱。撤离另走 `reclaimCursorHome`。
3. 大厅 `Profile.loadout` 是下次出发配装，局内实物和 `RaidPlayer.secure` 独立变化，`Profile.deployment` 保存出发时资料。档案刀不计战备、不作为仓库物。`KnifeService.migrate` 处理旧配装、仓库、信件、安全箱、预设及部署副本，重复解锁折价寄信。旧市场记录另走 `returnKnife`。

### 一局的结算边界

| 时点 | 实际行为与核对项 |
|---|---|
| `RaidManager.prepare` | 关菜单、归还光标、捕获大厅配装，扣入场费和适用保费，记录运气、个人物品归属和安全箱副本。写 `activeRaid` 与 `Deployment.raid`，使用跨重启唯一的 `Raid.key`，再 `saveNow`。 |
| 撤离 | 结清撤离费、光标和保险标记。带出总值含寄回部分与安全箱，统计净收益扣除他人带入装备及自身起始值。更新收藏、排位、经验、任务、运气、报告和护航，保留新配装回大厅。 |
| 阵亡或失踪 | 在线死亡清配装、保留局内安全箱、登记死亡与报告，再安排回放和观战。离线超时或替身死亡也须结算，离线编辑不能遗留待恢复标记。已结算者走 `leaveRaid`，关服不再补偿。 |
| 跨玩家归属 | `leftWith → noteGone` 把已随别人离局的实例和可堆叠数量记到原主 `gone/goneStacks`。`voidRaid` 通过 `without/deduct` 扣除，防止两人都拿回。单人提前作废另查 `voidLeft/leaveBehind`，同局其他人继续。 |
| 正常关局 | `close` 先 `InsuranceService.settle` 扫容器、地面与作废者留下的携带物，按归属排除作废者并限制在投保时状态。按配置损失或返还，立即进 `mailbox` 或先入 `claims` 到期转入。再 `luck.closeRaid` 计入返还价值，清观战、AI、容器、队伍、索引和区块票，销毁世界。 |
| 正常停服 | `shutdown` 取消复制，跳过未扣款的 `LOADING`。先圈定 `DEPLOYING/ALIVE/DOWNED/DISCONNECTED` 与已作废名单，再逐人 `voidOnStop`，随后给已结算者清保险与运气。失败的回滚可在下次登录补做。 |
| 崩溃重登 | 对局和世界不续存。启动只统计遗留，`LobbyService.onJoin` 发现档案带局标记且无活局才 `voidLost → voidRaid`。运气走 `crashed` 恢复部署记录。崩溃时无法重扫已消失的世界，未生成的保险理赔不能靠档案推回。 |

`voidRaid` 用档案中的标记和局键防重复。恢复扣除已转移部分的配装与安全箱，余额增加 `entryFee + premium - earned`，回退本局统计增量、任务、等级经验、同赛季经验，撤掉本局寄入的物品，另档恢复赏金，清局标记。停服或崩溃补偿通过 `mail` 发信，默认 ◈5,000，领取才入账。只有旧 `activeRaid` 的档案保留原配装，缺失明细无法推算退款。训练结束、在线提前离局 `LEFT` 均无信无补偿。入场镜头中断线且落地前对局结束时，`callOff` 走 `DROPPED`，发说明信但不附补偿金。重登两次应只发生一次恢复。

排查时可按基线 `raid/RaidManager.java` 行号跳转。部署在 713，撤离在 1266，在线和离线死亡写档在 1556、1890，关局在 2472，停服在 2673，作废在 2884，跨玩家扣除在 3117，重连与退出在 3292、3680。

## 交易与跨档变更

`MarketService.start` 读 `data/market.json`，文件版本 1。旧格式迁移重置参考价和历史，让超价单到期。解析失败则关闭市场并保留文件，关服也跳过保存。**下表箭头表示快照入队顺序**，内存变化发生得更早。

| 路径 | 校验、所有权和持久化 |
|---|---|
| `list` | 验仓库索引、可交易性、空容器、免费补给标记、等级条件、价格和手续费。卖家扣费移出物品 → 市场加入含完整记录的挂单。 |
| `buy → complete → commit` | 重新按挂单 ID 查找，验双方等级、禁止自购、交易限制、余额、仓容和卖家可编辑性。买家先在内存扣款收副本，写队列为市场摘单 → 卖家税后入账及统计 → 市场历史与参考价 → 买家档案。 |
| `cancel`、过期或失去交易资格 | 摘单 → 卖家 `mailbox`。每 200 tick 处理到期和系统买家。锁档卖家保留待退挂单并重试，完全缺档须另查日志。系统成交不写玩家买家档。 |
| 护航与赏金 | `create` 同档扣款并增加 `escortEscrow`。`settle` 仅按老板结局给实际同行、同队且合同匹配者分成，先 `release` 关托管并退余款，再付各人。合同只在内存，停服退余下合同，崩溃后 `reclaim` 退无合同托管。赏金回滚还会修改受益方以外的档案。 |
| 邮件与点券 | `mailbox` 是物品列表，`mail` 是带 ID、附件、`claimed` 的信件。`claim` 一次验完容量、入库加钱、标已领并排队写档。点券从服务注册表找 `PointsBank`，无实现才用档内 `points`。外部扣款与解锁之间需另测中断。 |

价格上限依据物品实际价值和固定倍率。合格的玩家成交才影响单位参考价，系统成交也进历史。系统买家另受单价、品质、挂单年龄和卖家每品每日额度限制。市场、任务和系统赏金按服务器本地时间凌晨 4 点换日，生产与到期用墙钟。`TraderService.assets` 还算挂单、托管、在途保险，免费补给不可直接变现。基线 `skins.own-all`、`skins.shop-open` 均为 `false`，`SkinService.buy` 有独立的正块币标价分支，迁移前需核对目标规则与实际配置。

**验证跨档一致性时要分别覆盖正常关服与突然中断。** 例如摘单已落盘、买家档未写时，重启可能丢物或只完成一侧付款。逐写入点中断后核对挂单 ID、实例唯一性、堆叠总量、余额和税费。若要求自动补齐，需另加可去重的交易记录或事务存储。

## 事件顺序与线程

`CraftovPlugin.onEnable/register` 的同优先级注册次序影响结果。34 个文件声明 145 个注解处理器，涉及 53 种事件。另有 `PackRebuild.listen` 的两处动态注册。下表只列影响迁移的顺序，重放时同时记录取消状态、槽位、玩家、世界、局键和 tick。

| 路径 | 必须对照的顺序 |
|---|---|
| 加载 | `Nms/SquadPackets/Notify` 初始化 → 配置迁移、表加载 → 档案与地图、残留清理 → 组装服务并注册监听和命令 → 内置图、大厅和定时服务 → 备份、市场、护航 → 资源与 HUD。热加载已有在线玩家直接回大厅并启用 HUD。 |
| 进服 | 异步预登录 `ProfileService LOW → AdminGuard HIGHEST`。Join 依次为 `Fov LOWEST → Knife LOW → RaidTabList NORMAL → Lobby HIGH`，最后有 `MONITOR` 同步。大厅先检查新手、遗留对局和托管，再处理状态和旧物品。`tryRejoin` 成功直接返回，否则下一 tick 进大厅并显示引导。 |
| 点击、拖动、关闭 | 点击 `LOWEST` 按 `Trigger` 静默 → `Weapon` 回写手持状态 → `MenuListener` 取消并分派 → `Health` 检查使用中断。`CarryListener LOW` 跳过已取消事件和菜单。拖动先由菜单裁决。关闭依次为 `Trigger`、菜单回调、归还光标，下一 tick 检查容器和锁格。 |
| 输入 | 换手先由 `CarryListener LOWEST` 取消原版动作，`SwapKeyService HIGHEST` 仍收取输入，结合客户端 tick 结束事件和延时回退。丢弃先经过 `Trigger`、`Weapon` 再到未取消的普通监听。还要覆盖插件主动派发的点击、丢弃与切槽事件，避免重复修改。 |
| 退出 | `LOWEST` 先 `CarryListener` 归还光标、`SlideService` 清理位移状态。`LOW` 由 `RaidManager` 判结局，再由 `RangeService` 处理借物。`NORMAL` 清各服务会话。`LobbyService MONITOR` 有条件捕获大厅配装，退队列、清 HUD、清背包、`unload`。 |
| 停服 | `onDisable.step` 分段容错。先拆网络钩子、归还非靶场光标，再停滑行、HUD、编辑、回放、无人机，依次处理对局、护航、靶场和大厅配装。`awaitWrites` 最多等 10 秒，之后市场同步保存 → 玩家最终保存（含仍在写的离线档）→ 备份 → 清队伍。 |

52 个文件调用 `getScheduler()`。迁移时把玩家、世界、菜单、档案变更串行化，异步任务交回带会话标识的结果。分开模拟墙钟和游戏 tick。低频定时器按运行次数计节拍，验证首次延迟、卡顿和重载后的相位。`RaidManager` 快速循环每 5 tick，撤离标记每 10 tick，秒循环与观战每 20 tick。

## 匹配、世界与局内状态

1. `MatchService.enqueue` 按队长和原队报名，验证全员在线、在大厅、地图已发布且可进、维护状态、难度、战备和入场费，排位另验等级。池键只有地图与难度。每 20 tick 检查，等待采用墙钟。单人模式不补队，愿意补队的双人优先配最早单人，其余每三人一组，按组内最早报名时间排序。排位标记跟原报名成员走。成员取消会撤销原报名，局中断线则保留小队关系至重连或退出结算。
2. 容量为 `max(1, min(match.max-squads, 不同出生组数))`，默认上限 4，满队数或最早等待达到默认 30 秒即开。每池每轮最多一局，溢出保留原时间。`launch` 按报名复核，`RaidManager.start` 锁定候选 UUID。复制阶段掉线即退出，`Launch.takers` 逐人复核，名单只减不加。排队中改图、消费、取消、重排都要覆盖。
3. `WorldService.copyRaidTemplate` 异步复制，跳过世界身份和锁文件。超时或过期回调丢弃副本。主线程再加载，`open` 预载区块并加票，`deploy` 再验费用，直到 `prepare` 才扣款。`Raid` 从 `LOADING` 到 `RUNNING → ENDING → CLOSED`，停服可直接关闭。编辑已发布图使用 `maps/drafts/` 与 `craftov_edit_*`，新图先存禁用定义。发布需避开复制，替换模板后写定义，留意 `.prev` 及失败后保留的草稿。
4. 玩家从 `DEPLOYING` 到 `ALIVE`，可倒地、救援、阵亡、撤离或离局。倒地和符合交战条件的断线判阵亡。其他已部署玩家断线进入 `DISCONNECTED`，保留栈、位置和生命信息，落地后有替身。只允许原 `RUNNING` 局重连，默认窗口 120 秒，入场途中继续镜头。训练单独启动，试验场受测试权限限制，私人靶场不属于对局。
5. `LootContainer` 共享格子、版本和揭示进度，`searchTick` 同 tick 只推进一次。`LootService` 的基础抽取独立于个人运气。品质保底按可出该品质的搜索计，大奖按达标局计，额度和亏损补偿另算。个人追加物进入共享容器，关局根据实际带出者和保险返还核算，防止重复补发。测试图不计运气。撤离要分别验证常驻、定时、付费、拉闸、禁背包和限员。

## HUD、消息与资源

- `HudService` 在 BetterHud 启用时每 2 tick 在主线程生成每人快照，经并发映射发布。异步占位符只读 `snapshotOf(uuid)`，无值回退 `EMPTY`。罗盘指向每 10 tick 单独刷新，原版条每 4 tick、覆盖效果每 tick。缺少或加载 BetterHud 失败时保留原版 BossBar。重载、离局、换世界需清旧指向和残留效果。
- `RaidChat` 在两个异步聊天事件的 `LOWEST` 过滤接收者，利用取消状态避免双发，回主线程按 `RaidTabList.squad` 发送。`plugin.yml` 标注先于 TrChat，外部频道还需独立验证。大厅 Tab 可见全服，局内按小队含观战关系过滤。`SquadViewService` 每 5 tick 发布观察者视图供 Netty 读取。
- Paper 1.21.11 使用 JDK 25 编译、目标 Java 21。Gradle 的 `compileOnly` 包括 Paper API、BetterHud 和 Netty。`server/setup.sh` 固定 CraftEngine 26.9.2、BetterHud 2.2.0-SNAPSHOT-449，`plugin.yml` 两者均为软依赖。`PackService` 同步 `pack/craftov/` 到 CraftEngine 专用目录并清旧文件，另装 BetterHud 布局。`PackRebuild` 等待异步合包，漏合 HUD 时有限重试。要分别核对生成、下载、加载成功和实际绘制。
- `config.yml` 修订 8，`ConfigMigration.CHANGES` 仅替换仍为旧默认的值并备份 `.rev<n>`。`items.yml` 修订 13、`loot.yml` 修订 3，仅缺失时释放。启动物品表失败停用插件，重载失败保留旧表。`/cv reload` 的物品、掉落、地图、难度和网络设置分别处理，掉落先清表，地图按文件隔离错误，不能假设整批回滚。

## 目标 worktree 已有的迁移代码

下列是本次检查时可见的开发中代码，未计入 Paper 基线，也不表示测试已通过。

- `settings.gradle.kts` 增加 `:core` 和 `:platform:minestom`。根 Paper 构建将共享核心打入 jar。`core.match.PartyQueue` 保留原报名和补队策略，Paper `MatchService` 已接它并传毫秒。`MatchQueue` 包装固定队，时钟单位为 tick。`MatchQueueTest`、`PartyQueueTest` 覆盖容量、取消、候补、溢出和原队属性。
- `platform/minestom` 的 `Server/Settings` 负责独立宿主，`Game/Parties` 把组队、排队、重连、聊天、撤离和回大厅放进 tick 调度，`ClientLink` 管可选客户端状态。当前 `Game` 每 5 tick 轮询，测试局不读写正式物资、货币或排位。需补验卡顿时的等待差异、补队、准入和完整结算。
- `world.RaidMap/Worlds/Terrain` 从导出的定义与区域文件加载只读地形，按局使用 `SharedInstance`，目前取出生组代表点和保证开放的撤离点。门、开关、容器等可变状态需逐局隔离。`pack.PackService` 向客户端提供外部 ZIP，成功回执后才给状态栏应用字体。完整 BetterHud 布局和占位符仍依赖 Paper。
- `tools/minestom/export_maps.py` 面向已停的隔离服，`pack.py` 校验并复制已合包 ZIP 和摘要。`WorldsTest`、`PackServiceTest` 对应世界与回执。`smoke.js` 区分练习平台和导出地图，检查固定名单、混排、队聊、重连和原版客户端回退。`bench.js`、`bench-report.js` 与 `docs/benchmarks/` 记录空服和 8 人大厅开销，两端功能负载不同，无法推算完整对局容量。

## 工具与可验证迁移顺序

Paper 基线配有 JUnit 依赖，没有跟踪的 `src/test` 文件。`tools/bot` 有 84 个 JS，`suite.js` 展开为 **82 个运行条目、68 个不同测试脚本**，含 11 个 `itemloss` 变体。另有 `aitune`、`gamemode`、`knives`、`pickup`、`raidchat`、`squadview`、`stamina`、`tablist` 八个专项脚本须单列。其余为 `suite` 本身和 `common/config/env/insurance/puppet/rcon/server` 支撑脚本。

以下为后续验收建议。每步先用固定时钟、随机输入和脱敏档案副本记录 Paper 结果，再让核心和新宿主重放同一场景。Paper 脚本依赖命令、控制台、目录结构和日志，跨宿主优先复用输入及断言。

| 顺序 | 迁移范围 | 复用检查与通过条件 |
|---|---|---|
| 1 | 工程与规则 | `./gradlew jar :core:test :platform:minestom:test`，检查 Paper jar 包含共享类。用两组队列测试及 `match/party` 对照补队、混排、临界时间、取消、溢出和迟到名单。 |
| 2 | 配置、档案与物品 | 对旧版、坏档、有日志、未知 ID、嵌套容器做读写往返与二次迁移。`persistence/itemloss/mail/knives/skins` 验原件保留、无重复解锁和领取。 |
| 3 | 交互与经济 | `carry/carryui/cursor/stacking/pickup/vanilla` 验快速点击、拖动、关窗、切场景后的唯一归属。`econ/economy/market/marketio/loopholes/escort/escortbusy` 验并发购买、离线多笔、退单、慢盘停服和托管总额。 |
| 4 | 世界与部署 | `WorldsTest`、`smoke.js`、`editor/hardmap/testmap/launch/deploy/doors` 验地图准入、出生与撤离、并局隔离、复制超时和掉线。未部署者零扣款，结束后无挂起副本或席位。 |
| 5 | 对局与恢复 | `test/proving/training/disconnect/shutdown/persistence/luck` 对照撤离、死亡、失踪、正常停服及崩溃。逐槽比对配装、安全箱、费用、任务、保险、已转移物和补偿信，重复重登无二次结算。 |
| 6 | 游戏状态、NPC 和观看者 | `beats/meds/revive/stamina/slide/aibehaviour/squad/replaydowned/replayhit/spectate` 验节拍、状态中断、回放结束与实体清理。`raidchat/tablist/squadview` 从大厅、同队、异队和观战者分别核对可见范围。 |
| 7 | 界面和切换 | `ui/guide/onboarding` 核对协议与流程。`shots.py` 的 `inventory/secure/raid/hud/settlement` 核对真客户端图像、中文宽度与资源缺失回退。切换前停旧写入方，备份并重读校验，留存可回退副本，避免两端同时写同一档。 |

**环境边界。** 以后运行 Paper 场景只用独立 worktree 的回环测试服，显式指定 `SERVER_DIR`、`PORT`、`RCON_PORT`（通常游戏端口加 10），随机名字、临时白名单。`tools/shots/shots.py setup --port <独立端口>` 调用 `server/setup.sh --local`。`tools/bot/env.js` 缺省可能落到 25565，禁止指向主服。在 `tools/bot` 下用 `node suite.js --list` 列清单，`--only`、`--repeat`、`--shards`、`--resume` 用于分批复验。套件会改配置或重启，`persistence`、`marketio` 及 `shutdown --crash` 的故障场景依赖 Linux `/proc`。`tools/mac/craftov` 控制主服，`tools/mac/mac` 为旧远程包装，都不用于隔离测试。

**离线工具。** `tools/econ/{balance,ev,luck,repair}.py` 和 `tools/combat/` 用于规则模拟。`tools/art/build.py` 生成包、声音、布局和字体数据，部分素材准备会下载依赖。`guiview/hudcheck/fpview/tpview/treecmp` 做静态预览与差异检查。`tools/shots` 有 76 个场景文件，Mac 用 Java agent，Linux 用虚拟显示，部分抓帧场景仅支持 Linux。Mineflayer 无法验证画面。

## 复现统计

在有该提交的仓库根目录运行。只读本地 Git 对象，按换行符计行，含注释和空行。脚本列 `F/L/B/E` 对应包表的文件、行、B、E，`H/S` 分别统计含事件注解或调度器调用的文件。资源共 14,989 个文件，其中 `pack` 14,859、`betterhud` 115、`ui` 9、顶层 6。`tools` 共 286 个跟踪文件。代码按本提交 `SCRIPTS` 的两行动态展开语法计数，未执行测试脚本。

```sh
python3 -B - <<'PY'
from collections import Counter, defaultdict
from subprocess import check_output
import re
rev = 'd0cd6afc7404260adb7f64d47d24c2876c33344e'
def git(*args):
    return check_output(['git', *args]).decode()
files = git('ls-tree', '-r', '--name-only', rev).splitlines()
base = 'src/main/java/net/infnetwork/snowball/craftov/'
rows, libs, events = defaultdict(Counter), Counter(), Counter()
for path in files:
    if not (path.startswith(base) and path.endswith('.java')):
        continue
    text = git('show', rev + ':' + path)
    pkg = path[len(base):].rpartition('/')[0] or '.'
    rows[pkg].update(F=1, L=text.count('\n'), B=int('import org.bukkit.' in text),
                     E=text.count('@EventHandler'), H=int('@EventHandler' in text),
                     S=int('getScheduler()' in text))
    libs.update(x for x in 'org.bukkit io.papermc net.kyori io.netty kr.toxicity'.split()
                if 'import ' + x + '.' in text)
    events.update(re.findall(r'@EventHandler(?:\([^)]*\))?\s+public void \w+\((?:[\w.]+\.)?(\w+Event) ', text))
for name, row in sorted(rows.items()):
    print(name, *(row[key] for key in 'FLBE'))
print(len(rows), sum(rows.values(), Counter()), libs, len(events), sum(events.values()))
for prefix in ('src/main/resources/', 'tools/'):
    counts = Counter(p[len(prefix):].split('/')[0] for p in files if p.startswith(prefix))
    print(prefix, sum(counts.values()), counts)
print('scenes', sum(p.startswith('tools/shots/scenes/') and p.endswith('.py') for p in files))
print('src/test', sum(p.startswith('src/test/') for p in files))
suite = git('show', rev + ':tools/bot/suite.js').split('const SCRIPTS = [')[1].split('\n]')[0]
names = re.findall(r"^  \{ name: '([^']+)'", suite, re.M)
for items in re.findall(r'^  \.\.\.\[(.*?)\]\.map', suite, re.M):
    names.extend(['itemloss'] * len(items.split(',')))
scripts = {n.split(':')[0] for n in names}
bots = {p.split('/')[-1][:-3] for p in files if p.startswith('tools/bot/') and p.endswith('.js')}
print('bot', len(bots), len(names), len(scripts), sorted(bots - scripts))
PY
```
