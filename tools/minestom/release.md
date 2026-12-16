# 制作本地试用发行包

在干净的 Git 工作树根目录执行。生成端需要 JDK 25、Git、POSIX shell、Python 3.9 以上、PyYAML 和 nbtlib 2.x（实测 2.0.4）。先准备本工作树的 `build/world-content`（四张地图与大厅模板）和 [完整资源包](pack.md) `build/minestom/pack/craftov.zip` 及其 `.sha1`。脚本不会读取运行服、其他工作树或研发截图。

```sh
python3 tools/minestom/bundle_release.py
python3 tools/minestom/bundle_release.py --check
```

输出为 `build/distributions/craftov-<Git 短提交号>/`。目录中有 `Craftov-server-1.21.11-<短提交号>.zip`、Craftov Enhancement 1.9.8 的单组件测试 `.mrpack` 和独立 `.jar`、`craftov-velocity.jar`、可选的 `craftov-paper-bridge.jar` 和 `SHA256SUMS`。在发行目录里用 `shasum -a 256 -c SHA256SUMS` 或 `sha256sum -c SHA256SUMS` 核对五个下载文件。

玩家使用的全服整合包由 [InfModsPack](https://github.com/Inf-Network/InfModsPack) 组装。请按[组件交付说明](../../docs/migration/inf-network.md)提供客户端生产 JAR。

## 构建与校验范围

- 生成与 `--check` 都将当前完整提交号对应的源码导出到 `build/` 下的新临时目录，关闭 Gradle 任务缓存，分别构建 Minestom 及运行库、Velocity 和 Paper 桥、INF JAR 和整合包。已有安装目录和旧 JAR 不参与打包。构建期间切换提交或产生未提交改动会中止发行。服务端 ZIP 内的 `craftov/REVISION` 记录完整提交号。
- `--check` 重新构建并逐项比对发行文件和服务端 ZIP 内容，保留原发行目录。Gradle 仍需解析依赖。工具链或依赖版本变化也可能导致字节差异，遇到差异要核对构建输入。生成器不会覆盖已有发行目录。
- 地图和资源包取自当前工作树预先导出的文件。按 `Worlds.HOME`、出生点、全部撤离点、物资箱、开关、门、敌兵、首领和相机位置，逐个验证所用区块的扇区、压缩数据、NBT 坐标、完整生成状态及非空气方块。未使用的外围区块允许为空。若大厅落点改变，请同步更新 `release_chunks.py` 中的 `HOME`。地图校验不能替代实际游玩检查。
- 另检查资源清单、归档路径、文件类型、客户端版本、整合包内的模组和独立 JAR 是否一致。遇到多余运行时文件、存档、连接凭据文件或链接会中止。请使用可信的地图、资源和构建输入，文件检查无法识别伪装在正常素材中的任意数据。

## 解压试运行

将服务端 ZIP 完整解压到新的可写目录，进入 `craftov/`，按 `本地试运行.txt` 启动。macOS 和 Linux 用 `sh local.sh`，Windows 用 `local.bat`。服务端需要 JDK 25。原版 Java 1.21.11 连接 `127.0.0.1:26142`，资源包使用回环端口 `26211`。控制台输入 `stop` 退出。保留原始 ZIP，避免把运行后产生的 `minestom-data` 再次分发。

## 回归

`python3 -B -m unittest discover -s tools/minestom -p 'test_*.py'` 检查发行与资源包脚本。多人 smoke 会写入临时账号，只在自己的全新试用实例运行。将 `SERVER_DIR` 指向已启动的解压目录，在工作树根目录执行。

```sh
(cd tools/bot && npm ci)
PORT=26142 SERVER_DIR="/path/to/unpacked/craftov" node tools/minestom/smoke.js --exported
```
