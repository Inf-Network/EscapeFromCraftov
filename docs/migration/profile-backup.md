# Minestom 档案备份和独立恢复演练（#344）

服务器在当前数据根目录的 `minestom-data/backups/` 保存 ZIP。普通服的数据根目录是进程工作目录，赛事服使用 `competition/`。两者各自加锁、备份、轮转。这里仅处理 Minestom 已落盘的玩家档案和市场。Paper 输入迁移由 #342 负责。地图、资源包、配置、回放及代理文件需另行保管。

## 周期与保留

主机启动成功后才开启备份。默认值取自包内 `/content/config.yml` 的 `backup` 段，可用环境变量覆盖。

| 配置键 | 主机环境变量 | 默认值 | 含义 |
| --- | --- | --- | --- |
| `enabled` | `CRAFTOV_BACKUP_ENABLED` | `true` | 同时控制每日与关服备份，可设为 `false` |
| `first-delay-minutes` | `CRAFTOV_BACKUP_FIRST_DELAY_MINUTES` | `10` | 启动到首次检查的分钟数，`0` 表示立即检查，以后每隔十分钟检查 |
| `interval-hours` | `CRAFTOV_BACKUP_INTERVAL_HOURS` | `24` | 距最新每日备份至少经过的小时数，最小为 `1` |
| `keep-daily` | `CRAFTOV_BACKUP_KEEP_DAILY` | `7` | 每日备份保留份数 |
| `keep-shutdown` | `CRAFTOV_BACKUP_KEEP_SHUTDOWN` | `5` | 正常关服备份保留份数 |

缺少某类保留键时，单独回落到旧的 `backup.keep`，再回落到该类默认值。某类保留数设为 `0` 时停止生成这一类，保留已有文件。负数、非整数或拼错的开关会在获取档案锁前报错。

文件名采用 UTC 毫秒时间戳 `craftov-yyyyMMdd-HHmmss-SSS-auto.zip` 和 `craftov-yyyyMMdd-HHmmss-SSS-shutdown.zip`。每日间隔按文件名中不晚于当前时间的最新一份每日备份计算。复制文件改变修改时间、连续重启或关服备份都不会重置周期。时钟回拨后，未来时间戳的包仍参与空快照保护，新备份按当前时间命名，同毫秒重名时逐毫秒顺延。只有新备份完成校验、原子改名并同步目录后才轮转同类超额文件，优先淘汰比新备份时间更晚的异常包，再删除最早的历史包。手动改名的其他格式文件不参加轮转。

## 一致性与失败处理

- 定时工作线程向 `ProfileStore` 的单写队列排入一次快照。先前排队的保存、玩家间交易、理赔、悬赏和护航结算都先完成。市场日志安装到一半时无法插入快照。快照只覆盖这个时点已提交的数据，尚未调用 `save` 的内存变化不在其中。
- 写入一直通过 `ProfileFiles.replace` 原子替换文件。快照在写入队列内为当时的文件建立硬链接，后续更新用新文件替换旧版本。压缩、回读校验和轮转在独立线程执行，游戏 tick 无需等待。固定版本的时间随档案数增长，在不支持硬链接的文件系统上回落到复制，会增加后续写入的等待时间。不要在运行中原地修改这些 JSON。
- 正常关服沿用 `Accounts` 的顺序，先等待在途市场结算，处理未结束对局作废和退款，再停定时器、排空写入、等已开始的备份完成。在目录锁释放前生成最终快照。强制中断不会生成关服备份，原有交易日志仍由下次 `ProfileStore.open` 重放。下次备份检查清理本模块留下的 `.snapshot-<UUID>` 和 `.writing-<UUID>.tmp`。
- ZIP 内含 `players/<UUID>.json`、已有的 `market.json` 和版本为 `craftov-minestom-v1` 的 `SHA256SUMS`。从未创建市场的服务器允许省略市场文件。保留 JSON 原始字节及未知字段。目录锁、临时写入和 Finder 元数据不入包。
- 发布前分别检查玩家档案和市场文件是否消失，检查范围覆盖每日和关服两类保留中的历史包。若任一历史包有玩家而本次没有玩家，或曾有 `market.json` 而本次缺失该文件，拒绝发布和轮转。即使另一类数据仍在、最近的历史包也有缺失或保留数仅为 1，该保护仍生效。日志会指出历史包路径，先检查数据目录、挂载和缺失的文件。
- 首次使用的空服和从未创建过市场的服务器可以正常备份。最后一笔挂单成交或撤销后，合法的 `market.json` 仍有正数版本和空挂单表，可照常备份和轮转。
- 存在未解决的保存错误、`market.pending`、`.unsaved`、链接的档案或异常文件时拒绝生成替代备份。压缩或校验失败会记录错误，保留已有历史。先核对保存错误及事务重放结果，切勿为通过检查直接删除未决日志。
- 发布和演练使用相同校验，检查允许的路径、重复条目、长度、CRC、逐文件 SHA-256、严格 JSON、UUID、市场版本和挂单卖家。每个玩家 JSON 和转换后的 `market.json` 均按未压缩字节数计，单文件最多 128 MiB（134,217,728 字节）。在固定文件版本前检查一次，校验 ZIP 与恢复时复用相同上限。超出 1 字节也会拒绝。清单可发现损坏及漏项，无法证明来源。ZIP 含完整档案且未加密，应限制访问并另存到独立介质。

## 离线恢复演练

从构建目录执行下列命令。`ARCHIVE` 指向本模块生成的测试 ZIP，`DRILL_ROOT` 指向一个尚不存在的新目录。父目录应已存在。工具不启动网络服务，也不需要任何账号或线上目录。

```sh
./gradlew :platform:minestom:installDist
java -Djava.awt.headless=true -cp 'platform/minestom/build/install/craftov/lib/*' \
  net.infnetwork.snowball.craftov.storage.RestoreDrill "$ARCHIVE" "$DRILL_ROOT"
```

成功时输出玩家数、市场版本、挂单数和演练目录。恢复结果为 `$DRILL_ROOT/minestom-data/`。目标已存在（包括空目录）、位于 `minestom-data` 内或经目录链接指向其内部时会拒绝。先在新目录内暂存，检查整包通过后才发布。失败时进程返回非零，不覆盖已有目录。演练还原原始快照，保留当时的局内标记。使用独立副本启动服务器后，原有登录恢复流程会处理尚未结算的行动。

## 可重复回归

```sh
./gradlew :core:test :storage:test :platform:minestom:test :platform:minestom:installDist
(cd tools/bot && npm ci)
node tools/minestom/profile-backup-test.js
```

脚本需要 `build/world-content/maps/proving.yml`。每次在 `build/` 新建临时根目录，仅连接自己启动并确认就绪的 `127.0.0.1:26282`。用两个随机假人生成档案，停服后写入合成库存。验证禁用、每日快照、局内卖家到账、未成交挂单、关服作废和补偿。再从关服 ZIP 恢复，逐字节核对两份档案与市场文件，单独启动副本成交剩余挂单，检查重复购买被拒绝、源目录未改变。重启源测试服检查每日间隔和分开轮转。两类保留数都设为 1，停服后先单独移走 `market.json`，验证每日和关服备份均报警、旧包逐字节不变且可恢复剩余挂单。再移走玩家档案重测空目录保护，关闭子进程并清理临时目录。

`ProfileSnapshotTest`、`ProfileBackupsTest`、`RestoreDrillTest` 和 `BackupConfigTest` 还覆盖事务逐步中断及重放、自动备份与关服重叠、写失败、损坏归档、路径隔离、旧配置和未知字段。
