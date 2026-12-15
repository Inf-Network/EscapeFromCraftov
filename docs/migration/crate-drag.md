# 搜箱时拖动和逐格分放物资（#527、#465）

## 怎样分放

1. 对上方已经揭示的箱内物资按 **Shift + 右键**。也可以在下方随身格用左键选整叠、右键选半叠。奇数的一半向上取整。
2. 选中至少两件普通可叠物资后，原格发光，光标显示选中数量。在下方随身区按住鼠标，划过要放入的空格或同类未满的格子，确认原版预览后松开。左键均分，右键每格一件。以客户端实际高亮的目标为准，按下时所在的格子不一定算入。
3. 除不尽或放不下的部分留在来源格。可以继续分放，逐格右键放一件，左键点放余量，或点原格取消。只剩一件时按原来的逐格点击操作。需要寄放或交换时先取消分放，再按[原有搜箱操作](crate-cursor.md)重新选择。

| 选中五件，拖过两格 | 第一格 | 第二格 | 来源余量 |
| --- | --- | --- | --- |
| 左键，两格均为空 | 2 | 2 | 1 |
| 右键，两格均为空 | 1 | 1 | 3 |
| 左键，第一格已有四件且上限五件 | 5 | 2 | 2 |

## 归属与中断

- 虚拟光标只存在于本人搜箱窗口的 `WindowItemsPacket`。Minestom 的真实光标始终为空，选中的物资仍在原格。其他人可以先取走，关窗、掉线或撤离时不需要把光标物资放回背包。原版判断是否可合并时会比较物品说明，因此选中期间仅在显示包内统一可补叠目标与光标的说明，保留目标真实数量。
- `CrateMenu` 在当前页接收 `QUICK_CRAFT`。左键的开始、加格、结束按钮分别是 `0/1/2`，右键为 `4/5/6`。每次只记录当前选择的下方目标格。混用按钮、重复格、越界、窗口号或版本不符都会中止路径。翻页、重新揭示、取消选择、关窗、换箱和断线都不能沿用先前的路径。
- `CrateCursor` 开始和提交时复核选择、来源对象与字段、共享箱版本和原格归属。提交时再按展示快照逐一核对全部目标，用 `Cargo.planCell` 计算数量。锁定格、固定格、满叠、已删改的目标和不兼容物资都使整次操作失败。左键按选中数量除以目标数向下取整，每格最多补到上限。右键每格一件。客户端报告的物品和增减数不参与核算。
- 全部检查通过后，在同一游戏刻从随身原格扣一次，或通过既有 `LootPickups.collect` 从共享箱领取一次。保留原始发现记录、寄放来源和出发物资保护。已放好的部分照常参加结算，整局作废按出发前档案恢复。
- 首轮仅支持单个搜箱窗口内的普通可叠物资。带唯一编号、投保、耐久、内容或未知附加字段的物品，以及补给包物品、试用品和个人奖励均不启用拖动。数字键、Shift + 左键、全部拾取和原有逐格操作沿用原规则。

## 隔离复测

准备 JDK 25、Node.js、Python 3、PyYAML、`lsof`、本树 `build/world-content` 导出地图和本地依赖缓存。

```sh
npm ci --offline --ignore-scripts --no-audit --no-fund --prefix tools/bot
JAVA_TOOL_OPTIONS=-Djava.awt.headless=true ./gradlew --offline :core:test :storage:test :platform:minestom:test :platform:minestom:installDist
node tools/minestom/crate-cursor-test.js --native
node tools/minestom/crate-cursor-test.js --native --crash
node tools/minestom/crate-cursor-test.js --spread
node tools/minestom/crate-cursor-test.js
```

`CrateCursorTest` 和 `CrateCursorMenuTest` 覆盖满包、补叠、半叠、删格、同名替换、窗口变化、旧包、重复提交、真实光标占用、竞争及原始发现记录。`--native` 用四个临时账号连接本树的 `127.0.0.1:26568`，覆盖寄放后分放、竞争取走余量、重连、收益和停服恢复。`--crash` 仅强制中断自己的测试子进程。旧逐格分放和单击回归分别用回环 26565 和 26455。

macOS 实机需要可用的图形会话、`/usr/bin/sandbox-exec` 和本树 `build/clients/mc` 中的 `versions/1.21.11/1.21.11.jar`、同名版本 JSON、`libraries` 和 `assets`。执行以下命令会核对客户端 JAR 的 SHA-1，在 `build/` 创建独立目录并编译临时夹具。

```sh
python3 -B tools/minestom/crate-drag/vanilla.py
```

脚本用原版 1.21.11 随机离线角色直连回环 26566，GLFW 输入代理使用 26567。先检查已有四件的同类目标，再用普通箱对照搜箱页上、下两种来源的左右键拖动。实测在 40 格按下，划过 41、42 格，原版向搜箱页发出完整路径，数量符合上表。继续逐格右键和左键点放也通过。运行目录内的 `trace.log` 和 `shots/` 保留包序列、真实光标、格内数量和截图。此项用正式服的无包图标回退，未覆盖其他客户端版本或资源包外观。
