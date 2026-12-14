# INF 启动前只读检查（#467）

[inf_check.py](../../client/tools/inf_check.py) 帮你检查指定的 Minecraft Java 1.21.11 Fabric 实例，也可以单独检查本地 INF JAR、Modrinth 整合包或发行目录。需要 macOS 或 Linux 和 Python 3.9 以上版本，只用标准库。检查器没有写入选项，不会启动 Java、联网下载或修复文件。

## 检查一个实例

在仓库根目录执行。将示例路径换成包含 `mods` 的游戏目录。参数中的版本请按启动器内该实例的设置填写。可先只传 `--instance`，工具会列出还需要确认的项目。

```sh
python3 -I -B client/tools/inf_check.py --instance "/实例目录"
```

选择适合启动器的方式补充信息。

- **Prism Launcher 或 MultiMC** 可直接指定有 `mmc-pack.json` 的实例根目录。工具从组件清单读取 Minecraft 和 Fabric Loader 版本，在根目录、`.minecraft` 和 `minecraft` 中查找唯一的 `mods` 目录。若同时有多份，请直接指定对应游戏目录。
- **使用 `versions` 的实例** 可用 `--version-id` 指定当前启动版本的目录名。工具只读取该游戏目录中的 `versions/<编号>/<编号>.json`，检查继承的游戏版本、Fabric 库和客户端入口。不会从其他版本中猜测当前选择。运行库按完整坐标和启动器规则核对，忽略 `sources`、`javadoc` 和明确禁用的库。仅有这些文件时，报告缺少可用的 Fabric Loader。规则按顺序应用，最后一条匹配规则生效。按本机系统名称判断平台条件，若未知分类、架构、系统版本或启动器特性仍会影响结果，返回待确认。
- **其他布局** 可用 `--minecraft` 和 `--loader` 指定启动器选中的版本。若手填值与读到的版本不同，工具会提示冲突。`--java` 填启动器实际选择的 Java 主版本，系统终端的默认 Java 可能不同。

```sh
python3 -I -B client/tools/inf_check.py --instance "/Prism实例根目录" --java 21
python3 -I -B client/tools/inf_check.py --instance "/游戏目录" \
  --version-id fabric-loader-0.20.1-1.21.11 --java 21
python3 -I -B client/tools/inf_check.py --instance "/游戏目录" \
  --minecraft 1.21.11 --loader 0.20.1 --java 21
```

## 对照发行文件

`--release`、`--jar`、`--mrpack` 三选一。以下示例只检查发行件。把同一选项加到上面的实例检查命令中，还会核对已安装 INF 和发行件的 SHA-256，包括同版本但内容不同的情况。整合包提供的依赖版本不会当作实例的已安装版本。

```sh
python3 -I -B client/tools/inf_check.py --release "/本地发行目录"
python3 -I -B client/tools/inf_check.py --jar "/本地发行目录/inf-client-1.21.11-1.5.0.jar"
python3 -I -B client/tools/inf_check.py --mrpack "/本地发行目录/inf-client-1.21.11-1.5.0.mrpack"
```

- 发行目录复用[离线更新器](inf-update.md)对 `SHA256SUMS`、文件名、压缩包、Fabric 描述、客户端入口和内嵌 JAR 的校验。清单声明了整合包就必须同时提供。清单只列 INF JAR 时可以只提供该 JAR。
- 单文件检查不读取同目录的清单。三种输入都可以加 `--sha256` 指定独立可信来源的 64 位 INF **JAR** 摘要，选择 `.mrpack` 时指其中的 JAR。结构检查和随包清单无法独立证明来源可信。
- 检查 INF 的 `GameRendererMixin` 声明及对应类。自 1.1.0 起同时要求 `ConnectionMixin`。整合包的 `formatVersion` 必须是整数 `1`，每个下载地址都须包含 HTTPS 主机和非空文件路径。工具仅解析地址格式，不查询域名或访问链接。整合包另查 `modrinth.index.json` 中的客户端依赖声明、版本、大小和摘要格式。若实例中的 Fabric API 版本与整合包指定版本完全相同，再核对实际文件大小、SHA-1 与 SHA-512。较新的同游戏版本按依赖要求检查，不套用旧版文件摘要。

## 怎样处理结果

| 输出或退出码 | 含义和建议 |
| --- | --- |
| 0 | 本次所选的静态检查通过。只传发行件时未检查实例。 |
| 1 · 需处理 | 发现缺件、冲突、损坏或不安全路径。先按逐项提示核对，再重新检查。 |
| 2 | 参数有误，运行 `python3 -I -B client/tools/inf_check.py --help` 查看用法。 |
| 3 · 待确认 | 已知项目未发现阻断，但有版本或入口无法确认。按提示补充启动器设置，或手动核对不支持的版本表达式。 |

当前 INF 1.5.0 需要 Minecraft 1.21.11、Java 21 及以上、Fabric Loader 0.20.1 及以上和适配该游戏的 Fabric API 0.141.7+1.21.11 或更新版。检查器会核对 Fabric API 本体及其第一层客户端适用模块声明的游戏、Java 和 Fabric Loader 版本要求。支持单个数字版本比较、当前发行使用的 Minecraft 版本区间及常见预发布下限。复杂表达式、未识别的模块环境和更深层嵌套会提示待确认。明确仅供服务端使用的模块不参与客户端依赖判断。检查器不判断第三方模组之间的完整兼容性。

- 重复安装时，核对提示中的文件名和来源。改名的 INF 仍按模组 ID 识别。其他模组（包括 Fabric API）通过 `provides` 声明提供 `inf_client` 也会提示冲突。先备份再手动处理，不要靠改 JAR 名称解决重复。放在 `mods` 里的 `.mrpack` 应由启动器导入，已有实例请使用独立模组。
- 如果出现未确认的 `.swap`，请按[更新中断恢复说明](inf-update.md)核对原件。检查器不会读取或清理交换文件。
- 只检查指定目录内的顶层非隐藏 `.jar` 和上述版本描述。跳过停用文件，不递归搜索其他实例、启动器账号、设备密钥、设置、日志或存档。拒绝路径中的符号链接、`..` 和有多个硬链接的输入文件。没有读取通用启动器账号配置来识别当前 Java，也不会执行任何 JAR。

## 离线复测

```sh
python3 -I -B -m unittest discover -s client/tools -p 'test_inf_*.py' -v
./gradlew -p client --offline --no-daemon -Djava.awt.headless=true assemble
python3 -I -B client/tools/smoke_inf_check.py --cache "$HOME/.gradle/caches"
```

最后两条供开发时复测，需本地已缓存 Gradle、游戏和 Fabric 依赖。[临时实例脚本](../../client/tools/smoke_inf_check.py) 在 `client/build/` 下新建测试目录，复制真实游戏 JAR、版本文件、加载器和 Fabric API，从本树 `.mrpack` 读取内嵌 INF，生成最小 Fabric 版本描述和两件客户端文件的测试清单。脚本为每个场景启动独立检查进程，比较检查前后文件摘要、标识、权限和修改时间，最后清理测试目录。

2026-12-15，基线 `84c12f9fc`，macOS、JDK 25，Python 3.9.6 和 3.14.7 在 #469 审查修复后各通过 57 项测试（[检查器](../../client/tools/test_inf_check.py) 25 项、更新器 32 项）和 12 个临时实例场景。实际工件为 Minecraft 1.21.11、Fabric Loader 0.20.1、Fabric API 0.141.7+1.21.11、本树构建的 INF 1.5.0。临时实例的发行目录、JAR、整合包和 Fabric API 的 43 个内嵌模块核对均通过。在临时版本描述中，只有源码分类的 Loader 和被规则禁用的 Loader 均返回 1，无法判定的特性规则返回 3。原版版本描述、错误游戏版本、旧依赖、重复安装和损坏 JAR 被拒绝，缺少版本证据时返回 3。所有检查前后文件一致。

上述验证未启动图形客户端，未测试登录、服务器连接或游戏运行期兼容性。未读取玩家实例，Linux 未实机复测。
