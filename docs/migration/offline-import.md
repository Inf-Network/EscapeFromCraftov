# Paper 离线副本导入 Minestom（#342）

入口是 `tools/minestom/offline-import/import_paper.py`。它把同一时点的玩家目录与交易行文件一起转换，只有全部通过校验才会发布。工具不启动服务、不连接网络、不修改原件。备份和恢复由 #344 单独处理。

## 用构造数据演练

在当前工作树根目录执行。需要 Python 3.9+、JDK 25（`java` 和 `javac`）及已缓存的构建依赖。工具按本工作树的 `installDist` 发行库临时编译校验器，切换版本或物品表后先重新构建。

```bash
./gradlew --offline :platform:minestom:installDist
mkdir -p build
case_dir=$(mktemp -d "$PWD/build/offline-example-XXXXXXXX")
mkdir -p "$case_dir/paper/players"
cat > "$case_dir/paper/players/aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa.json" <<'JSON'
{"uuid":"aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa","name":"ImportExample","money":50000,"receivedStarter":true,"stash":[{"id":"gold_bar","amount":1}]}
JSON
printf '%s\n' '{"version":1,"listings":[]}' > "$case_dir/paper/market.json"
```

三个路径必须显式给出。`--market` 只接受正式文件名 `market.json`，即使临时文件能解析也不能用作输入。`--target` 指向**尚不存在的运行根目录**，其父目录要已存在且可写。不要预建目标，也不要把目标设为玩家目录的子目录。以下命令默认只预检，显式写 `--check` 效果相同。

```bash
tool=tools/minestom/offline-import/import_paper.py
inputs=(--players "$case_dir/paper/players" --market "$case_dir/paper/market.json")
python3 -B "$tool" "${inputs[@]}" --target "$case_dir/run" --check > "$case_dir/check.json"
cat "$case_dir/check.json"
```

核对退出码为 0、`published` 为 `false`、玩家和物品各 1 份、挂单 0 条。预检不会创建 `run`。建议发布时用此次 `sourceSha256` 固定输入，防止两次命令之间换错副本。发布会重新校验全部数据。

```bash
expected=$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["sourceSha256"])' "$case_dir/check.json")
python3 -B "$tool" "${inputs[@]}" --target "$case_dir/run" --publish --expect-sha256 "$expected"
```

成功时标准输出的 `published` 为 `true`，`outputSha256` 应与预检一致。再次演练可把目标换成 `"$case_dir/run-2"`。已存在的目标即使为空也会被拒绝。新目录仅所有者可访问，作为 Minestom 的工作目录使用，启动前的结构如下。

```text
run/
  import-report.json
  minestom-data/
    players/<uuid>.json
    market.json
```

报告给出格式、玩家数、有效物品记录数（含嵌套和挂单，按记录计，非堆叠总个数）、带 UID 的有效记录数、挂单数、已过期数和两份 SHA-256。过期数按每次检查时刻统计。摘要按文件名排序，先玩家后交易行，逐个拼接规范相对路径 `players/<uuid>.json` 或 `market.json`、一个零字节和文件内容 SHA-256 的 32 个原始字节，再整体做 SHA-256。输出摘要不含报告本身，只描述首次启动前的数据。

## 校验与边界

- 仅使用已停止写入的、完整且独立的离线测试副本。保留所有原件并限制访问，档案保留原有字段，包括可能存在的登录地址。不对服务目录、真人档案、远程数据执行。工具无法从 JSON 判断两个输入是否真的来自同一个时点，也无法找回复制前已遗漏的档案。
- 玩家目录非空，只接受小写规范 UUID 命名的 `.json` 普通文件，每份至多 32 MiB。Paper 交易行输入至多 256 MiB。转换后的 `market.json` 按实际文件大小（含末尾换行）限制为 128 MiB，与 #344 备份校验一致。超过上限时预检和发布都会失败。路径禁用 `..` 和符号链接，输入文件拒绝硬链接。玩家目录内的额外文件、未提交日志、损坏副本，以及交易行旁的 `market.pending`、同名 `.unsaved`、`.tmp` 与随机后缀临时文件会阻止发布。不要删除异常记录来绕过校验。
- 本基线的 Paper `Profile` 没有格式版本号。报告记为 `paperProfileFormat=unversioned`，拒绝显式版本标记。用 `ProfileJson` 和共享模型核验文件名与内部 UUID 一致、必需的名字和余额、已知字段类型、数值范围及可回读性。拒绝重复 JSON 键、非法编码、缺失或异常资产、活动局、未结清托管、未关账理赔和运气记录。每笔理赔都须显式提供非负整数 `readyAt`（毫秒时间戳）。工具不触发作废、赔付、发新手物资或其他登录逻辑。
- 藏身处生产记录须有有效设施、该设施的配方、已知产物和正整数 `endsAt`（毫秒时间戳）。生产中和待领取的记录均原样保留，导入不扣费、不发放产物。
- 逐份保留玩家档案原字节。按 `LootCatalog` 检查仓库、配装、安全箱、两种邮箱、理赔、预设、收藏与容器内容，拒绝未知物品、超量堆叠、试用和残留局内标记。安全箱内的容器若装有物资，导入后无法取出，预检会拒绝该档案。仓库里的合法带货容器仍可迁移。有效 UID 在全体玩家及挂单间去重。已领取邮件保留附件历史，不重复计为资产。无 UID 的同类堆叠无法仅凭内容推断归属。
- Paper `MarketService.Data` 只接受数值 `version=1` 和挂单数组。更旧的价格体系不自动升级。校验小写十六进制挂单编号唯一、卖家 UUID 存在、价格、时间、可交易性和价格上限。按原编号索引挂单，输出 `MarketBook` 的 `revision=1`，保留参考价、成交史、虚拟收购日与额度、未知扩展。过期单留给独立服正常处理，转换阶段不退货和发款。自定义物品或与发行库不兼容的数据需要先确认版本。

## 发布和失败处理

预检只在工作树 `build/` 中使用临时空间。发布在目标同一父目录内创建私有临时目录，完成转换、回读和文件及目录同步后，重新核对输入清单、文件身份和摘要。请保持副本静止并留出两份数据及编译临时空间。

目录发布依赖 macOS `renamex_np(RENAME_EXCL)` 或 Linux `renameat2(RENAME_NOREPLACE)`。不支持独占原子改名时拒绝发布。预检只探测工作树所在文件系统，发布在目标所在文件系统再探测。若其他任务抢先创建目标，保留先到者，当前任务报错退出。

- 发布前失败会返回非零状态，常规异常自动清理本次临时目录。强制中断可能留下 `.craftov-import-*`，不要把它用作运行目录。先核对目标是否已完整发布，再换全新路径复跑。
- 若报“目标已发布，但父目录同步失败”，改名已完成，断电持久性尚未确认。工具保留整份目标，不回滚、不覆盖。先保留现场，核对报告和预检摘要，确认磁盘状况后再决定是否在新目录重做。

## 隔离回归记录

2026-12-14，在 `ae16972b0` 基线上使用构造数据验证。命令均从工作树根目录运行。

```bash
python3 -B tools/minestom/offline-import/test_import.py -v
./gradlew --offline :storage:test --rerun :platform:minestom:test --rerun --tests '*.MarketRulesTest' --tests '*.MarketAccountsTest'
npm ci --offline --ignore-scripts --no-audit --no-fund --prefix tools/bot
node tools/minestom/offline-import/import-test.js
```

- Python 离线回归扩充至 19 组，全部通过。新增交易行文件名、安全箱带货容器、理赔期限、失效和有效生产记录、转换后字节上限检查。另用合成扩展字段验证了实际边界，转换后 134,217,728 字节可发布，134,217,729 字节被拒绝且未创建目标。两次源文件摘要均未变。
- JUnit 的存储模块 77 项、交易行规则及账号 13 项全部通过，无跳过。
- mineflayer 只连接脚本自行启动并确认监听 `127.0.0.1:26280` 的子进程。两名随机离线账号从构造档案登录，缺少新手标记的买家正常保留初始余额。买家支付 50,000，离线卖家到账 47,500，挂单移除且交易行修订号由 1 变 2。重启后余额、成交次数、物品 UID、扩展字段均符合预期，无重复发放，源文件字节不变。脚本关闭自己的子进程并清理本轮临时数据。
