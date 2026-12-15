# 现行群组代理文件的独立验证（#643、#675、#691）

## 入口与边界

玩家在 INF 群组内输入 `/server craftov-test`，用 `/cv deploy` 选择地图。测试服使用 Velocity 的 MODERN 转发。普通局支持 Minecraft Java 1.21.11 原版和 INF Network 1.9.2，不需要报名比赛。Paper 服和测试服各自保存档案。

只读核对 `inf` 上代理与八个相关插件的 JAR 后，在本地以相同 SHA-256 的文件重新搭建临时环境。没有复制群组配置、转发密钥、玩家档案或账号数据库。此处的「无桥」专指没有加载 Craftov 身份桥，两种配置都使用 PackBridge。

| 组件 | 实际验证范围 |
| --- | --- |
| Velocity 4.2.1-SNAPSHOT-36 | 1.21.11 直接经代理完成认证及后端转发。没有在代理中安装 ViaVersion。 |
| UniversalAuth 与 Meta | 使用在役构建，临时 PostgreSQL 先执行 4 次迁移，验证起始账号数为零。合成账号完成注册和登录。未验证真人身份与昵称数据。 |
| PackBridge 0.1.0 | 首登和重连分别使用新的客户端目录。每次都经代理下载同一份资源包，并核对客户端和后端的加载结果。 |
| LuckPerms 5.5.71 | 独立 YAML 存储。无桥时后端使用普通权限，有桥时收到签名的 `default` 普通组。 |
| TAB 6.2.0、TrChat 2.5.4、PacketEvents 2.14.0、VelocityScoreboardAPI 2.1.1 | 核对插件实际加载与计分板接口注入，四轮均走完游玩流程。没有复刻在线名单和聊天频道配置。其他隔离测试见[群组互动](social-test.md)。 |

[文件名和完整摘要](../../tools/minestom/proxy/current-inputs.js)由测试入口强制核对。线上 `craftov-test` 未启用 Craftov 身份桥。启用桥的对照还在隔离环境开启昵称和群组聊天开关，所用临时密钥与 MODERN 转发密钥独立。没有在共享代理上安装或更新任何插件。LiteBans 和其他未列出的代理插件不在本次测试范围。

## 机库和行动界面切换复测（#691）

本轮后端版本 `2d2867c61704`，`minestom.jar` 的 SHA-256 与部署文件相同。资源包 SHA-1 为 `4b3e2e71d5bdbfa263017013f436a37a00d542ca`。复用了前一轮锁定的代理和插件文件。四轮均独立注册，进入试验场后退出游戏，再次登录回到同一局，步行到常驻撤离点。每轮只产生一份成功战报，账号只记一次成功撤离。首登与重连共收到八份加载回执。

四轮各检查机库、原局重连、常驻撤离区和结算画面。两端都能在机库看到本人的余额、干员和战备值，进局后切换为行动信息。原版显示上方罗盘和左下生命面板，INF 显示自己的导航与生命状态。结算窗口后方重新出现大厅面板。四轮共 16 张验收截图的摘要和关键断言见[四组复测记录](evidence/proxy-hud-691.txt)。测试没有复制生产配置和账号数据，实际共享代理上的自定义权限与显示仍需逐项验证。

## 独立代理上的 HUD 与重连（#675）

此前使用 `bc94d4c2ad68` 的服务端。加载的 `minestom.jar` 与测试服当时的运行文件校验一致。资源包共 28,459,925 字节，SHA-1 为 `4b3e2e71d5bdbfa263017013f436a37a00d542ca`。原版和 INF 1.9.2 各跑两次，四组共有八次资源包加载成功回执。

复查了每组在重连、常驻撤离点和结算页的截图。原版在重连后显示图形状态、罗盘、准星和手持读数。INF 自己显示生命、体力及撤离导航，同时保留准星和右下手持状态。两端都能看到常驻出口读秒，结算后行动界面已收起。三处截图的 SHA-256 收录在[本轮验证记录](evidence/proxy-hud-675.txt)中。

本次四组使用本地固定版本的代理及插件，未接触群组的真人账号与认证数据。动作、提示颜色及声音的分项验证见[对局交互](encounters.md)和[图形状态](vanilla-hud.md)。

## 实机结果

每轮均以独立临时账号首次登录、进入试验场、断开，随后用新的客户端进程重新登录。核对首登与重连身份、账号 UUID、原行动号、小队和落点。两次后端连接和断开后只留一份成功战报，统计为一次行动、一次成功撤离。每轮结束清理数据库、密钥、输入历史和玩家文件并检查监听释放。

| 测试选项 | 客户端 | 首登及重连身份 | 撤离与结算 |
| --- | --- | --- | --- |
| `--current=vanilla` | 原版 | 普通权限回退 | 通过 |
| `--current=inf` | INF 1.9.2 | 普通权限回退 | 通过 |
| `--current=vanilla-bridge` | 原版 | 已签名 `default` | 通过 |
| `--current=inf-bridge` | INF 1.9.2 | 已签名 `default` | 通过 |

[当前四轮记录](evidence/proxy-hud-691.txt)和[此前的 1.9.1 记录](evidence/proxy-current-643.txt)保留输入摘要、身份、握手、资源包、结算和临时环境退出结果。两组增强版均在重连后再次确认 HUD 和行动状态，回大厅后再次确认阶段。正式账号绑定、真实权限组、跨服禁言同步和其他游戏版本仍需分别验证。使用新版代理与协议转换的结果见[候选环境](proxy44.md)。

## 复跑

在独立 macOS 工作树按[认证联测](auth-play.md)准备本地依赖和临时数据库工具。把 `velocity-4.2.1-SNAPSHOT-36.jar`、`LuckPerms-Velocity-5.5.71.jar`、`PackBridge-0.1.0.jar` 和 `craftov.zip` 放到 `build/proxy/input/`，其余六个插件和依赖缓存放在 `build/social/input/`。使用本机回环，代理端口 26230，后端 26231，资源包源 26175，转发 26176，PostgreSQL 26177。每轮须单独运行，不能混入候选版本参数。

```sh
./gradlew --offline -Djava.awt.headless=true :platform:velocity:jar :platform:minestom:installDist
./gradlew --offline -Djava.awt.headless=true -p client build
node --test tools/minestom/proxy/{current-inputs-test,social-harness-test,vanilla-extract-test,original-route-test}.js
for mode in vanilla inf vanilla-bridge inf-bridge; do
    node tools/minestom/proxy/social.js "--current=$mode" || exit 1
done
```
