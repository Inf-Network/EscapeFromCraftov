# INF 独立实例准备（#476）

已有发行原件和 Fabric API 时，可以在 macOS 或 Linux 上用 [inf_prepare.py](../../client/tools/inf_prepare.py) 准备一个新实例。工具只用 Python 标准库及同目录的检查器、更新器。准备过程离线，不启动游戏或启动器。首次启动仍可能需要启动器联网安装游戏、资源和 Fabric Loader，请自行确认。

## 先预览，再创建

1. 在游戏目录之外准备一份可信的[本地发行](../../tools/minestom/release.md)。同一目录里应有 `SHA256SUMS`、独立 INF JAR 和同版本原版 `.mrpack`。其他发行件无需复制。另备原版整合包指定的 Fabric API JAR。当前版本为 `0.141.7+1.21.11`，更新版或重打包的同版本都会被拒绝。
2. 选择一个已有的本地父目录，在其中为新实例起名。**不要预先建立目标目录**。请使用自己的普通目录，避开现有游戏、存档、账号、同步目录和网络挂载。发行目录与新实例分开存放。
3. 在仓库根目录运行下列预览命令，将示例路径换成自己的路径。

```sh
python3 -I -B client/tools/inf_prepare.py \
  --release "/本地/发行" \
  --fabric-api "/本地/依赖/fabric-api-0.141.7+1.21.11.jar" \
  --target "/本地/新实例/INF-A"
```

预览不写文件。核对版本、目标绝对路径、五个文件的大小和 SHA-256，再在**同一条命令**末尾加上输出的 `--apply 预览码`，用实际的 16 位码代替「预览码」。工具会重新校验。目标路径、父目录身份或计划写入的内容变化后需要重新预览。若另有独立可信来源的 INF JAR SHA-256，可在两次命令中均加 `--sha256 64位摘要`。随包清单只能核对一致性，不能单独证明发布者身份。

## 选一种使用方式

- **从文件导入**。在支持 Modrinth 的启动器中选择「导入新实例」，打开新目录里的 `Craftov-INF-1.6.0-local.mrpack`。两份模组都已放在 `overrides/mods/` 下，下载列表为空。该文件仅供本地导入，请保留原版发行件用于以后核对。
- **使用实例目录**。根目录的 `instance.cfg`、`mmc-pack.json` 和 `.minecraft/mods/` 按 Prism / MultiMC 布局准备。支持选择已有实例目录的启动器可选根目录。若启动器只支持指定游戏目录，请选择 `.minecraft` 并另行指定 Minecraft `1.21.11` 和 Fabric Loader `0.20.1`。请勿将整个目录叠加到旧实例，或把 `.mrpack` 放入 `mods/`。

选择 Java 21 或更高版本。组件清单指定了 Minecraft、对应的 Intermediary 和 Fabric Loader。实例中的两个 JAR 与本地 INF、Fabric API 原件逐字节相同。工具不设置 Java 路径，不安装游戏运行库，不读取登录配置、密钥或存档，也不向启动器注册实例。

如果启动器使用 Java 21，可这样对刚创建的目录做[只读检查](inf-launch-check.md)。按实际情况替换 Java 主版本。请给 `--release` 传原版发行目录，检查器的发行校验只识别原版包布局。

```sh
python3 -I -B client/tools/inf_check.py --instance "/本地/新实例/INF-A" \
  --release "/本地/发行" --java 21
```

## 拒绝写入及恢复

- 复用 #446 的 `SHA256SUMS`、内嵌 INF 对照和无覆盖改名，以及 #467 的入口、Mixin、整合包索引和 Fabric API 依赖检查。额外核对精确的 API 版本、字节数、SHA-1、SHA-512 和重复提供 INF 的声明。工具不执行任何 JAR，不使用包内链接下载文件。
- 准备工具另行检查 Fabric API 本体和一级客户端模块的 `depends`。游戏、Java 和 Loader 沿用 #467 的检查。其他必需模组须由 INF、Fabric API 或其客户端模块按 ID 或 `provides` 别名提供。仅服务端模块不参与。支持 `*` 和单个三段版本比较，明确指定的 `+` 构建后缀须一致。缺件、别名冲突、版本不符、复杂范围或更深层依赖无法核实时，预览和创建都会中止。
- 输入必须是普通单链接文件。路径不允许符号链接、`..`，也拒绝 `.minecraft`、`mods`、`saves`、`accounts` 和 `inf-event` 路径段。请自行指定独立的本地位置，工具不会扫描磁盘辨认其他实例。
- 实际创建时，在目标同级建立私有临时目录，逐项写入、同步和回读，然后使用 macOS `renameatx_np(RENAME_EXCL)` 或 Linux `renameat2(RENAME_NOREPLACE)` 一次性发布。目标即使是空目录或悬空链接也保留原状。平台或文件系统不支持时拒绝覆盖。
- 退出码 `0` 表示预览或创建成功，`2` 表示命令参数错误，`1` 表示中止。预检失败不会建立临时目录。若已开始写入且发布前失败，工具保留整个 `.inf-prepare-` 私有目录并提示原路径。同一账号下的其他程序可能在核对文件身份后替换文件，因此工具不按路径删除任何临时项。确认相关程序已退出、目录没有被替换且每一项都属于本次操作后，才可手动清理。若有疑问，请保留现场，不要直接导入。强制终止或断电可能来不及提示。
- 退出码 `3` 表示改名结果不明或发布后的同步、回读未能确认。发布后在父目录同步期间按 Ctrl+C 也会复核目标身份并返回 `3`。保留现场，不要直接使用或重试。核对目标目录、预览中的文件摘要及上面的只读检查结果，包括单独比对本地导入包的 SHA-256。若无法确认，请另选新目录重新准备。

## 隔离复测

已有当前发行的客户端 JAR 和整合包时可跳过第一条构建命令。以下命令需要本地已有 Gradle、游戏和 Fabric 缓存。最后一条还需要当前 Python 环境已安装 `minecraft-launcher-lib`。省略 `--launcher` 可仅验证工具和成品内容。

```sh
./gradlew -p client --offline --no-daemon -Djava.awt.headless=true assemble
python3 -I -B -m unittest discover -s client/tools -p 'test_inf_*.py'
python3 -I -B client/tools/smoke_inf_check.py --cache "$HOME/.gradle/caches"
python3 -I -B client/tools/smoke_inf_prepare.py --cache "$HOME/.gradle/caches" --launcher
```

2026-12-15 在 macOS 上复测 #479 审查修复。沿用 JDK 25 已构建的本地工件，无需重建。Python 3.9.6 和 3.14.7 分别通过 80 项单测，含 [23 项准备工具用例](../../client/tools/test_inf_prepare.py)。初版验证中 #467 的 12 个临时实例场景在两版 Python 下均通过。

- 合成副本中替换已写入的 `instance.cfg` 后触发异常，换入文件的内容和 inode 均保留。发布前八个同步位置分别失败时都保留私有临时目录，目标未创建。
- 对重新计算过摘要的合成发行件，API 本体或内嵌模块缺少必需模组，预览和创建均返回 `1`。只在服务端提供、版本不符和不明确的要求也被拒绝。客户端模块之间的前向引用、别名和 INF 依赖通过。
- 在一次性进程中于发布后的父目录同步处触发 `SIGINT`，返回 `3`，目标通过只读检查，重复创建被拒绝。

[真实工件回归](../../client/tools/smoke_inf_prepare.py) 在 `client/build/` 下用本树构建的 INF 1.5.0 JAR、原版 `.mrpack` 和本地缓存的 Fabric API 创建一次性副本，为这两份 INF 文件生成测试清单。两版 Python 均完成预览、拒绝错误码与截断 API、创建、拒绝覆盖、组件识别、Java 17 拒绝和原件不变检查。

Python 3.14.7 另用本地缓存的 `minecraft-launcher-lib 8.0` 实际导入新包副本。禁用联网和运行库安装后，导入器解析到 `fabric-loader-0.20.1-1.21.11`，只写出两份与原件相同的 JAR，导入目录再经 #467 核对通过。未实测 Linux、图形启动器对目录的发现、游戏启动、登录或连接服务器。

## 从导入包启动游戏（#481）

2026 年 12 月 15 日，在 `9e063bb2f` 的独立测试环境中，INF 1.5.0 的本地导入包通过了两次全新导入和实机启动。第一次注册后与原版 26.4 组队进入试验场，断开后重新导入到另一个空目录再登录。两名玩家均回到原局和原来的小队。INF 重新收到对局阶段，画面恢复队友距离、生命、体力和撤离方向。主动放弃后每人一份战报。[测试输入和结果](evidence/inf-import-481.txt)记录实际载入的文件摘要。

本地导入使用 `minecraft-launcher-lib 8.0`，游戏和 Fabric Loader 使用本机缓存。客户端由测试脚本启动，未验证图形启动器的账号管理、自动发现和资源下载。登录使用隔离认证代理和临时离线账号，普通服不要求比赛登记。

按[混合客户端联测](auth-play.md)准备本树的依赖、游戏、资源包和导出地图。将新实例中的 `Craftov-INF-1.6.0-local.mrpack` 复制到工作树 `build/clients/fabric/`，与对应 Fabric API 放在一起。使用已安装 `minecraft-launcher-lib 8.0` 的 Python 解释器。

```sh
./gradlew --offline -Djava.awt.headless=true -p client build
./gradlew --offline -Djava.awt.headless=true :platform:velocity:jar :platform:minestom:installDist
export SHOTS_PYTHON="$(command -v python3)"
node --test tools/minestom/proxy/social-harness-test.js
node tools/minestom/proxy/social.js --inf-import-play
```

每次启动前，脚本按当前构建的模组和 API 原件重新计算导入包，逐字节核对后再交给启动器库。导入期间禁用下载，核对游戏版本、加载器版本和两份模组文件。测试用截图桥在导入完成后加入临时目录。导入失败时直接终止。`--inf-play` 仍支持直接加载构建产物。

## Linux 离线复测（#529）

[Linux x86_64 测试记录](inf-linux.md)包含 80 项工具测试以及一轮使用真实 INF 1.5.1 发行件的实例准备和检查。此次未启动图形客户端。
