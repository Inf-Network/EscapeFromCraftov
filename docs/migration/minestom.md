# Craftov 独立服

`platform/minestom` 是 Minecraft Java 1.21.11 的可执行服务端，使用 JDK 25。它直接调用 `core` 的规则。根目录的 `:jar` 仍是完整 Paper 插件，内含同一份匹配实现。参照 Inf-Skyblock 的 `game`、`platform/minestom` 和独立测试入口，保留完整旧服运行，逐批接入新服。

## 本地验证

在独立 worktree 运行。默认需要 Velocity 现代转发。只有显式设置 `CRAFTOV_AUTH=local` 才允许本机离线客户端。两种模式都只监听 IPv4 回环地址。

```bash
./gradlew :jar :core:test :platform:minestom:installDist :platform:minestom:test
(cd tools/bot && npm ci)
CRAFTOV_AUTH=local CRAFTOV_PORT=26144 CRAFTOV_WAIT_SECONDS=3 \
  platform/minestom/build/install/craftov/bin/craftov
# 另一个终端
PORT=26144 node tools/minestom/smoke.js
```

无模板时会生成一块可步行撤离的小型 `proving`。要加载完整地图，在自己的 worktree 中用 `tools/shots/shots.py setup --port 26141` 准备 Paper。运行 `server/run/start.sh`，等待资源包生成、地图就绪，输入 `stop` 并等进程退出。使用带 PyYAML 的 Python 3 导出到新目录。导出只选择地图定义和对应的 region，不含玩家与插件数据。

```bash
python3 tools/minestom/export_maps.py build/world-content
python3 tools/minestom/pack.py
./gradlew :platform:minestom:test --rerun-tasks
CRAFTOV_AUTH=local CRAFTOV_PORT=26142 CRAFTOV_WAIT_SECONDS=3 \
  CRAFTOV_CONTENT="$PWD/build/world-content" CRAFTOV_PACK_PORT=26148 \
  CRAFTOV_PACK_FILE="$PWD/build/minestom/pack/craftov.zip" \
  platform/minestom/build/install/craftov/bin/craftov
# 另一个终端
PORT=26142 node tools/minestom/smoke.js
```

控制台 `list` 显示人数、活动对局和保留席位，`stop` 正常停服。离线集成测试使用 `build/world-content` 时会额外逐区块验证导出和编码。性能复测见[基准记录](../benchmarks/README.md)。

## 本批范围

- `/party invite 玩家`、`/party accept`、`/party leave`、`/party kick 玩家`。队长排队，队伍最多三人。`/cv` 打开终端，`/cv deploy` 选择地图与难度。也可使用 `/cv queue proving NORMAL`、`/cv queue rustport NORMAL`、`/cv queue chiyuan SECRET`。赤渊只开机密与绝密。末尾加 `ranked` 报名排位，默认全队满 3 级。普通与排位同池，`/cv rank`、`/cv report` 查看[个人段位与战报](rank.md)。
- `/cv cancel` 撤销整队报名。地图和难度分池，达到出生组与最大队数的较小值时开局，也可等倒计时。开局名单冻结，[每队随机分到不同出生组](spawn-groups.md)，成员依次使用组内落点。`/cv status` 查看常驻撤离点，站入范围并等待读秒，离开重置。`/cv exits` 查看[全部开放条件](exits.md)。`/cv leave` 放弃。断线后保留席位，超时回大厅。
- 环境变量 `CRAFTOV_MAX_SQUADS`、`CRAFTOV_WAIT_SECONDS`、`CRAFTOV_RECONNECT_SECONDS` 默认分别为 4、30、120。`CRAFTOV_CONTENT` 默认 `content`。本地内置包源读取 `CRAFTOV_PACK_FILE`，只监听 `127.0.0.1` 的 `CRAFTOV_PACK_PORT`，默认 21211。也可使用[外置包源](../../tools/minestom/pack.md)。
- `/cv stash` 与 `/cv bag` 支持[配装和物资整理](cargo.md)，箱子使用原地图的交互位置、外观和基础掉落表。新建档案一次性发新手物资，带出时清除试用物品，仓库溢出转到暂存箱。[对局生命与移动、基础交互、敌方实体](encounters.md)已接入。[个人运气](luck.md)、[商人和邮件](trader.md)、[战绩与报告](rank.md)、[入场和保险](insurance.md)已接入[战术终端及部署流程](terminal.md)。原版客户端可进入普通测试服，比赛服使用[单独的报名名单和数据](client-event.md)。测试服不会向正式服发放奖励。部分玩法和外部插件适配仍在开发。

## 第三方兼容

[现行代理文件复测](proxy-current.md)覆盖了原版 1.21.11 和 INF 1.9.1 在有桥、无桥两种配置下的认证、资源包、重连、步行撤离和结算。

Minestom 没有 Bukkit 插件宿主。保留已有 Paper 发行版及其插件目录。新服只加载独立核心，按以下边界验收。不要把原 `plugins` 整目录复制进 test。

| 原来的组件 | 新服接入与待验收范围 |
|---|---|
| Craftov | 匹配共用规则，独立服内置场景、组队与对局。剩余系统见[迁移地图](inventory.md)。 |
| CraftEngine、BetterHud | 继续在 Paper 导出原资源包，客户端已验证字体和素材。动态占位符、完整罗盘与界面还需适配。 |
| LuckPerms、LiteBans | 独立代理已验证 LuckPerms 群组前缀和管理权限刷新，参见[适配器](proxy.md)。全网封禁和分服配置尚待联调。 |
| TrChat、TAB-Bridge | 已有 Velocity 的 TrChat 与 TAB。新服按实例和队伍隔离本地聊天与列表，独立代理已验证[TrChat 双向频道与 TAB 名单隔离](social-test.md)。TAB-Bridge 和完整线上设置待联调。 |
| PlaceholderAPI、VaultUnlocked | 保留在 Paper。[PlaceholderAPI 只读扩展](paper-bridge.md)已实测在线、排队、练习和局数等公开状态。VaultUnlocked 的权限与经济查询仍在原宿主。 |
| Meta、packetevents、JoinMessage | 代理侧现有 Meta 和 packetevents 继续运行。已用独立昵称协议测试和大厅进退提示回归。真实账户服务与皮肤切换尚未验证。 |

## inf 独立部署

`tools/minestom/stage-test.sh` 从干净版本上传可执行目录、模板与包到 `~/minecraft/craftov-test/releases/<提交号>`，不会启动或改动其他服。仅在测试服空闲时停它，在该目录的父级 `craftov-test` 切换 `current` 软链接到目标版本，同步 `current/start.sh` 和 `current/server.properties` 后运行 `/usr/bin/python3 ~/.local/bin/mcm ctl start craftov-test --wait`。回滚用同样步骤指回旧目录。使用 Velocity 现代转发文件，启动器只传文件路径。

脚本会在本机临时目录准备一份完整发行内容，首次部署时传输全部文件。后续部署以 `current` 指向的发行目录为参考，按文件内容比对，在接收端独立复制已有文件。旧目录中已经删除的依赖不会带入新目录，两个版本不共享硬链接。传输完成后逐文件校验 SHA-256 和文件总数，并检查启动权限。只有看到「校验通过」才可以切换。遇到同名目录会停止，保留原有文件。`--check-only` 只检查本地地图和资源包是否齐备。

在工作树执行 `python3 -B tools/minestom/test_stage.py` 可用临时目录模拟首次上传、重复发布、内容改变及传输损坏。脚本使用真实 rsync 和本地模拟的接收端，不会连接测试服。

测试后端为 `127.0.0.1:21210`，本机资源包源为 `127.0.0.1:21211`。代理入口需将 `craftov-test` 注册到此后端并由 PackBridge 转发资源包。后端不对公网开放。不要在群组代理上运行离线假人。

## 物资回归

构建发行目录后，在独立 worktree 根目录运行 `node tools/minestom/loot-test.js`，脚本会使用自己的临时目录和 26147 端口。普通箱子和试用箱子均从地图定义生成，空箱再次打开不会重抽。测试覆盖逐次领取、重新打开、撤离、放弃与重启后盘点。`node tools/minestom/storage-test.js` 另测关服与崩溃。
