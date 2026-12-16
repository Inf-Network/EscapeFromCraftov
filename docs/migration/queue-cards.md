# 报名前查看匹配人数（#548）

在大厅打开 `/cv deploy`，对话框标题显示当前地图、难度、等待人数和每局小队上限。把鼠标移到地图上，可以同时查看该图的行动时长、每局小队上限和各开放难度的等待人数。`▶` 标出点击这张地图后会选中的难度。悬停难度按钮可以单看该难度。

`/cv deploy chest` 在地图和难度物品的说明里分行显示同样的数据。`/cv deploy dialog` 切回对话框。两种入口都支持有包和无包客户端。箱式部署菜单翻页时会重新核对当前身份、可见地图和各池等待人数。若权限变化使目标页不再存在，则跳回当前可选地图所在页。

## 如何读数字

- 「等待 3 人」包括同一地图、同一难度中等待出发的所有队员。例如排位双人队与普通单人同时报名，共计 3 人。是否同意自动补位不影响人数。队员取消会让整队退出计数，已被选中出发的玩家也会退出计数。
- 「每局最多 4 队」表示单局容量。实际容量由 `CRAFTOV_MAX_SQUADS`（默认 4）和地图出生点组数中较小的一项决定，至少 1 队。一个出生组内的多个出生位置只算一组。队伍可补位，不能用人数推算剩余队伍名额。
- 从锈港常规切换到只开放机密和绝密的赤渊地热站时，默认选中机密。已选绝密时切回锈港仍保留绝密。无权查看的地图不下发名称、图块或匹配数据。单人训练没有匹配池。
- 数字只在打开或重绘部署页时读取。停留在原页期间，其他人的报名变化不会自动刷新。切换地图、切换难度、翻页或重新打开即可更新。报名后继续使用[个人等待提示](queue-feedback.md)。

## 实现与复测

`MatchQueue.queuedCount` 按地图和难度读取现有 `PartyQueue` 的等待人数，`MatchQueue.capacity` 与发车共用容量计算。游戏线程先按当前玩家的地图权限筛选，再读取开放难度并生成 `QueueCard`。卡片只携带地图名、时长、容量和分难度人数。只有未知难度的自定义地图会被部署页跳过。

在独立工作树准备 JDK 25、Node、Python 3、PyYAML 及 `build/world-content` 和 `build/minestom/pack/craftov.zip`，运行以下命令。

```sh
(cd tools/bot && npm ci --offline --no-audit --no-fund)
JAVA_TOOL_OPTIONS=-Djava.awt.headless=true ./gradlew --offline :core:test :storage:test :platform:minestom:test :platform:minestom:installDist
node tools/minestom/map-access-test.js --queue-cards
node tools/minestom/map-access-test.js
node tools/minestom/chest-terminal-test.js
node tools/minestom/queue-feedback-test.js
```

七人专项使用 `127.0.0.1:26670`，在临时地图副本中关闭测试图权限，配置每局上限 5 队。锈港有 6 组出生点，显示上限 5 队。自定义地图有 4 组，显示上限 4 队。验证三种难度、普通与排位共池、禁用难度、隐藏地图及图块、旧令牌、切换界面后保留选择和查看不扣费。双人队与单人先后取消时，锈港常规人数从 3 降到 1 再到 0，绝密仍为 1。其余三组脚本分别使用 26974、26392 和 26404。

实机使用原版 1.21.11，1280×720、自动缩放、强制 Unicode，逻辑窗口 320×180。独立回环游戏、包源和控制端口依次为 26666、26667、26668。四名临时玩家分别报名锈港常规普通、锈港常规排位、锈港绝密和赤渊机密。另一个玩家用有包和无包界面检查以下操作。

1. 打开部署对话框，锈港常规显示等待 2 人，机密 0 人，绝密 1 人。试验场不可见。
2. 点击赤渊，检查机密 1 人。切到绝密后显示 0 人，切回锈港后仍为绝密且显示 1 人。带包时另切换排位，检查标题完整且人数不变。
3. 返回终端，打开箱式部署页，悬停和点击地图、难度，再用返回按钮回到终端。极窄窗口下，箱式顶部装饰可能超出屏幕，地图说明和难度按钮均可读。当时对话框底部的匹配操作仍需滚动查看。

## 部署页首屏操作（#763）

在大厅打开 `/cv deploy dialog`。首行的「查看报价」只查询本人费用，「开始匹配」使用当前地图、难度和小队选项。排队后重开部署页，首行改为「取消匹配」。关闭页面不取消排队。

带包时复用面板顶部一行，地图、难度和组队选项的位置不变。无包时快捷入口与第一行战备信息放在同一个文本框。两种布局都保留原下方的按钮，各入口共用同一条一次性指令。切图、换档或重开页面后，旧指令失效。队员变更后第一次点击只更新名单，顶部提示可悬停查看，确认后再次点击才会报名。箱式终端的格位和操作保持原样。

原版 1.21.11 在强制 Unicode、自动缩放下实测 1280×720 和 1280×960 两种窗口，逻辑尺寸分别为 320×180 和 320×240。每种窗口分别验证带包和无包。四组均未滚动，先点报价，再打开部署页报名，最后重新打开取消。日志各出现一次加入和取消，测试档案余额未变。完整报价卡和长名单仍可向下滚动查看。

在独立 macOS 工作树中准备上文的服务端、地图、包和 `build/clients/mc` 中的原版客户端缓存。实机脚本在回环端口 27107–27109 运行，按顺序执行。

```sh
node tools/minestom/map-access-test.js --queue-header
node tools/minestom/party-readiness-test.js
python3 -B tools/minestom/queue-accept-shots.py --deploy
python3 -B tools/minestom/queue-accept-shots.py --deploy --plain
python3 -B tools/minestom/queue-accept-shots.py --deploy --tall
python3 -B tools/minestom/queue-accept-shots.py --deploy --tall --plain
```
