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

- **从文件导入**。在支持 Modrinth 的启动器中选择「导入新实例」，打开新目录里的 `Craftov-INF-1.5.0-local.mrpack`。两份模组都已放在 `overrides/mods/` 下，下载列表为空。该文件仅供本地导入，请保留原版发行件用于以后核对。
- **使用实例目录**。根目录的 `instance.cfg`、`mmc-pack.json` 和 `.minecraft/mods/` 按 Prism / MultiMC 布局准备。支持选择已有实例目录的启动器可选根目录。若启动器只支持指定游戏目录，请选择 `.minecraft` 并另行指定 Minecraft `1.21.11` 和 Fabric Loader `0.20.1`。请勿将整个目录叠加到旧实例，或把 `.mrpack` 放入 `mods/`。

选择 Java 21 或更高版本。组件清单指定了 Minecraft、对应的 Intermediary 和 Fabric Loader。实例中的两个 JAR 与本地 INF、Fabric API 原件逐字节相同。工具不设置 Java 路径，不安装游戏运行库，不读取登录配置、密钥或存档，也不向启动器注册实例。

如果启动器使用 Java 21，可这样对刚创建的目录做[只读检查](inf-launch-check.md)。按实际情况替换 Java 主版本。请给 `--release` 传原版发行目录，检查器的发行校验只识别原版包布局。

```sh
python3 -I -B client/tools/inf_check.py --instance "/本地/新实例/INF-A" \
  --release "/本地/发行" --java 21
```

## 拒绝写入及恢复

- 复用 #446 的 `SHA256SUMS`、内嵌 INF 对照和无覆盖改名，以及 #467 的入口、Mixin、整合包索引和 Fabric API 依赖检查。额外核对精确的 API 版本、字节数、SHA-1、SHA-512 和重复提供 INF 的声明。检查器无法确认的依赖也会阻止创建。工具不执行任何 JAR，不使用包内链接下载文件。
- 输入必须是普通单链接文件。路径不允许符号链接、`..`，也拒绝 `.minecraft`、`mods`、`saves`、`accounts` 和 `inf-event` 路径段。请自行指定独立的本地位置，工具不会扫描磁盘辨认其他实例。
- 实际创建时，在目标同级建立私有临时目录，逐项写入、同步和回读，然后使用 macOS `renameatx_np(RENAME_EXCL)` 或 Linux `renameat2(RENAME_NOREPLACE)` 一次性发布。目标即使是空目录或悬空链接也保留原状。平台或文件系统不支持时拒绝覆盖。
- 退出码 `0` 表示预览或创建成功，`2` 表示命令参数错误，`1` 表示中止。预检失败不会建立临时目录。若已开始写入且发布前失败，工具保留整个 `.inf-prepare-` 私有目录并提示原路径。同一账号下的其他程序可能在核对文件身份后替换文件，因此工具不按路径删除任何临时项。确认相关程序已退出、目录没有被替换且每一项都属于本次操作后，才可手动清理。若有疑问，请保留现场，不要直接导入。强制终止或断电可能来不及提示。
- 退出码 `3` 表示改名结果不明或发布后的同步、回读未能确认。发布后在父目录同步期间按 Ctrl+C 也会复核目标身份并返回 `3`。保留现场，不要直接使用或重试。核对目标目录、预览中的文件摘要及上面的只读检查结果，包括单独比对本地导入包的 SHA-256。若无法确认，请另选新目录重新准备。

## 隔离复测

以下命令需要本地已有 Gradle、游戏和 Fabric 缓存。最后一条还需要当前 Python 环境已安装 `minecraft-launcher-lib`。省略 `--launcher` 可仅验证工具和成品内容。

```sh
./gradlew -p client --offline --no-daemon -Djava.awt.headless=true assemble
python3 -I -B -m unittest discover -s client/tools -p 'test_inf_*.py'
python3 -I -B client/tools/smoke_inf_check.py --cache "$HOME/.gradle/caches"
python3 -I -B client/tools/smoke_inf_prepare.py --cache "$HOME/.gradle/caches" --launcher
```

2026-12-15 在 macOS、JDK 25、本树基线 `ebea049fb` 上验证。Python 3.9.6 和 3.14.7 分别通过 74 项单测，包括 [17 项准备工具用例](../../client/tools/test_inf_prepare.py)，覆盖预览失效、摘要与版本不符、父目录替换、目标抢占、发布前各同步点失败和发布后中断。#467 的 12 个临时实例场景在两版 Python 下也均通过。

[真实工件回归](../../client/tools/smoke_inf_prepare.py) 在 `client/build/` 下用本树构建的 INF 1.5.0 JAR、原版 `.mrpack` 和本地缓存的 Fabric API 创建一次性副本，为这两份 INF 文件生成测试清单。两版 Python 均完成预览、拒绝错误码与截断 API、创建、拒绝覆盖、组件识别、Java 17 拒绝和原件不变检查。

Python 3.14.7 另用本地缓存的 `minecraft-launcher-lib 8.0` 实际导入新包副本。禁用联网和运行库安装后，导入器解析到 `fabric-loader-0.20.1-1.21.11`，只写出两份与原件相同的 JAR，导入目录再经 #467 核对通过。未实测 Linux、图形启动器对目录的发现、游戏启动、登录或连接服务器。
