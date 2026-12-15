# 断线留场角色与地图区域事件（#546）

玩家首次落地后断线，角色留在原局原位。区域事件生效时，留场角色和在线玩家使用相同的距离与生命扣减规则。重连后输入 `/cv vitals` 可确认剩余生命。离线期间因事件阵亡，重登回大厅后用 `/cv report` 可查到「断线后阵亡 · 区域事件」。无需新配置或存档迁移。

## 判定时机

Paper 的 `raid/RaidEvents.shell` 查询事件发生处的实体，`raid/RaidManager` 管理断线角色及其归属。Minestom 原先只遍历在线玩家，断线替身因此被遗漏。现在 `RaidEvents.tick` 处理已到期的事件时，`impact` 同时查询原实例附近的留场实体，按三维距离计算。只在事件生效时查询，不增加每刻的全局席位扫描，也不改变事件的随机选点、预警时间或触发条件。

| 时点 | 处理 |
| --- | --- |
| 首次落地前 | 出发存档成功后即使已显示替身，也要等到首次实际入场后才有受影响的资格。 |
| 已落地后断线、正在重连加载 | `Game.Access.detachedOwner` 核对本局、席位、当前实体、重连时限与结算状态。按生效时的位置判定，最后一人断开也不取消已排定的事件。 |
| 成功返回原局 | 原替身立即失效。在线角色沿用 [40 游戏刻的重连保护](rejoin-grace.md)，保护期间不扣生命或耐久。再次断线立即取消保护，只有新替身有效。 |
| 到期、已开始结算、关局 | 停止处理该替身。原本的失踪和作废规则继续生效，同图的另一局互不影响。 |

`Actions` 继续在本局配装副本上计算耐久。`Vitals` 复用原席位的生命和受伤记录，事件没有玩家来源，不延长交战退出计时，也不会把本次阵亡记给此前接触的其他玩家。离线角色无法倒地求救，生命耗尽沿用一次阵亡结算。系统在落盘成功后才发布遗留物。正常停服和崩溃时，尚未结算的角色按[原断线恢复规则](disconnect-avatar.md)恢复，已提交的阵亡保留。

## 复现与验证

基线 `879c5d8b8`。先仅将原在线判定提取为 `RaidEvents.impact`，运行新增的 `RejoinGraceTest.areaUsesTheLandedSeatThroughTransferAndClearsOnReturn`。角色在事件中心断线，重连请求已发出但尚未转场，旧逻辑返回 `生命 100/100`，用例要求 `15/100` 并失败。接入留场实体后通过。该用例还覆盖首次落地前、距离 5.51 与 5.5、过期实体以及保护期内再次断线。

使用 JDK 25、Node.js、Python 3、PyYAML、`lsof` 和本树 `build/world-content` 的导出地图。在独立工作树根目录依次执行以下命令。

```sh
npm ci --offline --ignore-scripts --no-audit --no-fund --prefix tools/bot
JAVA_TOOL_OPTIONS=-Djava.awt.headless=true ./gradlew --offline --no-daemon --max-workers=2 --no-build-cache \
  :platform:minestom:installDist :core:test :storage:test :platform:minestom:test
node tools/minestom/offline-map-events-test.js
node tools/minestom/rejoin-grace-test.js
node tools/minestom/disconnect-avatar-test.js --offline-seat
node tools/minestom/disconnect-avatar-test.js
```

本次三个 JVM 模块分别通过 35、120、850 个用例，零失败、零跳过。`RaidEventsTest` 固定随机输入，走预警、排期和延迟生效，在排期后让最后一名玩家断开并核对命中一次。`VitalsTest` 核对离线来源、此前玩家不获记分和重复事件不再结算。

| 回环端口 | 实测结果 |
| --- | --- |
| 26546 | 四个随机账号分两局，同图同位置。第一局离线角色从 100 降至 15，另一局仍为 100。另一局在线角色在保护结束后也从 100 降至 15。重复事件后只有一次阵亡、一份战报和一个遗留箱，安全箱保留，旁观者未获记分。 |
| 26546 | 另开两局分别正常停止和强制结束脚本自己的进程。重启登录核对配装含原 UID 与耐久、安全箱和余额均恢复，无理赔或战报，二次登录仍只有一封补偿。此前已提交的离线阵亡保持一份战报，无补偿。 |
| 26419、26424、26303 | 既有重连保护、留场角色互动、失踪、倒地断线、观战、关服恢复及离线写入失败回归均通过。 |

新脚本只在 `build/` 的临时目录复制地图和编译 `Server.java` 控制台副本。子进程通过标准输入在游戏刻内向指定局注入固定落点，调用安装包中的 `RaidEvents.impact`。这样可重复验证真实连接、原局归属、结算与重启恢复。预警及延迟调度由 JVM 用例覆盖。发行包没有新增测试指令或监听端口，未使用真实玩家档案或图形客户端。
