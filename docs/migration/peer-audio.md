# 同局近场动作声（#672）

正式行动中，服务器确认主动作时，本人听一次原有的第一人称音效。同一局内、距离不足 32 格的其他参与者各听一次有方向的近场音。队友和对手遵循相同规则。每位接收者按自己的资源包加载状态选择声音，未加载时使用原版烟花爆裂声。

## 播放范围与隐私

- `ActionCues.primary` 在已有的动作确认点调用 `PeerAudio`。动作是否命中不影响旁听声音。聚焦、补充完成、命中音、粒子和命中标记沿用本人反馈路径。
- 只遍历本局实例的玩家，再核对实例、当前连接和有效席位。跳过本人、相同 UUID 的连接和旁观者。结算离场、切换实例或断开连接后不补播。训练和个人靶场不发送近场音。
- 复用 Paper 的 `.near` 声音事件。可用音效名来自随服务端打包的物品表。三维距离按角色坐标计算，范围取 `weapons.audio.near-mid` 的上限，默认 32 格。音量从 0.8 线性降至 0，达到上限时不发包。
- 为保留方位并避免原版客户端提前衰减到静音，声源放在听者朝向动作来源的方向上，距听者 4 格。两人重合时使用听者自身位置。声音包不附带玩家标识、昵称、命中目标或结果。声音仍可用于判断方向和大致距离。

本次只恢复附近玩家的主动作声。未加入中远距离混音、墙体滤波、环境混响或延迟播放。原有动作判定、物品、数值、HUD 和结算均不变。

## 隔离复测

使用 JDK 25、Gradle 离线缓存、`tools/bot` 依赖，以及本工作树的 `build/world-content` 和 `build/minestom/pack/craftov.zip`。脚本在 `build` 下创建临时目录，校验 127.0.0.1 的 27768 和 27769 端口归属，退出时关闭子进程并移除临时档案。

```sh
export JAVA_TOOL_OPTIONS=-Djava.awt.headless=true
./gradlew --offline --max-workers=1 :platform:minestom:installDist :platform:minestom:test \
  --tests '*encounter.*' --tests '*TrainingSummaryTest' --tests '*RaidAdmissionTest' \
  --tests '*PeerHandTest' --tests '*RejoinGraceTest'
node tools/minestom/peer-audio-test.js
```

五个临时账号分两局。第一局同时检查本人、2 格外带包队友、2.5 格外无包对手和 60 格外同局玩家。第二局的玩家与第一局的动作来源同坐标，双向检查串音。脚本比较命中与未命中时旁听者收到的音效、方位、音量和音高，并检查拒绝输入、练习隔离和结算后静默。单测还覆盖重叠位置、垂直距离边界、旧连接和发送失败。

Mineflayer 校验资源包 SHA-1 并模拟加载或拒绝回执。协议回归可确认收包和参数，实际听感需要图形客户端核对。
