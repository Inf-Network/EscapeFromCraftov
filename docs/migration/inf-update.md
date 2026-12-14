# INF 客户端离线安装、升级与回滚（#446）

[inf_update.py](../../client/tools/inf_update.py) 适用于已有 `mods` 目录的 Minecraft Java 1.21.11 Fabric 实例。使用 macOS 或 Linux、Python 3.9 及以上版本的标准库。工具不联网、不启动游戏、不安装 Java、加载器或其他模组。

## 校验和预览

先退出游戏和启动器。准备[本地发行目录](../../tools/minestom/release.md)，至少保留同一次发行的 `SHA256SUMS` 和独立的 `inf-client-1.21.11-<版本>.jar`。如有同名 `.mrpack`，一并放在目录中。无需解压服务端 ZIP。

在仓库根目录运行。把示例中的两个路径换成实际目录。`instance` 指向直接包含 `mods` 的游戏目录。工具只使用显式传入的路径，不搜索启动器或默认实例。

```sh
release='/本地发行目录路径'
instance='/已有的Fabric游戏目录路径'
python3 -I -B client/tools/inf_update.py verify --release "$release"
python3 -I -B client/tools/inf_update.py install --release "$release" --instance "$instance"
```

`verify` 不需要实例。`install` 默认只预览，输出目标路径、当前及目标版本、摘要、依赖和计划保留的备份。确认无误后执行同一条命令并加 `--apply`。每次运行都会重新读取并校验输入。

```sh
python3 -I -B client/tools/inf_update.py install --release "$release" --instance "$instance" --apply
```

`verify` 和 `install` 均可加 `--sha256` 并给出从可信渠道另行取得的 64 位十六进制 JAR 摘要。`SHA256SUMS` 能检查文件与清单的一致性，同时被替换的清单和文件仍可能通过。请只使用可信来源的发行文件。

- 清单采用发行工具生成的格式，每行是 SHA-256、两个空格和文件名。拒绝重复条目、路径、缺失摘要和多份 INF 候选。只核对客户端文件的字节，不打开清单中的服务端及其他发行件。
- 校验 JAR 的 ZIP 结构、CRC、`fabric.mod.json`、模组 ID `inf_client`、三段数字版本、Minecraft 版本、依赖声明和客户端入口类。若有 `.mrpack`，核对其摘要、游戏和加载器版本及内嵌 JAR 的逐字节一致性。不会解压到实例或访问整合包下载地址。
- 检查 `mods` 顶层非隐藏 `.jar` 的 Fabric 元数据以识别改名的 INF。同一实例出现多份 INF、其他模组声明提供 `inf_client`、无法安全识别的损坏 JAR 或目标名称冲突时停止。请先手动确认要保留的文件。工具不会自动禁用其他模组。隐藏文件、`.jar.disabled`、子目录和嵌套模组不纳入重复检测。
- 当前发行基准为 Java 21、Fabric Loader 0.20.1、Fabric API 0.141.7+1.21.11。工具显示 JAR 要求，未找到唯一且与基准相同版本的 Fabric API 时会提示。启动器、实际游戏版本和依赖兼容性仍需自行核对，工具不读取启动器配置。

## 升级和回滚

首次安装使用 `mods/inf-client.jar`。已有一份有效 INF 时保留原文件名，按内部版本比较，因此文件名中旧的版本文字可能保留。相同字节重复执行不写入。同版本不同内容或尝试直接降级时停止。备份保留在同一 `mods` 目录，使用隐藏的 `.inf-update-…-<旧版摘要>.bak`，不会作为第二个活动模组加载。

回滚无需原发行目录。先预览，再执行。

```sh
python3 -I -B client/tools/inf_update.py rollback --instance "$instance"
python3 -I -B client/tools/inf_update.py rollback --instance "$instance" --apply
```

只接受与当前 INF 文件名、当前 JAR 摘要匹配的备份，再核对旧版摘要、元数据和版本顺序。若同一目标存在多份匹配备份，在命令中加 `--backup <旧版摘要>` 选择。可沿连续升级记录逐级回滚。备份不会自动清理。首次安装没有旧版可恢复，回滚命令不会删除当前模组。

## 保护边界和失败处理

- 仅读取发行件和上述模组文件。实例内只写 INF 文件、专用备份和短期暂存文件。不会遍历 `inf-event`、配置、存档等目录，不需要登记密钥或账号。已有比赛登记继续保留在该实例中。
- 路径逐级打开，拒绝 `..`、符号链接以及有多个硬链接的输入文件。请使用本地真实目录，文件系统需支持目录锁、硬链接、原子替换和目录同步。INF JAR 和整合包分别限制为 32 MiB，解压总量各不超过 64 MiB。清单和单份元数据各不超过 1 MiB。
- 写入时持有 `mods` 目录的协作锁。暂存文件使用独占创建、权限 `0600`、写盘与回读检查。首次发布和备份不能覆盖已有文件。升级在备份落盘后复查原文件、备份和暂存内容，再用同目录原子替换。回滚也复核后替换。请勿同时用其他工具或同步程序修改这个目录。
- 替换前失败时原版仍在，可能已留下一份校验过的备份。替换后若目录同步或回读报错，应先重新预览检查实际内容。异常断电可能留下隐藏暂存文件或额外硬链接，工具遇到可疑文件会停止，先检查文件和摘要，保留原件。该工具不保证对抗其他不遵守锁的并发写入者。
- 返回码 0 表示校验、预览或操作成功，1 表示文件或校验错误，2 表示命令参数错误。

## 合成验收

2026-12-15，在 `88b284e48` 基线上用 macOS 自带 Python 3.9.6 和本地 Python 3.14.7 分别运行以下测试，各 19 项通过。

```sh
python3 -B -m unittest discover -s client/tools -p 'test_inf_update.py' -v
```

[回归测试](../../client/tools/test_inf_update.py) 在 `client/tools` 下创建临时目录，按项目的 Fabric 描述文件合成测试 JAR、整合包和清单，不执行其中的类。覆盖预览零写入、首次安装和重复执行、改名升级、两级离线回滚、多个备份的选择、摘要及入口错误、冲突模组、链接、并发占用、目标在操作中变化、替换失败后重试。逐项核对其他模组、设置、模拟设备密钥和存档的内容、文件标识和修改时间。另检查工具没有打开用户文件和清单中的无关发行件。

未读取真实实例，未运行 Fabric 客户端，未使用正式发行件做启动测试。Windows 和其他文件系统未验证。
