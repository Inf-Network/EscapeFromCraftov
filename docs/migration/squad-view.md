# 小队轮廓与局内名牌（#393）

## 可见范围

大厅组队不会点亮轮廓。开局后按本次部署的固定成员名单和实际对局实例决定每个接收者看到的标识，同地图、同小队编号的不同对局彼此隔离。

| 观察者看到的对象 | 默认名牌 | 默认轮廓 |
|---|---|---|
| 同局队友，包括倒地队友 | 显示 | 小队色 |
| 同局其他队伍 | 隐藏 | 无小队轮廓 |
| 自己 | 沿用原版 | 无小队轮廓 |
| 断线替身 | 匹配到同队席位后显示 | 仅队友可见 |
| 大厅、练习、回放和私人观战空间 | 沿用原有显示 | 不延续实战小队轮廓 |

按 Paper 的顺序循环使用水蓝、金、浅紫、绿、黄、红、蓝、白。沿用 `raid.squad-glow` 与 `raid.squad-name-tags`，默认均开启。关闭前者时不叠加轮廓，关闭后者时队友名牌也隐藏。对方名牌始终隐藏。

## 接线与隔离

- `SquadTab` 在独立服启动时注册 `SquadPlayer` 为 Minestom 的玩家创建器，部署及重连转场前绑定本局名单。其他模块若也要注册玩家创建器，整合时需保留这条创建路径。
- `SquadView` 按接收者维护 `cvsv` 前缀的客户端队伍。玩家进入视野时先发队伍包，再发实体生成包。队友使用 `always`，其他队伍使用 `never`。实体离开视野时移除对应队伍。没有调用全局 `setTeam`、`setGlowing`、`setDisplayName` 或 `setListed`。
- Minestom 的共享实体更新可能在发送前被合并。`SquadPlayer` 对局内含实体标记字节的更新按实际观察者分发，只有队友收到带 `0x40` 的副本。保留其余标记和其他元数据，生成时没有默认标记字节也会补发。Tab 继续由原有的 `UPDATE_LISTED` 和 `UPDATE_DISPLAY_NAME` 管理，保留渲染其他玩家所需的档案。
- 断线替身先隐藏自定义名字，每 5 tick 仅对可见替身核对原局席位。现有 `DisconnectAvatar` 没有公开模型引用，核对使用实际实例、断线席位、精确位置与显示名，无法唯一匹配时不显示名字和轮廓。未改动替身本身。重连后按新连接和新实体编号重新建立标识。
- 进入回放或观战的私人实例时清理原局队伍。现有观战画面使用匿名替身，不向其投影原局真实玩家的标识。回大厅和断线也会清理该连接的显示状态。

## 回归记录

2026-12-14，基线 `7cfdc530f`。使用本工作树导出的地图，运行以下命令。

```bash
npm ci --offline --ignore-scripts --no-audit --no-fund --prefix tools/bot
./gradlew --offline :platform:minestom:installDist :platform:minestom:test --rerun \
  --tests '*.SquadViewTest' --tests '*.SquadTabTest' --tests '*.DisconnectAvatarTest' \
  --tests '*.SeatLifecycleTest' --tests '*.PartyMenuTest' --tests '*.PracticeSocialTest' \
  --tests '*.ReplayRoomTest' --tests '*.ReplayTrackTest' --tests '*.TransfersTest' \
  --tests '*.RaidHudTest' --tests '*.WorldsTest' --tests '*.StatusPanelTest'
node tools/minestom/squad-view-test.js
```

12 个 JUnit 类共 47 项通过，无跳过。其中 5 个标识专项用例覆盖全部 256 种标记字节、颜色的实际协议编号、配置开关、初次出现、重新进入视野、跨实例和清理。原有 6 个 Tab 用例同时通过。

mineflayer 在 `127.0.0.1:26393` 使用自建的临时运行目录和五个随机账号。检查三人队和对手互看的队伍包顺序、名牌可见性、轮廓与 Tab，核对潜行、倒地、断线替身、同账号重连、同图另一局、击杀回放、观战和回城。保持连接换队再开一局，原队友互相隐藏名牌，新队友获得金色轮廓，大厅旁观者没有收到局内队伍包。全部通过，子进程已关闭。

## 实机复验范围

2026 年 12 月 14 日，用隔离的 Velocity、ViaVersion、PackBridge、TAB、TrChat 和 LuckPerms 先运行六人回归，再让原版 1.21.11 和 26.4 同场。两人分属不同小队时，两个客户端的截图都显示对方实体，头顶无名字，Tab 只列本人。回厅组队并再次匹配后，两名成员都能看到同队名单和小队消息。两次结算和返厅通过。接入步骤见[原版客户端回归](versions.md)。

为避免两个客户端出生在同一坐标遮挡画面，`mixed.py` 让两人轮流退后并截图。复测时，1.21.11 和 26.4 的 `friendly` 画面均能看到另一名队友的水蓝色名牌和轮廓。未验证隔墙渲染、代理上其他配置的名牌重写、皮肤热更新或同名同坐标的两名断线替身。退出私人观战时，名单保持隔离直至返回机库，专项用例同时检查了转场和名单的顺序。
