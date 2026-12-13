# INF 1.1.0 比赛设备登记

普通服仍支持原版 1.21.11。只有玩家主动执行 `/inf register` 才会在本机生成密钥。比赛验证通过只表示当前连接持有名单中公钥对应的私钥，无法证明硬件唯一、游戏未修改或玩家没有作弊。账号身份、比赛资格和对局规则仍由服务端判断。

## 玩家报名

1. 在支持 `.mrpack` 的启动器中导入 `inf-client-1.21.11-1.1.0.mrpack`。已有 Fabric 的玩家可以使用同版本 JAR，配合 Fabric Loader 0.20.1 和 Fabric API 0.141.7+1.21.11。游戏需要 Java 21 或更高版本。
2. 使用参赛账号直连组织者提供的报名入口。登记和比赛需要使用**同一个主机名和端口**。管理员可先把该入口指向普通服，完成报名后再切到比赛服。
3. 确认自己连接的是报名服务器，在游戏里输入 `/inf register`。按 T 打开聊天栏，点击「复制报名行」，私发给管理员。也可以点击「仅复制公钥」。这两个命令按钮只复制公开信息。
4. 管理员录入后，用同一个启动器实例和账号重新直连。看到服务端的「比赛设备验证通过」才表示成功。`/inf key` 可再次显示公钥和报名行，不会创建登记。对同一账号、地址重复执行 `/inf register` 会复用原密钥。

本机按游戏实例、玩家 UUID 和服务器地址分开保存登记。域名忽略大小写，省略端口时采用 Minecraft 的默认端口。IP、不同域名、不同端口分别登记。手动连接时请核对地址。通过服务器转服指令进入的连接不会自动签名，需从多人游戏界面直接连接。地址绑定无法认证 DNS 或服务器运营者身份。

登记文件在当前游戏实例的 `inf-event/` 下，文件名为 `<UUID>-<地址的 SHA-256>.infkey`。文件包含私钥，依靠本机文件权限保护，未加密。不要上传或分享这个目录，导出整合包时也请排除它。macOS 和 Linux 使用目录 `0700`、文件 `0600`，支持 ACL 的文件系统会限制到文件所有者。无法建立受限权限时会拒绝登记。换机、丢失或泄露时请管理员移除旧公钥，再在新实例登记。要停用本机全部登记，可退出游戏后将 `inf-event/` 移出游戏目录并妥善保管。

## 管理员与协议

`CRAFTOV_TOURNAMENT_ROSTER` 指向名单文件的绝对路径。每行写一项，UUID 与 X.509 SubjectPublicKeyInfo DER 编码的 Ed25519 公钥之间仅一个 ASCII 空格，公钥用标准 Base64，保留末尾填充。不要附加引号或聊天栏自动折行。

```text
<UUID> <Base64公钥>
```

所有消息都在 PLAY 阶段发送，通道名后的内容均为原始字节，不另加长度、字符串或 Base64 包装。

| 通道 | 方向 | 内容 |
| --- | --- | --- |
| `craftov:challenge` | 服务端 → 客户端 | 49 字节，`01`、16 字节大端 UUID、32 字节随机数 |
| `craftov:proof` | 客户端 → 服务端 | 64 字节 Ed25519 签名 |
| `craftov:hello` | 服务端发起，客户端回复 | 双方均为单字节 `01`，用于 HUD 协商 |

签名输入按顺序拼接 ASCII `craftov/competition/v1`、一个零字节和原始 49 字节挑战。客户端收到挑战即可独立应答。它只对当前直连、主机名与端口已登记、挑战 UUID 与当前登录 UUID 一致的请求签名。服务端负责验证名单、挑战时效和单次使用，并决定是否放行。

比赛服直接发送 `craftov:challenge`，客户端无需等待 `craftov:hello`。服务端验证 `craftov:proof` 成功后才发送普通 `craftov:hello`。HUD 仍需完成展示握手并收到有效 `craftov:state` 才启用。普通服可直接协商 HUD，无需发送挑战。

## 本地验证

在仓库根目录用 JDK 25 执行 `./gradlew -p client clean build`。测试和模组使用独立子构建，成品位于 `client/build/libs/` 和 `client/build/distributions/`。

`client/tools/event_client.py` 在 macOS 上通过 `tools/shots/agent` 驱动真实 Fabric 客户端。需要 JDK 25 和安装了 `minecraft-launcher-lib==8.0` 的 Python 3.10+ 虚拟环境。脚本只连接 `127.0.0.1:26186`，只使用 `build/event-client/` 下的临时实例和测试账号 `Event271Test`。它不启动或停止服务端。测试用的截图桥接模组不会加入发行包。

1. 在独立测试目录运行普通服，启用本地测试账号和资源包。执行 `python -B client/tools/event_client.py register`，脚本会从聊天栏读取公开报名行并写入 `build/event-client/roster`，保存登记和仓库截图。
2. 停止普通服。用另一个测试目录在同一端口启动比赛服，将 `CRAFTOV_TOURNAMENT_ROSTER` 指向上一步的名单绝对路径。
3. 执行 `python -B client/tools/event_client.py verify` 复用登记实例，再执行 `python -B client/tools/event_client.py guest` 使用同名空实例检查超时拒绝。截图保存在 `build/event-client/shots/`。测试结束后停止比赛服。

仓库根目录的 `clean` 会删除 `build/event-client/` 下的临时测试文件，包括登记和截图。请勿在此目录中保存真实玩家数据。
