# 大厅更换带内容的背包和胸挂（#493）

## 操作和边界

- 在大厅仓库左键取出带内容的背包或胸挂，会直接穿上。右键仍优先穿戴。换下的旧容器按原格号顺序打包，连同内容放到仓库末尾。新容器从自己区域的第一格依次展开，旧容量多出的格子重新锁定。
- 点击仓库右侧的已穿戴容器，或在大厅 `E` 物品栏对穿戴位按 Shift 点击，可以连同内容入库。已经存在的合法嵌套记录随父容器保留，内层物品不会自动混入其他区域。
- 在 `E` 中选中背包格内已有的带内容胸挂，可以点空的胸挂穿戴位换上。若旧胸挂也有内容，直接交换会把它放进普通携行格，操作将被拒绝。先将旧胸挂入库，再换上新胸挂。禁止把容器换进自己的格子，胸挂也不能收纳穿戴件。
- 仓库按 `ItemRecord.footprint()` 递归计格，穿戴区域按容器自身的格数检查每一层。保留 Minestom 已有的等量替换规则，取出新容器释放的空间可在本次操作里用于存放旧容器。差一格、内容不合规或相关编号冲突时整次拒绝。不会通过丢弃、转移到暂存箱或拆分编号物品来腾空间。

## 基线复现

Paper 的 `StashMenu.takeOut`、`swapWorn` 和 `CarryService.unequip` 会把旧装备和其格内物品一起收起。`CarryListener` 限制装有物品的容器进入普通携行格。Minestom 的 `Cargo.withdraw` 已能处理正常的打包、换装和等量替换。在基线 `536858971` 上，新增测试复现了以下缺口。

1. 仓库背包内嵌一件胸挂，胸挂里的物品与安全箱物品使用同一 UID。或者把五叠物品放进四格胸挂。外层背包格数足够时，旧实现仍能换上。
2. 打开仓库后，在点击排队期间替换原配装，或修改容器内部记录。旧页面只对比仓库列表，可能操作已经变化的内容。
3. 换装直接修改当前 `Cargo` 并重绘，随后才请求保存。写盘失败前客户端可能已经看到新装备。

## 提交与失败处理

`Cargo` 校验换入、换出的树及其编号，检查与其余携带格、仓库、安全箱和暂存箱的冲突。合法旧记录的嵌套顺序、编号和未知扩展字段原样保留。异常记录拒绝交换，留在原位置。

`CarrierExchange` 绑定打开页面时的档案、配装对象、仓库物品及其内容快照。点击时复核窗口号、版本、当前玩家和格位。在独立的配装副本上完成操作，通过现有 `Trade` 将新仓库和新配装写入同一份档案。提交前停用旧页面。成功后重建当前玩家的配装，仍打开原仓库时才重绘。未变的多选物品保留选择，原出售确认失效。失败时恢复原档案引用，沿用档案写失败的断开连接流程。

## 独立复测

需要 JDK 25、Node.js、`lsof`、独立工作树内的 `build/world-content` 和本地依赖缓存。

```sh
mkdir -p build/carrier-tmp
npm ci --offline --ignore-scripts --no-audit --no-fund --prefix tools/bot
JAVA_TOOL_OPTIONS="-Djava.awt.headless=true -Djava.io.tmpdir=$PWD/build/carrier-tmp" \
  ./gradlew --offline :platform:minestom:test --tests '*Carrier*Test' --tests '*Stash*Test' \
  --tests '*Cargo*Test' --tests '*CarryOrder*Test' --tests '*TradeTest' :platform:minestom:installDist
node tools/minestom/stash-actions-test.js --carrier
```

`CarrierSwapTest` 直接核对两棵物品树、边界容量和拒绝后的原格。`StashMenuTest` 经过实际点击处理器，覆盖延迟点击、原格变化和提交中重复点击。`CarrierExchangeTest` 使用临时 `ProfileStore`，核对写失败回滚后的内存引用、磁盘字节及重新加载结果。

`--carrier` 只连接本次启动的 `127.0.0.1:26861` 子进程。假人使用随机离线账号，停服后写入合成档案。满仓案例中，七格仓库包含四格背包、两格胸挂及一件保留物资。连续替换两种容器，重放过期输入，重启后比较整份档案。随后检查非法交换、两个卸包入口和换装。故障场景只在临时玩家目录创建 `.json.unsaved`，确认没有成功提示或提前重绘，清理故障后再次启动核对原档。此回归未验证客户端像素效果或断电损坏。
