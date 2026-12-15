# 三行行动背包（#585）

在局内输入 `/cv bag`，或从行动终端选择「行动背包」。行数与仓库共用。原版客户端可以在大厅输入 `/cv menu compact` 选择三行，或在仓库里单独切换行数。使用 `/cv menu auto` 后，支持行数协商的 INF 客户端按当前界面高度选择布局。没有短屏提示时默认六行。已打开的页面保留原格位，下一次打开或重绘时采用新的行数。

## 三行界面

- 标题显示已用携带格和总容量。第一行依次展示头部、护甲、胸挂和背包，空位以灰色玻璃标记。第二行悬停查看快捷栏、胸挂、背包和安全箱各自的使用量。
- 上两行只读。点击下方真实随身物资或快捷栏物品，按现有规则存入安全箱。锁定格和固定的外观、终端格不能作为来源。原有穿戴与物品栏移位操作保留。
- 底栏左端为[一键整理](carry-order.md)，只整理胸挂和背包。中间箱子显示[随身负重、估价、保险](load-summary.md)。第七格打开安全箱，点击安全箱底栏中央返回行动背包。
- 六行布局继续使用原有的随身格和穿戴格映射。两种布局共用同一份行动物资、容量、整理和安全箱规则。

## 点击保护

`CargoMenu` 使用 `StashPage.compact(p)` 选择行数。三行上方的展示格没有物资索引。真实存入操作只接收下半区已解锁的携带格。处理时核对窗口编号、版本、背包对象、光标和随身物资快照。等到下一刻执行时如果物资已变化，重新绘制窗口，原点击失效。安全箱取回和整理仍由已有规则处理，切换界面不会触发结算。

## 回环复测

准备本地 JDK 25、Node.js、`lsof`、导出地图和离线依赖。在独立工作树串行执行，脚本只使用临时账号和回环服务。

```sh
npm ci --offline --ignore-scripts --no-audit --no-fund --prefix tools/bot
JAVA_TOOL_OPTIONS=-Djava.awt.headless=true ./gradlew --offline --no-daemon --max-workers=3 --no-build-cache :core:test :storage:test :platform:minestom:test :platform:minestom:installDist
PORT=27074 node tools/minestom/load-summary-test.js --auto --pack
PORT=27075 node tools/minestom/load-summary-test.js --auto
PORT=27074 node tools/minestom/load-summary-test.js --pack
PORT=27075 node tools/minestom/load-summary-test.js
PORT=27076 node tools/minestom/secure-overflow-test.js --short
PORT=27077 node tools/minestom/carry-order-test.js
```

`ShortBagTest` 覆盖自动和手动行数、只读区域、真实三排物资区与快捷栏、重复输入、更新物品及关窗后的迟到点击。`--auto` 由假人模拟 INF 协商，核对六行切三行、三行安全箱往返和重新切回六行。强制复用窗口编号后，旧右键及版本零均无效，当前右键只存入一次。其余回归复查六行负重、带内容物品估价、保险、整理后重连和关服作废恢复。

## 原版实机

在有图形会话的 macOS 上准备 Python 3、Pillow、原版 1.21.11 客户端缓存与本树的 `build/minestom/pack/craftov.zip`。`MC_CACHE` 指向包含 `versions`、`assets`、`libraries` 的只读目录。每轮在本树 `build/` 生成独立测试目录，游戏、包服务和输入代理使用回环 27071、27072、27073。

```sh
python3 -B tools/minestom/short-bag-shots.py --mc-dir "$MC_CACHE"
python3 -B tools/minestom/short-bag-shots.py --mc-dir "$MC_CACHE" --plain
```

两轮均通过原版界面选择三行并进入试验场。截图位于脚本输出的 `shots/`。1280×720、自动缩放、强制 Unicode 下逻辑尺寸为 320×180。`bag.png`、`secure.png`、`returned.png` 的上下边框覆盖第 24 至 687 个物理像素行，折合 166 个逻辑像素。点击穿戴和容量预览后，整理将两叠螺丝钉盒合并为 5 件。随后从背包格和快捷栏分别存入 5 件螺丝钉盒与 2 件胶带。负重由 13 kg 降至 8.8 kg，安全箱内估值增加到 ◈2,400。主动放弃后两叠物品完整保留，只有一份战报。以上两轮原版场景手动选择三行。INF 自动选择的实机验证见下文。

## INF 1.5.3 局内 B 键与自动行数（#594）

在原版实机环境上增加本地 Fabric Loader 0.20.1、Fabric API 0.141.7+1.21.11 和 INF 客户端。将对应版本的 INF JAR 放在 `client/build/libs/`，`.mrpack` 放在 `client/build/distributions/`。`build/clients/mc/` 需有原版与 Fabric 的版本描述、库和资源，`build/clients/fabric/` 需有整合包清单指定的 Fabric API。启动前脚本检查原版客户端摘要、Fabric 库与 API 的摘要，以及整合包内外的 INF JAR 是否逐字节相同。

```sh
JAVA_TOOL_OPTIONS=-Djava.awt.headless=true ./gradlew --offline :platform:minestom:installDist
python3 -B tools/minestom/short-bag-shots.py --inf
python3 -B tools/minestom/short-bag-shots.py --inf --plain
```

每轮使用全新的临时游戏目录、后端和离线账号，依次独占回环 27071–27073。`--inf` 保持默认自动布局，直接报名试验场，收到局内阶段后按 **B**。脚本不会预先选择三行，也不会在快捷键失败时补发 `/cv bag`。省略 `--inf` 仍按上文的原版手动流程运行。`--plain` 关闭本轮服务端资源包，INF 模组仍会在 `--inf --plain` 时加载。

本轮在 `ce88e63e2` 使用 `c3c84fef5` 发行件复测。INF JAR 的 SHA-256 为 `b8078b2b4bc594cc57083a004e193c104743bfc8f7f390c5503fc1b434bccf82`。有包和无包均从客户端渲染线程的调试记录核对一次握手、一次 HUD 启用以及 `LOBBY → QUEUE → RAID → LOBBY`。按 B 前和安全箱返回时均处于 `RAID`，普通服没有触发比赛设备登记。

两轮的 `bag.png`、`secure.png` 和 `returned.png` 在 320×180 下均测得 166 个逻辑像素高。整理及转移后，负重从 13 kg 变为 8.8 kg，携带价值由 ◈16,400 降至 ◈14,000，安全箱价值由零增至 ◈2,400。核对本局编号和出发快照未变，主动放弃后仅有一份试验场放弃战报，行动计数为 1，撤离计数为 0。安全箱内保留 5 件螺丝钉盒和 2 件胶带，配装、暂存箱与仓库为空，余额仍为 ◈75,000。此场景覆盖默认 B 键和固定短屏，未验证自定义改键或局内实时缩放。
