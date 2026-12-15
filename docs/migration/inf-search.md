# Craftov Enhancement 本地搜箱模型（#619）

同一个箱子可以给不同玩家显示不同图标。支持本地模型的玩家能看到随帧变化的扫描线，其他玩家照常使用服务器包或原版图标。扫描线只是当前搜索格的提示，动画循环不代表本格的搜索时间。

| 画面 | 数据来源 |
| --- | --- |
| 胶带、螺丝、量子处理器 | 物资揭示后，增强模组绘制本地模型 |
| 搜索中、尚未揭示、全部拾取 | 增强模组绘制扫描线、占位格和领取按钮 |
| 其余物资、场景模型 | 沿用服务器包与原版回退 |

## 客户端和服务器的职责

客户端收到 `craftov:hello` 并确认第一个有效状态后，发送一次 `craftov:icons_caps`，版本为单字节 `01`。提前、长度错误或版本不匹配的声明不生效。服务器不会因声明授予比赛资格或增加任何搜箱权限。每次连接重新确认。

服务器只在发往该连接的物品显示副本上替换 `ITEM_MODEL` 命名空间，保留内部物品编号、数量、组件、窗口版本和已选目标。只有六个指定路径使用 `craftov_enhancement`。资源包加载状态的变化不会取消已确认的本地模型。实际的搜索时钟、揭示顺序、全取、共享箱竞争和结算都沿用服务端原有逻辑。尚未揭示的物品不会随占位格发送。

图标在模组内使用独立命名空间。开发人员可用 `python3 client/tools/search_icons.py` 从本项目的绘图代码重新生成六个模型及贴图，需要 Pillow。发行校验会逐文件比对 19 个图标资源。整合包中该组件使用 `craftov-enhancement` 文件名，保留 Fabric ID `inf_client`，请勿同时安装另一份旧版。

## 隔离验证

- 真客户端采用原版 1.21.11 和 INF 1.8.0，分别测试配置了服务器资源包和未配置资源包的情况。显示夹具固定 38 件物资，在前三件揭示后暂停时钟。在三张间隔截图中，增强端仅第四格扫描线变化，前三格物资和第五格问号保持稳定。随后核对三个页面、返回页和领取按钮。
- 协议测试使用两轮同箱，一轮为有包的新旧 INF，一轮为无包 INF 和原版。模拟资源包回执，核对部分揭示、过期操作、重复点击、退出与撤离后的物资归属。图形夹具不单独证明物品到账。
- 现阶段没有注册新的服务端物品类型，也没有替换整个库存窗口。其他子服不需要引入这些模型。

复跑使用[三行搜箱的准备步骤](short-crate.md)以及新组件构建。

```sh
JAVA_TOOL_OPTIONS=-Djava.awt.headless=true ./gradlew --offline -p client build
JAVA_TOOL_OPTIONS=-Djava.awt.headless=true ./gradlew --offline :platform:minestom:installDist :platform:minestom:test
node tools/minestom/inf-search-test.js
python3 -B tools/minestom/short-crate-shots/client.py --inf --plain
python3 -B tools/minestom/short-crate-shots/client.py --inf
python3 -B tools/minestom/short-crate-shots/client.py --plain
python3 -B tools/minestom/short-crate-shots/client.py
```
