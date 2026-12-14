# 制作本地试用发行包

在干净的 Git 工作树根目录执行。生成端需要 JDK 25、Python 3.9 以上和 PyYAML。先准备本工作树的 `build/world-content`（四张地图与大厅模板）和 [完整资源包](pack.md) `build/minestom/pack/craftov.zip` 及其 `.sha1`。脚本不会读取运行服、其他工作树或研发截图。

```sh
./gradlew :platform:minestom:installDist :platform:velocity:jar :platform:paper-bridge:jar
./gradlew -p client build
python3 tools/minestom/bundle_release.py
python3 tools/minestom/bundle_release.py --check
```

输出为 `build/distributions/craftov-<Git 短提交号>/`。目录中有 `Craftov-server-1.21.11-<短提交号>.zip`、INF 1.2.0 的 `.mrpack` 和独立 `.jar`、`craftov-velocity.jar`、可选的 `craftov-paper-bridge.jar` 和 `SHA256SUMS`。在发行目录里用 `shasum -a 256 -c SHA256SUMS` 或 `sha256sum -c SHA256SUMS` 核对五个下载文件。

生成器只收取 Gradle 启动脚本、运行时依赖、导出的地图和模板区域、完整资源包、许可证与试用说明。它会检查资源清单、归档路径、文件类型、客户端版本、整合包内的模组和独立 JAR 是否一致。遇到多余运行时文件、存档、连接凭据文件、链接或已有输出会停止。`--check` 只读比对当前构建产物，重新编译或更换导出内容后结果可能变化。请使用可信的原始地图、资源和构建输入，文件检查无法识别伪装在正常素材中的任意数据。

## 解压试运行

将服务端 ZIP 完整解压到新的可写目录，进入 `craftov/`，按 `本地试运行.txt` 启动。macOS 和 Linux 用 `sh local.sh`，Windows 用 `local.bat`。服务端需要 JDK 25。原版 Java 1.21.11 连接 `127.0.0.1:26142`，资源包使用回环端口 `26211`。控制台输入 `stop` 退出。保留原始 ZIP，避免把运行后产生的 `minestom-data` 再次分发。

## 回归

`python3 -B -m unittest discover -s tools/minestom -p 'test_*.py'` 检查发行与资源包脚本。多人 smoke 会写入临时账号，只在自己的全新试用实例运行。将 `SERVER_DIR` 指向已启动的解压目录，在工作树根目录执行。

```sh
(cd tools/bot && npm ci)
PORT=26142 SERVER_DIR="/path/to/unpacked/craftov" node tools/minestom/smoke.js --exported
```
