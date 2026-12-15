# 从大厅仓库直接定价（#539）

## 操作

1. 在大厅打开 `/cv stash`，按分类、排序或翻页找到待售物品。把鼠标移到上方仓库物品格，核对数量和成色。护甲显示耐久，医疗物品显示剩余用量，钥匙显示剩余次数。
2. 按 **交换副手键**（默认 **F**）。物品提示会显示客户端实际绑定的键。此操作只打开这一组物资的定价页。左键取出、右键穿戴、Shift 多选、下方随身格和右侧配装区保持原操作。
3. 调整售价，在「确认上架」处核对物品、成色、整组售价、手续费和税后入账。确认上架时收一次手续费，成交时才扣税。可上架的物品、等级、价格上限和撤单规则沿用[交易行](market.md)。
4. 点击「返回原仓库页」可以放弃定价。返回或完成上架后沿用原分类、排序和页码，最后一页清空时回到最后一个还有物品的页面。按 Esc 直接关闭定价窗口，不提交订单。

定价页沿用本次连接的[三行或六行模式](market-compact.md)。切换行数或取消搜索后，已调价格和返回路径仍然有效。原有 `/cv market` 的「从仓库上架」仍返回交易行选物页。三行布局仅适用于交易行，原仓库仍为六行，在 320×180 逻辑窗口里上下边缘可能被裁切。

## 防止误选和重复扣费

- `CargoMenu` 只处理本人大厅仓库可见物品格的副手交换操作。分类和排序只改变显示位置，定价使用原仓库序号。进入定价会取消待确认的商人批量出售，避免回来后一次点击误卖。
- `StashListing` 绑定档案、原仓库列表、原序号、记录对象及独立物品快照。快捷键触发时复核展示记录，调价、切换布局和确认时继续核对原记录。即使同名、数量相等或耐久显示值相同，原格换物或内容变化也会让旧报价失效。
- `MarketMenu` 按窗口号和 `stateId` 拒绝旧包。处理点击时核对当前窗口、档案和空光标，消费页面后才提交。保存时由 `MarketRules.list` 在原交易事务内再次比对快照、资格和费用。返回时读取最新仓库。关闭或切走的窗口不会在异步写入后强行弹回。

## 隔离验证

用 JDK 25、Node.js 和本树的导出地图执行以下回归。假人使用临时账号和独立存档，市场脚本按顺序使用回环 26938，仓库脚本使用回环 26291。

```sh
npm ci --offline --ignore-scripts --no-audit --no-fund --prefix tools/bot
JAVA_TOOL_OPTIONS=-Djava.awt.headless=true ./gradlew --offline :core:test :storage:test :platform:minestom:test :platform:minestom:installDist
node tools/minestom/market-test.js --stash
PORT=26938 node tools/minestom/market-test.js --condition
PORT=26938 node tools/minestom/market-test.js --compact
node tools/minestom/stash-actions-test.js
```

`StashListingTest`、`StashMenuTest` 覆盖相同记录替换、档案或列表更换、未知字段变化、重复确认、跨页选物和旧出售确认失效。双人回环从按价值排序的防具第 2 页选择耐久 10.5/30 的物品，13.5/30 和满耐久同名物品留在原仓库。重复确认只生成一份挂单，买家收到原物品和扩展字段。整组售价 ◈2,614，上架费 ◈52，成交税 ◈131，卖家入账 ◈2,483。两人初始各 ◈10,000，保存后余额分别为 ◈12,431 和 ◈7,386，余额合计加两项费用为 ◈20,000。

macOS 实机复测使用 `build/clients/mc` 的原版 1.21.11、`build/minestom/pack/craftov.zip` 和本机图形会话。测试服、资源包和输入代理依次使用回环 26939、26940、26941。脚本在 `build/` 创建独立目录并保留截图。

```sh
python3 -B tools/minestom/market-compact-shots.py --stash --plain
python3 -B tools/minestom/market-compact-shots.py --stash
```

两种资源包状态均在强制 Unicode 的 320×180 逻辑窗口验证了仓库选物、真实 F 键、六行转三行、返回原分类页和确认上架。实机使用默认键位，未单独验证改键。
