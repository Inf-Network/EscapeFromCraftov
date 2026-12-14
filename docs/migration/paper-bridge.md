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

## 独立回归

在独立工作树准备 `build/papi-input/`，放入自己的 Paper 1.21.11 测试发行文件 `paper.jar`、`libraries/`、`cache/`、`versions/` 和该测试服已接受的 `eula.txt`，另放入官方发行包 `PlaceholderAPI-2.12.3.jar`。脚本只把这些文件复制到临时工作目录。不要放入真实玩家档案。先构建两个模块并在 `tools/bot` 执行 `npm ci`。

运行 `node tools/minestom/papi-test.js`。测试脚本通过 `lsof` 核对进程，成功后删除临时副本，失败时保留日志。只连接自己启动的回环 Minestom 26260，在 Paper 26261 的控制台读取真实占位符。覆盖未开服、重载 PlaceholderAPI、大厅、排队、进局、停掉 Paper 时对局正常结算、重启 Paper 恢复查询、停掉 Minestom 后过期返回零。`PublicCountsTest` 另测无效格式、计数溢出、缓存过期和原子替换。
