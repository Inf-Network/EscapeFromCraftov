# 测试地图访问与组队报名（#514）

普通玩家可用 `/cv deploy` 选择当前可进入的地图，或用 `/cv queue rustport NORMAL` 报名锈港。试验场的指令是 `/cv queue proving NORMAL`。`/cv queue` 省略地图时仍指试验场，权限不足时会拒绝报名，不会把玩家改送到其他收费地图。

## 部署设置

`CRAFTOV_TEST_MAPS` 控制当前 Minestom 后端是否对所有人开放已发布的测试地图。接受 `true` 或 `false`，忽略大小写。空串、拼写错误和其他值会阻止启动。更改后需要重启该后端。

| 启动方式 | 未设置开关时 | 部署操作 |
| --- | --- | --- |
| 正式后端，`CRAFTOV_AUTH=velocity` 或未设置认证方式 | 关闭 | 保持未设置或明确设置 `CRAFTOV_TEST_MAPS=false`。请确保启动环境未继承测试服的 `true`。 |
| 独立 `craftov-test` 使用本仓库的[专用启动脚本](../../distribution/minestom/start.sh) | 脚本传入 `true` | 已有实例若仍在使用外部旧脚本，需同步新脚本或在它的启动环境中加 `export CRAFTOV_TEST_MAPS=true`。只切换 `current` 时也要核对实际执行的脚本。 |
| 本机开发，显式 `CRAFTOV_AUTH=local` | 开放 | 离线脚本沿用原设置。要模拟关闭，请传 `CRAFTOV_TEST_MAPS=false`。 |

开关关闭后，只有当前连接持有有效的签名管理员身份才能进入测试图。Velocity 插件根据 `craftov.admin` 权限签发管理员标记。请在需要管理员例外时配置双方的 `CRAFTOV_BRIDGE_FILE` 和匹配的 `CRAFTOV_BRIDGE_BACKEND`，并用 `/cv identity` 核对。转发密钥仍按原流程配置。没有签名、身份过期、只有同名权限组或仅把后端命名为 `craftov-test` 均不会获得例外。开关只影响地图准入，不授予管理员权限，也不开放物品目录。

## 与 Paper 的对应关系

[Paper `canPlay`](../../src/main/java/net/infnetwork/snowball/craftov/CraftovPlugin.java) 使用 `test.enabled` 或 `craftov.admin`，[MatchService](../../src/main/java/net/infnetwork/snowball/craftov/match/MatchService.java) 在报名和开局逐人复核。独立服使用上面的专属环境变量，保留已发布地图的 `test` 标记。自定义 `test: true` 地图同样受限。沿用现有地图读取规则，缺少 `test` 时只有 `proving` 默认视作测试图。停用地图、训练场及地图难度限制不因开关或管理员身份而放宽。个人训练仍从 `/cv training` 进入。

- `/cv help`、`queue` 和 `deploy` 的地图、难度及后续补全按本人资格过滤。原版对话框、资源包面板和箱式终端均隐藏无资格地图。缓存选择失效时重新选取可见地图，当前没有可用地图时给出提示。已经排队的玩家仍可 `/cv cancel`。
- 菜单预览、直接指令和开局使用同一份地图资格判断。管理员队长不能带普通成员绕过限制。队长看到未就绪人数，不公开队友的具体权限。补位后仍按报名时的原队分别检查。开局前失去资格的队伍取消报名，不建立出发快照或扣入场费，其他合格的补位报名可继续。
- 开局后的已入场成员按原席位重连，不因身份刷新重复报名或扣费。测试地图原有的结算规则保持不变。

## 本地回归

需要 JDK 25、本地 Gradle 与 npm 缓存、Python 3 和 PyYAML、`lsof` 以及本树 `build/world-content` 下的导出地图。

```sh
npm ci --offline --ignore-scripts --no-audit --no-fund --prefix tools/bot
mkdir -p build/map-access-tmp
JAVA_TOOL_OPTIONS="-Djava.awt.headless=true -Djava.io.tmpdir=$PWD/build/map-access-tmp" \
  ./gradlew --offline --no-daemon --max-workers=2 --no-build-cache :core:test :platform:minestom:test :platform:minestom:installDist
node tools/minestom/map-access-test.js
```

2026-12-15 在基线 `2aeccf174` 的独立工作树验证。核心 35 项和 Minestom 817 项全部通过。[MapAccessTest](../../platform/minestom/src/test/java/net/infnetwork/snowball/craftov/minestom/MapAccessTest.java) 用临时密钥和内存中的连接检查默认关闭、签名管理员、混合资格队伍、等待期间撤权、未扣费和独立补位报名。原有观战重连用例显式开放自己的测试图。

[回环脚本](../../tools/minestom/map-access-test.js) 仅使用自己的 `127.0.0.1:26974` 子进程、临时地图副本和离线账号。四轮分别覆盖关闭测试图的完整地图集、关闭后无可用图、本机默认开放及显式开放。核对帮助、补全、三种菜单、直接报名、拒绝前后档案一致、普通地图双人入局和自定义测试图。资源包面板通过模拟加载回执检查下发内容，未验证客户端像素。

隔离代理脚本 `tools/minestom/proxy/run.js` 和 `tools/minestom/proxy/social.js` 为自己的游戏后端显式传 `true`。本次只检查了代理脚本语法，完整 Velocity 联调留给整合分支。专用启动脚本用临时目录和替身命令核对了未设置、显式开启和显式关闭三种结果，没有连接现有代理或部署服务。
