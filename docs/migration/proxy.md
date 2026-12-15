# Velocity 本地集成回归（#265）

2026-12-14 在 `e055fc0d` 上完成三轮双客户端回归。两种协议都能通过 Velocity 进入 Minestom，走 PackBridge 下载同一份资源包，取消后再匹配、分属同局不同小队、步行撤离并返回大厅。最后一轮还验证了端口占用时第二份脚本会提前退出，已经运行的那一轮未受影响。

## 复跑

在独立 Git worktree 根目录执行。使用 JDK 25、Node.js 24、`lsof` 和 `unzip`。先将下列三个输入文件放到本 worktree 的 `build/proxy/input/`，不要用指向别处的符号链接。回归脚本只使用本地文件，无需登录代理主机，也无需提供代理配置或转发密钥。

| 文件 | 本次输入的指纹 |
| --- | --- |
| `velocity-4.2.1-SNAPSHOT-36.jar` | SHA-256 `62a06a6bbf3c48b72473ac64a1bdea38e940b82780a99998e83b42d34022b42c` |
| `PackBridge-0.1.0.jar` | SHA-256 `f1f8426256a4e7cc07d2bdcb6f7b62aba6707f2c32043d672c24bd2e2d3f0ab7` |
| `craftov.zip` | SHA-1 `f9ab9d83236b0a0ee2dec454a23e45a88f29bdc6`，28,633,407 字节 |

可使用[本地导出的包](../../tools/minestom/pack.md)。脚本会校验 ZIP 完整性，并以本次输入重新计算 SHA-1。

```bash
mkdir -p build/proxy/input
# 准备好上表的三个文件后运行
./gradlew :platform:minestom:installDist
(cd tools/bot && npm ci --ignore-scripts --no-audit --no-fund)
node tools/minestom/proxy/run.js
```

已构建当前版本并安装依赖后，只需重复最后一行。依赖已缓存时，Gradle 和 npm 均可加 `--offline`。成功时最后一行是 `PASS proxy regression, both JVMs stopped and ports released`。失败时退出码非零。查看终端中的断言以及本轮 `build/proxy/run-*/proxy/velocity.log` 和 `game/minestom.log`。

## 隔离与检查方法

[启动脚本](../../tools/minestom/proxy/run.js)每轮新建目录，生成两份独立测试配置和 32 字节随机转发密钥。Velocity 使用离线测试账号，后端开启 `MODERN` 转发，唯一后端名为 `craftov-test`。两个 JVM 都带 `-Djava.awt.headless=true`。脚本先检查四个端口，再按两个子进程的 PID 核对实际监听地址。只在核对通过后连接假人。退出时关闭本轮启动的进程、删除临时密钥并检查端口释放。

| 监听地址 | 用途 |
| --- | --- |
| `127.0.0.1:26170` | Velocity，两个假人的唯一游戏入口 |
| `127.0.0.1:26172` | Minestom，内置小型 `proving`，匹配等待 3 秒 |
| `127.0.0.1:26173` | Minestom `PackOrigin`，只提供本轮 ZIP |
| `127.0.0.1:26174` | PackBridge，对客户端提供下载并转发到包源 |

脚本不使用 26171，不加载真实代理配置或其他群组插件。两个 jar、ZIP、运行配置和日志均留在被 Git 忽略的 `build/` 下。

## 实测结果

本次在 macOS ARM64 上使用 Velocity `git-7fc49913-b36`、PackBridge `0.1.0`、Minestom `2026.05.17-1.21.11` 和 Mineflayer `4.39.0`。[客户端脚本](../../tools/minestom/proxy/clients.js)使用两个随机离线名字，均按 Java 1.21.11 协议连接。

| 检查 | 结果 |
| --- | --- |
| 原版协议 | 收到一次 `craftov:hello`，内容为单字节 `01`。忽略握手后，整个流程没有收到 `craftov:state`，普通指令可用。 |
| INF v1 | 回送单字节 `01` 后依次收到 `0 → 1 → 0 → 1 → 2 → 3 → 0`，对应大厅、排队、取消回大厅、再排队、局内、撤离读秒、回大厅。每个状态包只有一个字节。 |
| 下载和回执 | 两端各收到一次可选包推送，下载地址都已改为 26174。直接 GET，不跟随重定向。两次 HTTP 200，字节数与上表一致，下载内容、推送和源文件的 SHA-1 相同。Minestom 分别记录 `status=SUCCESSFULLY_LOADED`。 |
| 匹配与撤离 | 两端分别排队、查询状态、取消，再一起排队。最后一轮均进入行动 #1，分别为第 1、2 小队。两人从不同出生点走到中心撤离点并等待读秒，各自收到撤离成功提示，`/cv status` 均为大厅。后端记录 `Closed raid 1`。 |
| 重复启动与清理 | 已有回归占用端口时，第二次启动报 `Test port already in use` 并退出。首轮进程继续完成测试，两个 JVM 正常退出，四个端口均释放。 |

**验证边界**　Mineflayer 实际下载并核对包内容，随后模拟客户端发送接受、已下载和加载成功回执。原版与 INF 的验证覆盖网络协议，未启动图形客户端，也未验证 Fabric 模组渲染、贴图重载、正版登录或真实群组插件组合。此基线尚无档案功能，未测试持久化。

再次与 `f40bf965` 集成后，原版与 INF 协议各一个测试账号同局不同队，均已完成撤离和回城。测试覆盖代理转发、客户端包下载和 INF 状态更新，未接入线上身份、权限或经济服务。

## LuckPerms 群组身份

`platform/velocity` 是可选代理插件，使用 JDK 25，依赖代理自己的 LuckPerms。在隔离环境启动时，代理和 Minestom 分别用 `CRAFTOV_BRIDGE_FILE` 指向同一份专用的 32 字节随机文件，限制文件权限为 600，不使用 Velocity 转发密钥。两端均用 `CRAFTOV_BRIDGE_BACKEND` 指定代理里注册的后端名，默认 `craftov-test`。将 `platform/velocity/build/libs/craftov-velocity.jar` 装入该代理的插件目录。正式网络需要在代理维护窗口安装插件，单独启动测试后端不会改变代理插件。

后端只接收当前连接正在等待的账号和请求对应的身份快照。每 400 tick 刷新，快照从对应请求发出起满 30 秒失效。配置身份桥后，首份回执未到、重连待确认或快照过期时，管理与频道权限不可用，[大厅和小队也暂时无法发言](bridge-mute.md)。未配置桥时普通聊天不变。`/cv identity` 查询权限组，`/cv instances` 只对有 `craftov.admin` 的玩家显示在线数、活动局数与保留席位。聊天使用纯文本群组前缀，不解释其中的点击事件。

```bash
./gradlew :platform:velocity:jar :platform:minestom:installDist
# 额外在 build/proxy/input/ 放一个干净的 LuckPerms-Velocity-5.5.71.jar
node tools/minestom/proxy/run.js --identity
node tools/minestom/proxy/run.js
```

2026-12-14 两种配置均验证成功。启用时，两个独立测试用户都显示测试组前缀，只给其中一人添加的权限在刷新后生效。未安装时两人保持普通权限。两轮均通过资源包转发、组队分局、撤离和回城检查。权限测试使用临时文件存储，不连接群组数据库。其余第三方插件的验收范围见[兼容清单](minestom.md)。

## 比赛后端回归

`node tools/minestom/proxy/run.js --identity --competition` 为两个临时账号分别登记测试设备，验证现代转发 UUID 与比赛挑战中的 UUID 相同。两个测试账号均签名，其中一个关闭展示协议，另一个接收阶段更新。检查通过后再验证权限刷新、包下载和撤离，确保普通数据目录保持为空。`node tools/minestom/competition.js` 单独验证未报名账号和未响应比赛挑战的原版账号无法进入。
