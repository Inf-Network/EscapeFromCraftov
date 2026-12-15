# #614　群组身份未确认时的聊天限制

配置 `CRAFTOV_BRIDGE_FILE` 后，玩家需要当前连接的有效签名回执才能发言。即使关闭 `CRAFTOV_NETWORK_CHAT`，大厅和小队也遵守回执里的 `trchat.muted`。未配置身份桥的独立服仍可直接使用普通聊天。

| 身份状态 | 发送结果 |
| --- | --- |
| 首次进入、重连后等待回执、上次确认已过期 | 拒绝发言。本人看到「群组身份尚未确认或已过期，暂时无法发言，请稍后重试。」`/cv identity` 也能查到此状态。 |
| 有效身份带个人禁言，或后端仍处于全局禁言 | 拒绝发言。本人看到「当前无法发言。」解除其中一项不会解除另一项。 |
| 身份有效且无禁言 | 大厅和小队沿用原有接收范围。跨服频道仍需单独授权。被拦截的消息不会补发。 |

每 400 tick 发起一次刷新。等待新回复期间，上一份已确认身份仍按原期限生效。期限从该份身份对应的**请求发出时**起算，满 30 秒失效。新请求不会延长旧期限。退出会丢弃该连接的快照和未完成请求，同一账号重连也要重新确认。

禁言限制发送，玩家仍能收到原本有权看到的消息。大厅的 `/ac`、`/sc`、`/bc` 逐条发送和选定频道后发言均受限制。频道权限被撤销时，原频道消息不会转发到本地。`/nc` 可退出频道。行动中的普通聊天仍限原局原小队，[实时观战](spectator-chat.md)沿用这条发送检查。

## 离线复测

使用 JDK 25、已有的 Gradle 缓存、`tools/bot/node_modules`、`lsof` 和 `build/world-content` 中的 `proving` 地图。在独立工作树根目录运行。

```sh
JAVA_TOOL_OPTIONS=-Djava.awt.headless=true ./gradlew --offline --no-daemon --max-workers=2 \
  :platform:minestom:installDist :core:test --tests '*IdentityWireTest' \
  :platform:minestom:test --tests '*BridgeMuteTest' --tests '*ChannelCodecTest' \
  --tests '*PracticeSocialTest' --tests '*SpectatorReconnectTest' --tests '*MapAccessTest'
node tools/minestom/bridge-mute-test.js
```

- [Java 测试](../../platform/minestom/src/test/java/net/infnetwork/snowball/craftov/minestom/BridgeMuteTest.java)用可控时钟检查 30 秒前一纳秒、恰好 30 秒、迟到或无效签名、重复回执和重连。另在内存中通过 `Game` 收发频道帧，检查全局禁言开关、个人禁言、频道权限变化、授权接收与禁止本地误投。
- [四人回环](../../tools/minestom/bridge-mute-test.js)先跑无桥，再用一次性 32 字节密钥模拟身份桥回复。脚本只连接自己在 `127.0.0.1:27161` 启动的 Minestom，启动前检查空闲，登录前核对监听地址和进程。每轮使用独立临时目录和随机离线账号，结束后删除测试档案和密钥。
- 观察两名队友、一名同局其他队玩家和一名大厅玩家。分别检查大厅和原局重连，重放旧连接回执，跳过下一轮刷新回复，实际等待原回执超时，再确认普通身份。逐条比对每个连接收到的消息和次数，拒绝提示仅发本人。

回环使用 `CRAFTOV_AUTH=local`，未启用跨服频道。它验证真实后端和 Mineflayer 聊天往返。Java 测试覆盖频道与全局禁言处理。没有连接生产代理、权限库或线上禁言库。真实插件组合的既有验证范围见[群组联调](social-test.md)。
