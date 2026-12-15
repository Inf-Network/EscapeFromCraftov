# 短屏搜箱和物资预览（#610）

原版玩家可在大厅输入 `/cv menu compact`。搜箱跟随仓库的行数偏好。INF 自动模式在可用高度低于 222 个逻辑像素时使用紧凑布局。手动选择优先，`/cv menu auto` 可恢复自动模式。

| 窗口 | 一页容纳 | 超出时每页展示 | 底栏 |
| --- | ---: | ---: | --- |
| 紧凑搜箱 | 26 格 | 18 格 | 左右翻页，中央全部拾取 |
| 紧凑物资预览 | 27 格 | 18 格 | 左右翻页 |
| 普通搜箱 | 53 格 | 45 格 | 左右翻页，中央全部拾取 |
| 普通物资预览 | 54 格 | 45 格 | 左右翻页 |

未发现的物资仍占格。全取跨越所有页面，仍然只取已发现且装得下的物品。只读预览不提供全取。物资较少时沿用一行或两行。紧凑分页标题显示当前页和总页数。

取物、按数字键换位以及 Shift 左键直存安全箱都按当前页映射到箱内的实际位置。翻页会取消选择和未完成的拖动。竞争取走物资、搜索揭示和翻页后，旧窗口的点击不能套用到刚出现的内容上。页数减少后位置收回到有效范围。

## 隔离验证

原版 1.21.11 启用强制 Unicode 和自动 GUI 缩放后，1280×720 窗口对应 320×180。原版用指令选择紧凑布局，INF 1.6.0 使用自动布局。测试显示用的 38 件物资箱原先仍打开五行，标题和下方快捷栏超出屏幕。三行分页后，各页上沿为第 24 像素，下沿为第 687 像素（从 0 起）。四种组合均验证了首页、第二页、末页、返回第二页、点击第 19 件和点击全取。1280×960 窗口下另测原版无包和 INF 带包，仍显示五行和 38 件物资。带包的普通箱子使用深色边框，检查时单独按该材质取样。

图形夹具在独立本地进程中使用真实登录、布局协商、菜单和资源包，物资由夹具提供。点击只记录目标和动作，实际领取和持久化由另一个联网测试核对。夹具命令不会打进发行包。

双人同局使用普通和紧凑两种布局，物资表固定为两个各 29 件的箱子。129 次翻页后验证窗口编号复用，重放旧版点击不会触发领取。第二页普通点击、数字键、直存安全箱、选中后放到下方随身格和跨页全取均经过实际协议检查。两人撤离后按物品编号和玩家核对了全部 58 件的归属。此项测试模拟了资源包成功回执。

复跑需要独立工作树、原图 `build/world-content`、复制到 `build/minestom/pack` 的本项目资源包和 `tools/bot` 锁定依赖。真客户端使用 macOS、已有的 Minecraft 和 Fabric 缓存、INF 1.6.0 发行件及 `tools/shots` 环境。各图形场景串行运行。

```sh
JAVA_TOOL_OPTIONS=-Djava.awt.headless=true ./gradlew --offline :platform:minestom:test :platform:minestom:installDist
node tools/minestom/short-crate-test.js
python3 -B tools/minestom/short-crate-shots/client.py --plain
python3 -B tools/minestom/short-crate-shots/client.py
python3 -B tools/minestom/short-crate-shots/client.py --inf --plain
python3 -B tools/minestom/short-crate-shots/client.py --inf
python3 -B tools/minestom/short-crate-shots/client.py --height 960 --plain
python3 -B tools/minestom/short-crate-shots/client.py --height 960 --inf
```
