# Minestom 外部玩法配置（#407）

未设置 `CRAFTOV_GAME_CONFIG` 时，服务器继续使用 JAR 内 `/content/config.yml` 的默认值。设置后，服务器在启动时读取一次指定文件。相对路径以进程工作目录为准。运行期间修改文件不会改变当前对局，重启后才生效。服务器不会自动创建、重写或迁移该文件。

## 使用方式

只写需要覆盖的字段。例如在服务器工作目录中保存 `game.yml`，将新手指引奖励改为 25000、常规入场费改为 1000，并单独调整金色品质保险费率。

```yaml
tutorial:
  reward: 25000
tiers:
  NORMAL:
    entry-fee: 1000
insurance:
  rarity-rate:
    GOLD: 0.10
```

在现有启动环境里增加一项环境变量。还原全部默认值时移除该变量并重启。

```sh
export CRAFTOV_GAME_CONFIG=./game.yml
```

映射逐层覆盖，未写的键从当前版本的 JAR 补齐。例如上面的 `insurance.rarity-rate.RED` 仍为 `0.16`，基础保险费率、返还时间和损失概率均保留原值。列表整体替换。最终配置在内存中只读，指引、匹配和部署报价等规则从同一份启动配置取得相应字段。

## 支持范围

使用与本版本 `src/main/resources/config.yml` 一致的层级和大小写。配置文件只接受下表范围内的已有键，完整 Paper 配置含有独立或未迁移的段，请只摘取所需字段。

| 功能 | 支持的配置 |
| --- | --- |
| 初始余额、指引和训练 | `starter.money`、`tutorial`、`training`、`range.targets`、`range.moving-speeds` |
| 匹配和对局 | `rank.min-level`（排位所需账号等级，1–60 的整数，默认 3）、`match`、`raid.reconnect-seconds`、`raid.combat-logout-seconds`、`raid.extract-ring-range`、`raid.void-compensation.money` |
| 入场与保险 | `tiers` 各现有难度下的 `min-value`、`entry-fee`，以及 `insurance`。分品质覆盖限已有的 `GOLD`、`RED` |
| 任务与经济 | `tasks`、`season`、`bounty`、`escort`、`market`、`hideout`、`stash.sell-confirm-seconds` |
| 行动规则 | `events`、`replay`、`search`、`downed`、`medical`、`stamina`、`footsteps`、`slide`（不含 `leg-hitbox`） |

`starter.money` 只参与首次建档。已有档案不因启动而重新发放初始余额。排位按钮、战绩页和报名检查共用同一个 `rank.min-level`。本入口拒绝 `rank` 下的其他字段以及整个 `trader` 段。备份仍沿用原有 `CRAFTOV_BACKUP_*` 环境变量。物品表、配装物资、掉落、运气、资源包、认证、网络和 Paper 的配置均不在本入口内。

显式提供的下列主机环境变量优先于文件。文件自身仍需通过校验。

| 环境变量 | 对应键 | 范围 |
| --- | --- | --- |
| `CRAFTOV_MAX_SQUADS` | `match.max-squads` | 1–32 |
| `CRAFTOV_WAIT_SECONDS` | `match.wait-seconds` | 1–600 |
| `CRAFTOV_RECONNECT_SECONDS` | `raid.reconnect-seconds` | 0–600 |
| `CRAFTOV_EXTRACT_RING_RANGE` | `raid.extract-ring-range` | 0–256 |
| `CRAFTOV_VOID_MONEY` | `raid.void-compensation.money` | 文件中为非负整数 |

## 校验与排错

- 指定的路径必须指向存在且可读的普通文件。显式空路径、目录、文件符号链接、超过 1 MiB 或非 UTF-8 文件均会中止启动。
- 文件需为单份 YAML 文档，根和子段使用非空映射。禁止重复键、未知键、空值、合并键、锚点和别名。解析深度限制为 24 层。类型或键错误会报告文件和字段路径，语法错误尽可能报告行号。
- 整数按十进制 32 位值读取，不能写成小数、带引号的字符串、十六进制或带前导零的形式。小数字段允许整数写法，例如 `insurance.rate: 0`，会转换为对应的小数类型。拒绝非有限数、负数、数值溢出和单位换算溢出。布尔值写 `true` 或 `false`。
- 保险、税率、概率和分成等比例限制在 0–1。训练电闸倒计时必须大于零。赛季每级经验至少为 100。市场价格与异常值区间的下限不能高于上限。`range.moving-speeds` 需三个数，`hideout.intel-income` 需四个整数，`events.day-only-maps` 允许空列表。
- `slide.step-up` 允许 0–1 格（默认 0.5），`slide.max-drop` 允许 0–3 格（默认 1），均含端点。滑铲会逐层检查地面，这两个上限限制每次检查的层数。启动时按原始十进制数校验，超出上限即拒绝，即使转为浮点数后会舍入到端点。
- `bounty.step` 为每次追加悬赏的金额，必须是 1–2,147,483,647 之间的整数（默认 10000）。关闭榜首系统悬赏可将 `bounty.champion` 设为 0。
- 任意一处错误都会拒绝整份配置。启动校验在监听端口和打开档案目录之前完成。修正文件后重启，或移除环境变量恢复默认配置。

## 回归验证

```sh
./gradlew :core:test :storage:test :platform:minestom:test :platform:minestom:installDist
(cd tools/bot && npm ci)
node tools/minestom/config-override-test.js
```

脚本使用 `build/world-content`、临时工作目录和随机测试名，只连接自己启动并确认监听 `127.0.0.1:26407` 的子进程。分别验证未设置文件、部分覆盖、显式缺失文件、数值类型错误、未知键、重复键、滑铲高度越界和悬赏步长为零。有效配置用 `/cv quote NORMAL` 与实际出发快照及余额交叉核对，并在开服后替换临时配置文件来验证没有热读取。错误配置必须非零退出且不创建 `minestom-data`。
