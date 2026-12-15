# 行动中的个人受伤提示与心跳

正式行动里，`Vitals` 将已经生效的生命变化交给 `VitalsFeedback`。玩家仍站立且直接受伤后，画面边缘闪红 6 个游戏刻，正常节拍下约 300 毫秒。再次受伤会延长到最后一次受伤后的第 6 刻。持续失血只更新生命档位。被拒绝的事件、离线替身和练习场不会触发闪屏。

| 本人当前生命 | 闪屏结束后的画面 | 站立时心跳间隔 |
| --- | --- | --- |
| ≥ 35 | 无血边 | 无 |
| 24 至不足 35 | 浅 | 20 刻 |
| 18 至不足 24 | 中 | 20 刻 |
| 12 至不足 18 | 中 | 10 刻 |
| 不足 12 | 深 | 10 刻 |

档位使用未取整的生命值，界面数字向上取整时可能刚好显示阈值。心跳仅发给本人，使用玩家音量通道，音量 0.9。倒地时保留深色血边，每 20 刻播放一次音量 0.6 的心跳，队友正在救援时暂停。恢复、结算或断线后及时更新或清除。重连按原局现有生命显示，旧闪屏和离线期间的心跳不会补播。

## 资源和显示通道

- 客户端确认加载且 SHA‑1 符合 `RaidHud.compatible` 时，沿用原包 `craftov:misc/hit`、`craftov:misc/blood_1` 至 `blood_3` 以及 `craftov:status.heartbeat`。原版与 INF 共用这条路径，无需改包或新增客户端协议。
- `SquadPlayer` 只给本人出站的头部副本加 `cameraOverlay`。已有相机效果及无法识别的头部物品优先。空头槽沿用原包的透明 `craftov:ui/blank`，隐藏提示。服务器物品栏、光标、窗口版本、其他玩家看到的装备都保持原样。单格更新和全量重发读当前物品，移除效果时也读当前槽位。
- 未加载或包版本不匹配时使用原版心跳 `minecraft:entity.warden.heartbeat`。默认世界边界下，仅向本人调整客户端的边缘警示距离，结束后恢复所在实例的警示距离。自定义边界保留自己的警示。该回退的可见程度取决于客户端画面设置。
- 提示不写 BossBar、标题、动作栏、准星或 INF 状态帧。生命、救援、结算和物品操作沿用原有逻辑。

## 复核

```sh
JAVA_TOOL_OPTIONS=-Djava.awt.headless=true nice -n 12 ./gradlew --offline --max-workers=1 \
  :platform:minestom:test --tests '*.encounter.*' --tests '*.hud.*' --tests '*.replay.*' \
  --tests '*VitalsOverlayTest' --tests '*PeerHandTest' --tests '*InventoryIconsTest' \
  --tests '*SquadViewTest' --tests '*SeatLifecycleTest' --tests '*RaidAdmissionTest' \
  :platform:minestom:installDist
```

`VitalsTest` 覆盖小数阈值、连续受伤、无效事件、心跳间隔、倒地及救援、断线和同维度转场。`VitalsOverlayTest` 使用 Minestom 玩家、物品包序列化与两个客户端连接记录器，核对本人和旁观者收到的内容、换装、空槽、重同步及离场。单测无法判断实际画面和听感。

实机建议使用独立临时档案，在原版 1.21.11 接受和拒绝资源包各跑一次，再用 INF 复核。两名玩家通过 `/cv queue proving NORMAL` 进入同一场正式行动，保持第一人称并录制带声音的视频。

1. 用 `/cv vitals` 对照生命，截取受伤前、受伤后约 100 毫秒和 400 毫秒的帧。观察浅、中、深三档，记录低于 18 前后的心跳变化。让同场另一名健康玩家检查自己没有同步闪屏或听到对方心跳。
2. 低生命时打开物品栏，分别检查空头槽和已有头部装备，换装后恢复生命，核对名称、数量、提示和最新装备。普通尺寸与 320×180 逻辑尺寸各看一次中心准星、导航、撤离读秒和边缘。
3. 在低生命时重连原局，检查只恢复当前血边。倒地、救援、进入回放或返回大厅后，确认画面及心跳与当前状态一致。另进 `/cv range` 检查没有上一局的残留。
