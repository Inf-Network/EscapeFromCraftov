# 代理名单名称与队伍前缀（#562）

名单可见范围由 Craftov 按行动和小队控制。代理可以继续用 TAB 管理页眉和队伍前缀。需要显示 Craftov 昵称时，在 TAB 的名称格式中单独排除 `craftov-test`。下面的配置片段已在临时代理上验证。如果已有停用条件，应保留原来适用的其他分服。

```yaml
tablist-name-formatting:
  enabled: true
  disable-condition: '%server%=craftov-test'
```

## 两种名称来源

测试参考目标群组公开展示功能的开关组合，使用合成昵称、分组和前缀。开启页眉、名称格式、计分板队伍、代理支持，关闭全服名单、布局和侧栏。没有复制群组内部配置、角色数据或真实账号，也未更改共享代理。

- 两个分服均由 TAB 格式化名称时，测试名单显示 `[List]` 和登录名。聊天可显示游戏昵称。即使后端再次发送昵称，代理仍会把名单改成自己的格式。
- 仅在 `craftov-test` 停用 TAB 名称格式时，该服显示 `[Local]` 和游戏昵称，对照服仍显示 `[List]` 和登录名。两个分服的队伍前缀均为 `[Team]`。测试使用临时 Meta 昵称应答器，未验证线上自定义占位符。

## 切服后的延迟更新

修复前，候选代理的第五次返回出现了昵称被还原成登录名的现象。同一观察者收到游戏昵称约 136 毫秒后，又收到一条显示登录名的更新。仅从收包顺序不能判断具体是哪个插件触发了这条更新。

现在使用 Velocity 转发且已启用 Meta 的后端会在登录后 20 刻检查一次，仅对仍在线、签名身份有效的原连接重发已发布的当前名称。逐个复核观察者可见范围，仍然只发送 `UPDATE_DISPLAY_NAME`，不改 `listed`。断线、换号、跨局和名称变化不会复用旧昵称。此处只做一次修正，不能保证覆盖任意时长的延迟，持续接管名单名称的插件仍需配置分服规则。

## 复跑与结果

在已准备好[隔离回归依赖](proxy44.md)的 macOS 独立工作树中执行。六个临时 1.21.11 账号在大厅、同队、对手和对照分服活动。每次确认放弃后回厅，随后由一名大厅玩家在两个分服间往返五轮。每轮核对两端可见名单、前缀和上下线提示次数。

```sh
node --test tools/minestom/proxy/tab-roles-test.js
for mode in legacy legacy-game candidate candidate-game; do
  node tools/minestom/proxy/social.js "--tab-roles=$mode" || exit 1
done
```

| 参数组 | Velocity | PacketEvents | VelocityScoreboardAPI | 名称来源 |
| --- | --- | --- | --- | --- |
| `legacy`、`legacy-game` | 4.2.1 build 36 | 2.14.0 | 2.1.1 | 分别为 TAB 和分服规则 |
| `candidate`、`candidate-game` | 4.4.0 build 1 | 2.15.1 | 2.1.2 | 分别为 TAB 和分服规则 |

[四轮记录](evidence/tab-roles-562.txt)合计 20 次往返。候选代理加载 ViaVersion 和 PackBridge，旧版组合不加载。`TRACE` 行以毫秒记录一名观察者看到的名称切换顺序。检查以客户端收到的协议内容为准，未验证图形渲染、正式代理或 26.4 客户端的相同组合。
