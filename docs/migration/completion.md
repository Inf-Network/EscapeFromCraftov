# 玩家指令 Tab 补全（#383）

在指令后输入空格，或键入下一个参数的前几个字符，再按 Tab。匹配忽略大小写，替换范围只覆盖正在输入的参数。`/cv`、`/craftov`、`/sdz` 共用补全，`/party`、`/squad` 与 `/cv party` 共用小队参数。

| 输入 | 补全内容 |
| --- | --- |
| `/cv ` | 按大厅、排队、行动或练习状态显示常用玩家指令 |
| `/cv queue `、`/cv deploy ` | 当前加载的行动地图 ID，不含训练模板 |
| `/cv queue chiyuan ` | 该地图开放的 `CONFIDENTIAL` 和 `SECRET` |
| `/cv queue proving NORMAL ` | 单人可选 `solo`、`trio` 和简写 `ranked`。已组队的队长可选 `trio` 和 `ranked` |
| `/cv queue proving NORMAL trio ` | `casual` 或 `ranked`，再选择 `fill` 或 `nofill` |
| `/cv quote `、`/cv insurance ` | 分别提示难度和 `on`、`off` |
| `/cv operator ` | 当前档案已解锁的干员 ID |
| `/cv market `、`/cv escort `、`/cv season ` | 交易行、护航和通行证已有的操作名 |
| `/party ` | `invite`、`accept`、`kick`、`leave`。直接输入 `/party` 可查看小队 |
| `/party invite `、`/party kick ` | 分别列出可邀请对象和可移除队员的显示名 |

地图和难度取自本服的 `Worlds`。补全不代替报名时的战备、费用或队伍检查。`/cv ui`、界面操作标识、邀请标识、管理员命令以及 Paper 独有的参数均不进入候选。频道指令沿用原有处理。

## 小队可见性与线程

只有处于可操作状态的大厅队长能获得目标名。本人、隐身或对请求者不可见、多人排队、行动中、练习中及不在同一大厅的玩家都不会成为候选。独自等待匹配且仍在大厅的玩家可成为邀请对象。该玩家有[有效邀请](invite-check.md)时，`/party ` 只补全 `accept`，接受时再核对邀请方是否空闲。队员忙碌或离线时不提供整队编辑目标。满队不再提示邀请对象，移除只列出本队其他成员。

小队指令既能按账号名也能按昵称解析目标。补全只返回当前显示名，遇到大小写不敏感的同名或昵称与另一人的账号名冲突时省略该候选。不会额外返回昵称背后的账号名。

`Server.command` 为两个指令组的剩余参数声明 `minecraft:ask_server`。Minestom 的默认建议回调同步返回，因此在收到这些指令的补全请求时取消默认应答，通过 `Server.next` 在游戏调度线程读取实时状态。回复前重查连接及实例，沿用原请求编号。切换实例或无匹配时返回空列表。其他指令仍交给原监听器。执行命令的判断与权限不变。

## 本地回归

基线 `8e20c8557`。使用包含 `proving`、`rustport`、`chiyuan` 和训练模板的本地 `build/world-content`。已缓存依赖时可离线运行。

```sh
(cd tools/bot && npm ci --offline --no-audit --no-fund)
./gradlew --offline :platform:minestom:installDist :platform:minestom:test \
  --tests '*CommandCompletionTest' --tests '*PartyMenuTest' \
  --tests '*MetaStateTest' --tests '*OperatorSelectionTest'
node tools/minestom/completion-test.js
```

2026-12-14，16 项相关单测通过。`completion-test.js` 使用 `127.0.0.1:26304` 和临时档案，在本地独立工作树启动五个 1.21.11 离线 bot。验证命令树声明、别名、参数替换位置、难度、重复及并发响应、小队权限、排队、练习、同图两局并发和结算返回。中文昵称及重名冲突由单测覆盖。未接入真实代理昵称服务。
