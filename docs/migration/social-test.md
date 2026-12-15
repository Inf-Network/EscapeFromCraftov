# #295　Velocity、TrChat 与 TAB 隔离联调

[入口脚本](../../tools/minestom/proxy/social.js)启动真实 Velocity、Craftov Minestom、Craftov Bridge、LuckPerms、TrChat 和 TAB。第二个 Minestom 后端 `social-peer` 只负责收发 TrChat 帧。两个后端均启用 MODERN 转发。所有客户端都通过同一个代理入口连接，使用随机的本地离线账号。

## 运行条件

在独立 macOS worktree 根目录运行。需要 JDK 25、Node.js 24、`sandbox-exec`、`lsof`、`unzip` 和已安装依赖的 `tools/bot`。使用现有的 `:platform:minestom:installDist` 与 `:platform:velocity:jar` 构建产物，脚本不执行构建。为避免版本混淆，每轮输出两个被测 JAR 的 SHA-256。

| 本地目录 | 输入 |
| --- | --- |
| `build/proxy/input/` | `velocity-4.2.1-SNAPSHOT-36.jar`、`LuckPerms-Velocity-5.5.71.jar` |
| `build/social/input/` | `TrChat-2.5.4.jar`、`TAB.v6.2.0.jar` |
| `build/social/input/luckperms-libs/` | 同版本 LuckPerms 在隔离代理生成的 `plugins/luckperms/libs/` 下的 JAR 缓存，含重映射 JAR。只需要库文件 |
| `build/social/input/libraries/` | 由 `social-deps.js` 预取的 TrChat 依赖 |

```sh
# 缓存已准备好时跳过。仅此步使用公开 Maven 仓库。
node tools/minestom/proxy/social-deps.js
# 只检查 Velocity 与三个第三方插件的加载和启用
node tools/minestom/proxy/social.js --probe
# 两种模式依次运行，各自创建全新的代理与后端目录
node tools/minestom/proxy/social.js
node tools/minestom/proxy/social.js --no-fixture
```

依赖脚本读取 TrChat JAR 内的 TabooLib 模块名，按固定版本下载库。TabooLib 离线解析器无法从父 POM 继承版本，脚本在本地缓存的 `log4j-core` POM 中明示 `log4j-api` 的同版本依赖。未改插件 JAR。JDBC 等库是插件的加载依赖，测试没有配置数据库连接。

## 隔离与协议边界

- 只使用 `127.0.0.1`。Velocity 监听 `26230`，`craftov-test` 监听 `26231`，`social-peer` 监听 `26232`。`peer.test` 仅作本地握手中的虚拟主机名。脚本先查端口，再按每个子进程 PID 核对监听地址。测试 JVM 的网络由 macOS 沙箱限制到回环，出站只允许上述三个端口。
- 每次在 `build/social/run-*/` 新建配置、离线账号与 LuckPerms YAML 存储。禁用消息总线。`CRAFTOV_BRIDGE_BACKEND=craftov-test`，`CRAFTOV_NETWORK_CHAT=true`，`CRAFTOV_META=true`。`CRAFTOV_BRIDGE_FILE` 每轮新生成 32 个随机字节，与 Velocity 转发文件分开。结束时停止本轮子进程、检查端口释放、删除两个临时密钥和插件副本，保留 `proxy/console.log`、`game/console.log`、`peer/console.log` 及测试档案。
- 真实 Meta 5.0.0 的插件描述声明强依赖 UniversalAuth。默认使用[临时协议模拟](../../tools/minestom/proxy/social-fixtures.js)，只回送 `meta:bridge` 的 Hello → State，回显本次请求的随机数，昵称为 `Nick` 加测试名。`--no-fixture` 保留开关但不加载应答器，验证超时后显示原名。未覆盖真实账号、皮肤、借用组或 UniversalAuth。
- 真实 TAB 只启用页眉页脚，页眉为 `SOCIAL-TAB`。关闭代理全服名单、名称重写、布局和计分板，`listed` 由 Craftov 管理。检查客户端收到的页眉和每一对玩家的 `listed`，缺失档案也判失败。未加载线上 TAB 配置、TAB-Bridge、PacketEvents 或资源包，未验证图形渲染。
- 对照端按 Skyblock 的单帧 `BroadcastRaw` 格式发送 `trchat:proxy`，接收 `trchat:server`，实际转发由 TrChat 2.5.4 完成。未覆盖大消息分片、私聊、线上禁言库与真实 Skyblock。代理会提示缺少可选的 VelocityScoreboardAPI，TrChat 会提示找不到 Bukkit 进退事件类。不能只凭插件加载日志判定消息已送达。

## 回归步骤与实测

[客户端脚本](../../tools/minestom/proxy/social-clients.js)使用六个随机账号。P 留在对照端，A、B 同队，C 在同局另一队，D 留在大厅，E 在开局后加入大厅。每条消息有独立标记，正例要求每名预期接收者恰好收到一次，反例核对其余客户端以及对照端收到的帧。

| 检查 | 2026-12-14 修复后结果 |
| --- | --- |
| `/ac`、`/sc`、`/bc` 逐条发送与反向广播，`/sc` 选择频道，`/nc` 返回本地 | 通过。核对 `trchat.admin`、`trchat.staff`、`trchat.build` 和发送者 UUID |
| E 显式拒绝三个节点 | 通过。不能发送或接收这三个频道，仍可在大厅发言 |
| 大厅与小队隔离、局内禁止跨服、B 重连、退出后恢复本地频道 | 通过。大厅可见全服名单，局内仅列同队，回城后恢复 |
| E 在大厅加入并退出，局内不收提示 | 通过。大厅 D 收到一次 `[+]` 和一次 `[-]`，两队均未收到提示 |
| B 局内重连 | 通过。重连和回城时 D 都没有收到补发的上线提示 |

首轮测试发现，断线事件触发后的下一 tick 已无法读取原世界，导致大厅少一次离线提示。局内重连时延迟发送的上线提示还会在撤离后到达。现在离线依据仍在内存中的大厅名单判断，进局后清除待发公告。两种模式重新执行均返回 `joins=1, quits=1, lateJoins=0`。

## 群组配置

先配置[身份适配器](proxy.md)。Minestom 在启用现代转发且有专用身份适配器时，可设置 `CRAFTOV_META=true` 使用昵称，设置 `CRAFTOV_NETWORK_CHAT=true` 接入 TrChat。两个开关都默认关闭。大厅用 `/ac`、`/sc`、`/bc` 进入管理、员工、建筑频道，带消息时只发送一次，`/nc` 返回本地。权限节点分别为 `trchat.admin`、`trchat.staff` 和 `trchat.build`。小队消息、进退服提示和跨服消息严格按当前玩家所在的对局和大厅分开。

## 代理侧栏与小队名单（#517）

在已准备 Velocity 4.4.0-1、TAB 6.2.0、[混合代理依赖](proxy44.md)和 Mineflayer 的独立工作树执行以下命令。保持后端的 `CRAFTOV_STATUS_PANEL` 关闭。此模式单独运行，固定使用 PacketEvents 2.15.1 与 VelocityScoreboardAPI 2.1.2。

```sh
node --test tools/minestom/proxy/tab-sidebar-test.js
node tools/minestom/proxy/social.js --tab-sidebar
```

本次让 TAB 管理各分服的页眉和侧栏，Craftov 继续管理 `listed`。测试从 TAB 默认配置创建两份侧栏样式，各有不同标题和一行正文。检查客户端收到的计分板显示位置、目标和分数，以及实际承载文字的队伍前缀。还要求隐藏分数名不添加文字，后缀为空，分数没有额外的自定义显示名。发现重复目标、残留文字或 `craftov_status` 临时占用侧栏时验证失败。

六个临时 1.21.11 账号分别在大厅、两支同局小队和对照分服活动。大厅能看全员，局内仅列本队。队员掉线后重新登录，回到原队。三人在局内确认放弃，回到大厅后名单恢复。一名大厅玩家切换到 `social-peer` 再返回 `craftov-test`，两个方向都收到目标分服的标题和正文。两边的实际可见名单与预期一致，回厅后新增加的上下线提示各一次。保留[隔离实测指纹和结果](evidence/tab-sidebar-517.txt)。

这里使用测试昵称应答器和临时 TAB 配置，没有加载共享代理的配置、真实账号或全服名字改写功能。此项覆盖客户端收到的数据，未验证画面遮挡、成功撤离、INF 接管或第三方全服名单布局。

## 名单格式和队伍前缀（#562）

[名单名称的分服规则](tab-roles.md)记录了同时启用 TAB 名称格式、队伍前缀时的观察结果，包含旧版和候选代理各两种配置、重复切服和延迟名称恢复。
