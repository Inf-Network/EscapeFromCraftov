# Minestom 测试服存档（#261）

Minestom 的 Gradle 依赖加 `implementation(project(":storage"))`。`:storage` 通过 `api` 引入 `:core`，用 Gson 读写，目标为 Java 21，无 Bukkit 或 Minestom 运行时依赖。`Profile`、`ItemRecord` 只在 `:core` 定义，保留原包名和 JSON 字段。Paper 沿用自己的 `ProfileService` 和已有的 `:core` 打包逻辑。

## 接入和线程

```java
import net.infnetwork.snowball.craftov.profile.Profile;
import net.infnetwork.snowball.craftov.storage.ProfileStore;
import net.infnetwork.snowball.craftov.storage.RaidRecovery;

// Startup thread. Pass the test server's own working directory.
ProfileStore store = ProfileStore.open(serverRoot, 5_000L);
```

第二个参数是每封作废补偿邮件的块币，接入时传 `raid.void-compensation.money` 对应值，负数按 0 处理。每次开服打开一个实例，写入 `serverRoot/minestom-data/players/<UUID>.json`。目录锁阻止第二个实例同时写入。不会扫描或导入 Paper 数据。给测试服单独的工作目录，避免指向真人服或把玩家目录链接过去。

| API | 调用和完成时机 |
| --- | --- |
| `ProfileStore.open(Path, long)` | 阻塞建目录和加锁，在启动线程调用。失败抛 `IOException`。 |
| `store.load(UUID, String)` | 返回 `CompletableFuture<Profile>`。读盘、必要的恢复及其写回全部完成后才交出档案。新 UUID 得到默认档案，首次 `save` 时建文件。名字随登录更新，主键始终是 UUID。 |
| `store.save(Profile)` | 在玩家所属线程同步序列化，返回 `CompletableFuture<Void>`。成功表示文件已替换。序列化错误可在调用处直接抛出。 |
| `store.flush()` | 返回 `CompletableFuture<Void>`，等此前排队的操作结束。有写盘失败且未重试成功的玩家时返回异常。未提交的内存变更需先 `save`。 |
| `store.close()` | 阻塞停止接单、排空队列、检查写入、释放锁。停服线程调用，检查 `IOException`。 |

读、恢复和写共用一条 FIFO 队列。`Profile` 和内部集合可变，交出后由该玩家的一个执行线程独占。回调可能在 I/O 线程或注册回调的线程运行。用 `whenCompleteAsync(..., ownerExecutor)` 切回玩家线程，避免在 tick 或 I/O 回调里 `join()`、`get()` 或 `close()`。取消 future 不会撤销排队的操作。

```java
// ownerExecutor schedules work on the player's game thread.
store.load(uuid, name).whenCompleteAsync((profile, error) -> {
    if (error != null) {
        rejectLogin(error);
        return;
    }
    attachProfile(profile);
}, ownerExecutor);
```

接入方串行处理同一 UUID 的登录和下线，过滤过期登录回调。下线保存后才能丢弃实例。每次成功 `load` 都会使旧对象失去保存权限，直接构造的对象也无法覆盖文件。同一进程内重连会读到之前提交的存档，保留进行中的对局。仅在每次 `open` 后首次加载该 UUID 时检查崩溃恢复。

## 出发、结算和停服

1. 出发前同步配装、安全箱、当天任务和赛季，并分配全局唯一的 `raidKey` 以及可追踪装备的 `uid`。在玩家线程调用 `begin`。它会检查余额，扣入场费和保险费，增加一次普通行动计数，深拷贝快照并设置 `activeRaid` 和 `deployment`。请勿重复扣费。训练不收费、不计场次。待 `save` 成功后再让玩家入场。

   ```java
   RaidRecovery.begin(profile, raidKey, map, tier, training, entryFee, premium);
   store.save(profile).whenCompleteAsync((ignored, error) -> {
       if (error != null) suspendAndRetrySave(profile, error);
       else allowEntry(profile);
   }, ownerExecutor);
   ```

2. 局内加减余额时，另用 `profile.earnedInRaid(delta)` 记录同额的有符号变化。计数用 `profile.statInRaid(key, delta)`，它已负责累加。局内寄入物品邮箱的奖励副本记在 `deployment.mailed`。运气额度消耗累加到 `luck.deployed.quotaSpent`。其他人带走的实例记入原主的 `deployment.gone`，按数量带走的记入 `goneStacks`。这些变化需要及时 `save`，跨玩家结算顺序由对局层协调。
3. 已撤离或阵亡时，先应用该玩家的正常结算，再清除运气快照并调用 `profile.leaveRaid()`。将结果和清除标记后的档案一起 `save`，等成功再确认结算。训练结束走作废路径。
4. 正常关服先停止接收游戏变更，对仍在局内的玩家（含断线玩家）调用 `RaidRecovery.voidRaid(profile, compensation)`。返回 `true` 表示已处理，该玩家应跳过本局保险理赔。已结算或重复调用返回 `false`。提交所有最终 `save`，再在停服线程执行 `close()`。没有成功写回的活动快照在下次开服首次加载时恢复。

```java
// Normal settlement, after applying the outcome, on the owner thread.
profile.luck.deployed = null;
profile.leaveRaid();
return store.save(profile);
```

## 一致性与错误处理

- 作废从出发快照恢复配装和安全箱，去掉保险标记、测试物品和已带走的物品。按 UID 排除已恢复装备的重复理赔，保留其他对局的理赔。退费直接进余额，同时撤销已记录的局内收支、统计、任务、等级、同赛季经验、物品邮箱奖励和运气消耗。补偿只挂在一封未领取的邮件上。训练无补偿邮件。只有 `activeRaid` 的旧档保留现有配装，不推算费用。
- 每个 UUID 独立提交。写入同目录临时文件，执行 `force(true)` 再原子替换。文件系统不支持原子移动时写入失败。退款、邮件和清除标记在同一份 JSON 中，重启只会看到待恢复的旧档或已恢复的新档。跨 UUID 的悬赏返还、物品转移和其他跨档事务不由此模块执行。
- 未知字段保存在对应对象的 `transient extraJson` 中。嵌套物品换槽或用 `copy()` 复制时字段跟随对象。删除整个对象会同时删除它的扩展字段。请保留原对象或使用其复制方法，避免用普通 Gson 重新构造档案。该保护适用于 `:storage` 读写路径。
- 空文件、JSON 解析失败、UUID 不符、未处理的 `.json.unsaved`、快照冲突和恢复写回失败都会阻止登录。保留原档排查，避免用空档替代。写盘失败时暂停相关流程，保留当前对象并重试同一份 `save`，不要再次扣费、作废或发奖。检查每次操作的 future，`flush` 和 `close` 还会报告尚未补写成功的档案。

## 本地验证

```sh
./gradlew --offline :core:test :storage:test :storage:jar :jar
```

JUnit 使用临时目录，覆盖旧档默认值、嵌套未知字段、同进程重连、重启恢复、结算和训练、保险去重、串行写入、停服排空、坏档保护、写入失败与重试。无需启动游戏服务器。

## 实机回归

在独立检出构建 `./gradlew :platform:minestom:installDist`，安装 `tools/bot` 的依赖，运行 `node tools/minestom/storage-test.js`。脚本在自己的临时工作目录启动端口 26146 的进程，依次验证局内重连、正常关服、强制退出、重新进服、走路撤离和重新启动。`/cv profile` 查询当前账号的测试行动次数、撤离次数和邮件数。启动变量 `CRAFTOV_VOID_MONEY` 默认为 5000。

旧服档案迁移只适用于独立副本。跨玩家悬赏仍有待恢复记录时拒绝自动改写，不能在两个平台并发写入同一档案。原 Paper 的普通 Gson 保存流程不保留未知字段。
