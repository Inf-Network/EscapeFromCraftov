# 练习时的 INF 状态提示（#710）

Craftov Enhancement 1.9.3 在右上角的 INF 标签中区分「大厅」「靶场」和「训练」。原版玩家仍可通过 `/cv status` 查看当前位置与练习目标。标签不依赖服务器资源包。

## 显示与兼容性

| 操作 | 1.9.3 标签 | `craftov:practice` 单字节值（十六进制） |
| --- | --- | --- |
| `/cv range` 成功进入个人靶场 | 靶场 | `01` |
| `/cv training` 成功进入单人训练 | 训练 | `02` |
| 退出、完成或超时后返回机库 | 大厅 | `00` |

- 练习继续使用 `craftov:state` v1 的大厅值 `00`。旧 INF 1.9.2 忽略新增消息，继续显示「大厅」并保留原视野过渡。1.9.3 连接旧服务器也沿用原标签。未回应 `craftov:hello` 的连接不会收到练习扩展。
- `Game` 在私有实例加载完毕、`Practice.arrive()` 成功后通知该连接。`ClientLink` 只在标签变化时单独发送提示。若握手较晚，先发当前 v1 状态，再补发仍有效的练习标签。未成功进入或在握手前已经退出的练习不会补发。
- 返厅沿用 `home` → `idle`，即使 v1 阶段没有变化也清除练习标签。断线后服务端移除该连接的 `ClientLink`。客户端在新握手、收到基础状态、离开当前子服或断开时清除旧标签。
- 这是单向的服务端显示消息。客户端仅在当前连接已握手并确认 v1 大厅状态时接受，忽略长度错误、未知值和其他阶段的消息。服务端不处理客户端发来的同名消息。练习不产生正式行动 HUD 帧，不改变装备、匹配、快捷键权限或比赛资格。

## 本地回归

在独立工作树准备 `build/world-content`（含训练地图）和 `tools/bot` 的已安装依赖。使用 JDK 25，在工作树根目录执行以下命令。

```sh
JAVA_TOOL_OPTIONS=-Djava.awt.headless=true ./gradlew --offline --max-workers=2 -p client build
JAVA_TOOL_OPTIONS=-Djava.awt.headless=true ./gradlew --offline --max-workers=2 :platform:minestom:test :platform:minestom:installDist
python3 -B -m unittest discover -s client/tools -p 'test_inf_check.py'
node tools/minestom/practice-phase-test.js
```

协议脚本只向自己在 `127.0.0.1:27920` 启动的临时实例发送请求，连接前核对监听进程。用随机离线账号并行进入靶场与训练，检查延迟握手、重复回应、练习期间拒绝匹配、两条返厅路径、训练冷却、排队取消、训练中断线重登和未握手连接。结束后关服并清理临时目录。

客户端单测通过绘制调用检查 320×180 有无状态效果时的标签和边界，并检查切服、断线和视野采样。协议回归检查消息顺序和内容。真客户端待核对两种练习的右上角文字、退出后的大厅标签、断线重登和旧版视野过渡。
