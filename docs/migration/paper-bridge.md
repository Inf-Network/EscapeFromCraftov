# 在 Paper 大厅显示 Craftov 人数（#324）

已有的 Paper 菜单和计分板可以通过 PlaceholderAPI 查看 Minestom 的在线人数。旧插件保留在 Paper 的 `plugins` 目录。这个扩展提供只读数据，不操作游戏档案、经济或权限。Minestom 独立运行时不需要安装 Paper 或扩展。

## 安装

1. 运行 `./gradlew :platform:paper-bridge:jar :platform:minestom:installDist`。把 `platform/paper-bridge/build/libs/craftov-paper-bridge.jar` 放到使用 PlaceholderAPI 的 Paper 大厅服 `plugins` 目录。
2. 为一台 Minestom 准备一个独立的共享目录。让 Minestom 进程能够写入，Paper 大厅进程能读取。最简单的部署是两个进程使用同一个系统用户。分别给两个进程配置 `CRAFTOV_PUBLIC_DIR`，值为同一目录的绝对路径。若使用不同系统用户，在支持 POSIX 权限的文件系统上将共享目录设为共同组所有并开启 setgid，目录权限可用 `2750`。新文件权限为 `0640`，组内的 Paper 用户只需读权限。
3. 启动两端。在 Paper 控制台执行 `papi parse --null %craftov_available%`，正常时应返回 `true`。执行 `papi parse --null %craftov_online%` 查看在线人数。

| 占位符 | 含义 |
| --- | --- |
| `%craftov_available%` | 数据在五秒以内为 `true`，否则为 `false` |
| `%craftov_online%` | 下列四类在线人数之和，不含离线保留席位 |
| `%craftov_lobby%` | 大厅中尚未排队的玩家 |
| `%craftov_queued%` | 等待匹配的玩家 |
| `%craftov_playing%` | 已进入对局世界的在线玩家 |
| `%craftov_practice%` | 个人练习或单人训练中的玩家 |
| `%craftov_raids%` | 活动对局数量，不计个人练习和单人训练 |

Minestom 在正常服配置目录后才启用发布，比赛服不发布。每 20 tick 汇总一次，后台线程原子替换 `craftov-counts.txt`。只含时间戳和统计数字。Paper 每秒在异步任务中读取，调用占位符时不访问磁盘。文件不存在、格式异常、时间在未来或已经过期时，各数字返回 `0`。后台存储暂时不可用时，下一轮会继续尝试。

## 在已有菜单中显示各地图的排队人数（#755）

大厅安装 `craftov-paper-bridge.jar` 1.1.0 后，可以继续使用原来的七个占位符。分地图查询默认关闭。要启用，在 Minestom 环境中额外设置 `CRAFTOV_PUBLIC_QUEUES=rustport,chiyuan`，重启该后端。名单使用英文地图 ID，用逗号分隔，最多 64 张地图。每个 ID 由 1 至 64 个小写字母、数字、下划线或短横线组成。

| 在 Paper 菜单或计分板中填写 | 显示内容 |
| --- | --- |
| `%craftov_queued_rustport_normal%` | 锈港常规的等待人数 |
| `%craftov_queued_rustport_confidential%` | 锈港机密的等待人数 |
| `%craftov_queued_chiyuan_secret%` | 赤渊绝密的等待人数 |

按在线且仍在大厅等待匹配的玩家逐人计数。排位队伍与普通队伍共池。取消、出发和断线的玩家不再计入下一次快照。未列出的地图、测试地图和未开放的难度查询均返回 `0`。原来的 `%craftov_queued%` 包含所有匹配池，可能高于公开人数之和。旧版扩展无需升级即可继续使用原有总数，新版扩展连接只发布总数的旧后端时，分地图人数为 `0`。

`craftov-counts.txt` 保留原 v1 格式。可选文件 `craftov-queues.txt` 使用相同的时间戳，每行只包含地图和难度组成的键及人数。两次发布之间只读到一份新文件时，分地图人数暂时为零。过期、缺失或损坏的明细不影响总数。两端继续使用独占的共享目录，不要让两台后端写同一目录。保留 `CRAFTOV_PUBLIC_DIR` 并清空公开名单，重启后端，下一次发布会移除旧的明细文件。

## 独立回归

在独立工作树准备 `build/papi-input/`，放入自己的 Paper 1.21.11 测试发行文件 `paper.jar`、`libraries/`、`cache/`、`versions/` 和该测试服已接受的 `eula.txt`，另放入官方发行包 `PlaceholderAPI-2.12.3.jar`。脚本只把这些文件复制到临时工作目录。不要放入真实玩家档案。先构建两个模块并在 `tools/bot` 执行 `npm ci`。

运行 `node tools/minestom/papi-test.js`。测试脚本通过 `lsof` 核对进程，成功后删除临时副本，失败时保留日志。只连接自己启动的回环 Minestom 26260，在 Paper 26261 的控制台读取真实占位符。覆盖未开服、重载 PlaceholderAPI、大厅、排队、进局、停掉 Paper 时对局正常结算、重启 Paper 恢复查询、停掉 Minestom 后过期返回零。`PublicCountsTest` 另测无效格式、计数溢出、缓存过期和原子替换。

分池场景还需在工作树准备三张地图的 `build/world-content` 导出。运行 `node tools/minestom/papi-test.js --pools`，脚本在临时目录启用锈港，并把试验场也写进名单以验证测试地图始终不公开。先后在试验场、赤渊和锈港报名及取消，分别核对锈港常规、机密与未公开的匹配池。带着非零队列重载 PlaceholderAPI 后进入对局，确认等待人数归零。再次报名并停掉独立服，检查最后一份非零数据到期后归零。

另在隔离三图环境把公开名单切到 `chiyuan,proving`，使用相同的服务端和桥接插件验证机密、绝密两档的实际报名。共享明细只有 `chiyuan_confidential` 和 `chiyuan_secret`，未开放的 `chiyuan_normal` 查询结果为 `0`。
