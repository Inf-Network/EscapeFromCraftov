# 从注册入口到原局重连（#463）

原版 **1.21.11 和 26.4** 在独立 Velocity 4.4.0-1 上，分别用临时账号完成注册和登录。两个客户端都能进入 Minestom 1.21.11，组队进入试验场，断开后由新进程回到原局。两人分别确认放弃，各自只生成一条战报。

这里使用 [#453 的协议 778 候选构建](limbo.md)、Meta 和临时 PostgreSQL，未载入昵称模拟插件。两个客户端均为离线测试身份，不涉及正版绑定、真人档案、共享代理或正式服。后端使用从 Paper 导出的机库和试验场。没有验证成功撤离或比赛入口。其余五个版本在该认证组合上只验证到注册首屏。[七版原地图联测](versions.md)使用另一套代理配置。

## 如何核对结果

1. 启动临时空库，检查迁移、账号表和插件状态。以不同的随机名字分别启动两个原版客户端。只有本轮代理和客户端均到达注册流程、且尚未向后端转服，才通过游戏聊天框提交注册命令。
2. 每次连接都核对认证成功提示、代理到 `craftov-test` 的连接、PackBridge 的本地下载地址和内容摘要、资源加载结果及后端回执。首次入厅另查普通玩家身份。
3. 1.21.11 发出邀请，26.4 接受，队长报名。核对两端行动号、小队号和服务端同一份对局标识。出发时两个独立档案都应有对应的部署记录。
4. 每人依次从暂停菜单断开，启动新客户端，用原账号按登录提示进入。核对本人的档案 UUID、活动对局、部署记录和游戏里的小队编号均未改变。随后确认放弃并返回大厅。
5. 关闭客户端后复查临时库中仅有两个账号。两名玩家各自只有一份试验场放弃战报，档案中已无活动对局和部署记录。退出清理临时库、密钥、合成档案及备份、客户端命令历史和驱动请求。

## 复跑

按[首屏验证说明](limbo.md)在独立 macOS 工作树准备同一组本地依赖、临时库工具和两个版本的官方客户端缓存，再按[原地图回归](versions.md)准备 `build/world-content` 和 `build/minestom/pack/craftov.zip`。两处资源包内容必须一致。所有游戏及代理端口均为回环地址。不要同时运行其他代理场景。

```sh
./gradlew --offline -Djava.awt.headless=true :platform:velocity:jar :platform:minestom:installDist
export SHOTS_PYTHON=/opt/homebrew/bin/python3
node --test tools/minestom/proxy/social-harness-test.js
node tools/minestom/proxy/social.js --auth-play
```

`--auth-play` 单独使用。`--limbo` 和 `--limbo-778` 仍然只看首屏，不提交命令。六张截图位于工作树 `build/social/run-*/shots/`。清理失败时会报告需检查的本轮目录。[本轮检查摘要](evidence/auth-play-463.txt)只列输入指纹和验证结果。
