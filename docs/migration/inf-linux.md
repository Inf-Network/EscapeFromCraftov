# Linux 上准备和核对 INF 实例（#529）

2026 年 12 月 15 日在 Linux x86_64、Python 3.14.4 的独立临时目录验证。使用 `7a12ad639a6a` 导出的 INF 1.5.1 JAR、发行 `.mrpack` 和 Fabric API 0.141.7+1.21.11。只传入测试文件和本地依赖，检查前后均核对输入摘要。实例放在空的临时目录内，测试结束后删除。见[测试输出及摘要](evidence/inf-linux-529.txt)。

## 覆盖范围

- 启动前检查、准备、更新和回滚工具共 80 项标准库测试通过。更新和回滚使用合成版本的模组与临时实例。
- 真实发行件可离线预览，使用正确的预览码后创建实例。重复创建、预览码不符、Fabric API 内容变化均被拒绝。
- 检查器从新实例识别 Minecraft 1.21.11 和 Fabric Loader 0.20.1，手填 Java 21 通过，Java 17 被拒绝。两次检查均未改写实例。
- 未启动 Linux 图形界面、实际 Java 游戏进程或登录账号。启动器发现实例和自动下载游戏依赖仍需另测。玩家操作见[新实例准备](inf-prepare.md)、[启动前检查](inf-launch-check.md)及[更新和回滚](inf-update.md)。

## 复跑

使用已构建客户端的独立检出。`client/build/libs` 应只有本次构建的 INF JAR，`client/build/distributions` 中有同名 `.mrpack`。缓存需包含 `client/gradle.properties` 指定的原版 Fabric API。标准库测试还使用源码中的 `fabric.mod.json` 和 `inf-client.mixins.json` 两份描述文件。

```sh
python3 -I -B -m unittest discover -s client/tools -p 'test_inf*.py'
python3 -I -B client/tools/smoke_inf_prepare.py --cache "$HOME/.gradle/caches"
```

`smoke_inf_prepare.py` 输出的 `PASS` 后面可能带有 `exit 1`。这些用例主动提供错误输入，脚本同时检查拒绝原因和目录内容未发生变化。脚本本身应以 0 退出。
