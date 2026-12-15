# INF 跨服时清除 Craftov 状态（#617）

在同一个 Velocity 入口切换子服时，INF 只在当前子服确认后展示 Craftov 的阶段、HUD 和视野过渡。普通子服不响应 Craftov 的 M、B、K 操作。回到 Craftov 后重新确认阶段、HUD 和菜单高度。原版客户端、模组 ID、键位配置、HUD 偏好和本机登记文件保持原样。

## 连接边界

- [BackendSession](../../client/src/main/java/net/infnetwork/snowball/craftov/client/BackendSession.java) 按客户端 PLAY 处理器管理状态。退出 PLAY、处理器被替换、收到新的 Join Game 或断线都会结束旧会话。配置阶段的 Fabric 回调和每刻对当前网络监听器的核对互为补充。渲染、按键、布局上报、报名与收包都会检查当前连接，网络回包额外核对 Fabric 发送方。
- 每次新握手清空旧的阶段、平滑视野、HUD 帧、布局上报记录和排队中的 INF 快捷键。在线 HUD 编辑页还检查打开时的会话序号，旧页面不能把草稿保存到后续会话。跨维度、重生、入场镜头和长时间待在大厅本身都不会清空握手。
- 对复用同一 PLAY 处理器的实现，命令树只提供停用信号。看见过 `/craftov` 或 `/sdz` 后，替换的树里两者都消失时即停用，单独保留 `/cv` 也一样。若只见过 `/cv`，则在该入口消失时停用。停用后，旧 `hello`、`state` 和 HUD 包在不匹配的命令树上不能重新激活。恢复入口仍需新握手。转发的报名身份须再次确认，矛盾或无效的身份信息仍然拒绝。比赛服保持可以先发挑战，再发普通握手。
- 旧协议不携带子服标识或序号。如果其他代理完全复用同一 PLAY 处理器、没有新 Join Game，且一直隐藏命令或保留相同入口，客户端无法识别这个边界，也不能区分内容相同的新旧握手。同服中途过滤出已知入口再将它们全部隐藏，也可能停用增强功能。对这类代理需另行约定明确的离服信号或有期限的能力。当前实测的 Velocity 会新建 PLAY 处理器，未改生产代理或服务端。

## 隔离实机回归

本地测试使用 macOS、JDK 25、带 Pillow 13 的 Python、原版 1.21.11 缓存 `build/clients/mc`、对应 Fabric API `build/clients/fabric/`、Velocity 4.4.0-1 `build/proxy/input/velocity-4.4.0-1.jar` 和 `build/world-content`。从独立工作树根目录依次运行。测试占用回环 27171–27174，分别供代理、Craftov、普通后端和截图代理使用。

```sh
export JAVA_TOOL_OPTIONS=-Djava.awt.headless=true
./gradlew --offline --max-workers=2 :platform:minestom:installDist
./gradlew --offline --max-workers=2 -p client build
python3 -B tools/minestom/proxy/inf_switch.py
python3 -B tools/minestom/proxy/inf_switch.py --hidden
```

[实机脚本](../../tools/minestom/proxy/inf_switch.py) 每轮新建测试目录、随机离线账号与临时转发密钥。仅使用本机回环，测试结束关闭客户端和三个子进程，删除转发密钥。普通后端 [InfSwitchPeer](../../tools/minestom/proxy/InfSwitchPeer.java) 不发送 Craftov 消息，提供同名 `/cv` 和一个用于检查链路的 `/probe`。[InfSwitchCommands](../../tools/minestom/proxy/InfSwitchCommands.java) 是只装到临时 Velocity 的测试插件，记录命令根是否存在。`--hidden` 会从双方命令声明中移除 `craftov`、`cv`、`sdz`，仍允许命令正常转发。这两份夹具不随发行件分发。

两轮均用同一客户端进程完成 Craftov → 普通服 → Craftov → 试验场 → 大厅。脚本核对切服前后两次握手、阶段顺序和快捷键打开的页面。切到普通服后分别按 M、B、K，核对画面、后端收到的命令及插件消息，再发送一次 `/probe` 检查输入链路。全隐藏场景下，关闭结算页时原版客户端会对未声明的 `/cv ui` 弹出确认框，夹具核对该页面并完成关闭后再检查大厅。每轮 16 张截图保留在本树 `build/inf-switch-*/shots/`。

[脱敏实测记录](evidence/inf-switch-617.txt)对照了两轮指纹、连接计数及状态变化。此次未启用服务器资源包、第三方认证或比赛名单。比赛证明、复用同一 PLAY 处理器时的迟到包和视野重置由 Java 测试覆盖。没有在实际代理中伪造这些转场。
