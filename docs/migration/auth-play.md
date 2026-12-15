# 从注册入口到原局重连（#463）

原版 **1.21.11 和 26.4** 在独立 Velocity 4.4.0-1 上，分别用临时账号完成注册和登录。两个客户端都能进入 Minestom 1.21.11，组队进入试验场，断开后由新进程回到原局。两人分别确认放弃，各自只生成一条战报。

这里使用 [#453 的协议 778 候选构建](limbo.md)、Meta 和临时 PostgreSQL，未载入昵称模拟插件。两个客户端均为离线测试身份，不涉及正版绑定、真人档案、共享代理或正式服。后端使用从 Paper 导出的机库和试验场。没有验证成功撤离或比赛入口。其余五版的单人验证见下文。[七版原地图联测](versions.md)使用另一套代理配置。

## 如何核对结果

1. 启动临时空库，检查迁移、账号表和插件状态。以不同的随机名字分别启动两个原版客户端。只有本轮代理和客户端均到达注册流程、且尚未向后端转服，才通过游戏聊天框提交注册命令。
2. 每次连接都核对认证成功提示、代理到 `craftov-test` 的连接、PackBridge 的本地下载地址和内容摘要、资源加载结果及后端回执。首次入厅另查普通玩家身份。
3. 1.21.11 发出邀请，26.4 接受，队长报名。核对两端行动号、小队号和服务端同一份对局标识。出发时两个独立档案都应有对应的部署记录。
4. 每人依次从暂停菜单断开，启动新客户端，用原账号按登录提示进入。核对本人的档案 UUID、活动对局、部署记录和游戏里的小队编号均未改变。随后确认放弃并返回大厅。
5. 关闭客户端后复查临时库中仅有两个账号。两名玩家各自只有一份试验场放弃战报，档案中已无活动对局和部署记录。退出清理临时库、密钥、合成档案及备份、客户端命令历史和驱动请求。

## 复跑

按[首屏验证说明](limbo.md)在独立 macOS 工作树准备同一组本地依赖、临时库工具和两个版本的官方客户端缓存，再按[原地图回归](versions.md)准备 `build/world-content` 和 `build/minestom/pack/craftov.zip`。两处资源包内容必须一致。所有游戏及代理端口均为回环地址。不要同时运行其他代理场景。

```sh
./gradlew --offline -Djava.awt.headless=true :platform:velocity:jar :platform:minestom:installDist
export SHOTS_PYTHON=/opt/homebrew/bin/python3
node --test tools/minestom/proxy/social-harness-test.js
node tools/minestom/proxy/social.js --auth-play
```

`--auth-play` 单独使用。`--limbo` 和 `--limbo-778` 仍然只看首屏，不提交命令。六张截图位于工作树 `build/social/run-*/shots/`。清理失败时会报告需检查的本轮目录。[本轮检查摘要](evidence/auth-play-463.txt)只列输入指纹和验证结果。

## 七版逐个验证（#470）

在 `8b59b0aea` 的游戏逻辑上，分别运行 1.21.11、26.1、26.1.1、26.1.2、26.2、26.3 和 26.4 的原版客户端。保留同一组认证、群组插件和资源包输入。每版单独创建回环代理、后端、临时数据库和合成玩家，确认本轮结束后端口已释放才开始下一轮。[七轮结果和输入指纹](evidence/auth-matrix-470.txt)已去除本地路径、玩家名和身份信息。

七个版本都在导出的机库通过首次注册并报名试验场。落地后从暂停菜单断开，用新进程登录并重新加载资源包。逐一检查个人 UUID、行动号、小队号、活动对局和出发快照，确认主动放弃后只记录一份战报。每轮有两个后端连接、两次断开和一个临时账号。退出后仅保留截图和临时数据库的运行日志，合成玩家档案、备份及命令历史均已移除。

在上面的工作树准备好七个版本的客户端缓存。以下命令依次运行完整回归或单独复查指定版本。`--auth-play` 保持双人流程，`--auth-solo` 不与其他模式混用。

```sh
export SHOTS_PYTHON=/opt/homebrew/bin/python3
bash tools/minestom/proxy/auth-matrix.sh
node tools/minestom/proxy/social.js --auth-solo=26.2
```

本轮只检查单人试验场的主动放弃路径。同队实测只覆盖 1.21.11 和 26.4，未验证七个版本同时在场。共享代理安装的插件版本、正版绑定和比赛资格需另行确认。

## INF 与原版同队验证（#477）

普通服允许 INF 1.5.0（Fabric 1.21.11）和原版 26.4 组队。实测使用上文的独立候选认证入口。两人各自注册、下载资源包、组队进入试验场，先后断开并用新客户端登录，回到原局，确认放弃后返回大厅。临时库中只有两个合成账号，四次转入、四次退出。普通服未要求比赛登记。未接触共享代理和真实账户。

INF 首次入厅和重新登录时都检查本次连接的握手、HUD 协商和最新游戏阶段。客户端调试日志中大厅为 `LOBBY`、对局为 `RAID`。聊天文本不计入握手证据。HUD 内容另看实机截图，`inf-squad.png` 和 `rejoin-1.21.11.png` 均显示队友距离与生命、撤离点、行动剩余时间、本人生命和体力。原版同队玩家沿用原版顶栏。比赛设备证明和正版绑定不在该场景内。

复跑需先准备上文的 1.21.11 和 26.4 原版缓存、插件及导出地图。`build/clients/mc/versions` 下另需 `fabric-loader-0.20.1-1.21.11` 描述文件，对应本地库位于同一缓存的 `libraries`。将 `fabric-api-0.141.7+1.21.11.jar` 放到 `build/clients/fabric/`。脚本检查模组包内外 INF 文件一致，核对本地 API 和 Fabric 运行库的文件摘要。每次新建测试目录，仅加载测试用截图库、INF 和 Fabric API。保留七张截图，清理客户端目录和临时账号数据。

```sh
./gradlew --offline -Djava.awt.headless=true -p client build
./gradlew --offline -Djava.awt.headless=true :platform:velocity:jar :platform:minestom:installDist
export SHOTS_PYTHON=/opt/homebrew/bin/python3
node --test tools/minestom/proxy/social-harness-test.js
node tools/minestom/proxy/social.js --inf-play
```

`--inf-play` 单独使用。保留 `--auth-play` 双原版对照和 `--auth-solo` 单人场景。详见[本轮脱敏结果](evidence/inf-play-477.txt)。

## 单人成功撤离（#532）

保留原先的主动放弃场景。独立运行 `--auth-extract` 时，原版客户端从真实试验场的随机出生组进入行动，断开后在新的客户端目录登录同一临时账号。脚本核对原局编号、小队、出发记录以及本次登录后的新坐标。随后通过正常按键，沿出生区出口和东侧通道走到常驻撤离点。返回大厅后，要求相同账号只有一份「撤离成功 · 常驻撤离点」战报，出战和成功撤离统计各一次，已无活动局或出发记录。

在准备好上文环境的独立工作树运行。每轮独占一组回环端口，完成清理后再启下一轮。

```sh
export SHOTS_PYTHON=/opt/homebrew/bin/python3
node --test tools/minestom/proxy/{original-route,vanilla-extract,social-harness,tab-sidebar}-test.js
for version in 1.21.11 26.1 26.1.1 26.1.2 26.2 26.3 26.4; do
  node tools/minestom/proxy/social.js "--auth-extract=$version" || exit 1
done
```

[七轮记录](evidence/vanilla-extract-532.txt)使用 `9595d745e` 对应的游戏逻辑，每个版本分别创建空库、一个离线测试账号和两次独立登录。每次登录核对资源包摘要与服务端加载回执。脚本使用与双人比赛相同的只读位置观察器，不改地形和角色位置。本轮覆盖普通服、试验场、单人和常驻撤离点。混合版本同队、正版账号绑定、其他撤离条件以及正式代理配置需分别验证。
