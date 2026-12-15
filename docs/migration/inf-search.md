# Craftov Enhancement 本地搜箱模型（#619）

同一个箱子可以给不同玩家显示不同图标。支持本地模型的玩家能看到随帧变化的扫描线，其他玩家照常使用服务器包或原版图标。扫描线只是当前搜索格的提示，动画循环不代表本格的搜索时间。即使箱内只有一件物资，打开时也能看到扫描，揭示时再显示发现提示。

| 画面 | 数据来源 |
| --- | --- |
| 胶带、螺丝、量子处理器 | 物资揭示后，增强模组绘制本地模型 |
| 搜索中、尚未揭示、全部拾取 | 增强模组绘制扫描线、占位格和领取按钮 |
| 其余物资、场景模型 | 沿用服务器包与原版回退 |

## 客户端和服务器的职责

客户端收到 `craftov:hello` 并确认第一个有效状态后，发送一次 `craftov:icons_caps`，版本为单字节 `01`。提前、长度错误或版本不匹配的声明不生效。服务器不会因声明授予比赛资格或增加任何搜箱权限。每次连接重新确认。

服务器只在发往该连接的物品显示副本上替换 `ITEM_MODEL` 命名空间，保留内部物品编号、数量、组件、窗口版本和已选目标。只有六个指定路径使用 `craftov_enhancement`。资源包加载状态的变化不会取消已确认的本地模型。实际的搜索时钟、揭示顺序、全取、共享箱竞争和结算都沿用服务端原有逻辑。尚未揭示的物品不会随占位格发送。

图标在模组内使用独立命名空间。开发人员可用 `python3 client/tools/search_icons.py` 从本项目的绘图代码重新生成六个模型及贴图，需要 Pillow、NumPy 和 PyYAML。发行校验会逐文件比对 25 个图标资源。整合包中该组件使用 `craftov-enhancement` 文件名，保留 Fabric ID `inf_client`，请勿同时安装另一份旧版。

## 1.9.1 物资品质

打开物资箱、背包和仓库时，量子处理器在格子中保留红框，胶带和螺丝钉盒下方显示白色品质条。品质底纹与原版资源包使用同一份颜色和绘制函数，按 `items.yml` 中的品质生成。物品图标仍由增强组件自己绘制，手中与地面上沿用无底色的轮廓。

物资格使用 36×36 的贴图，GUI 缩放系数为 1.125。物品本身占 16×16 个逻辑像素，底纹覆盖外侧一圈。发现提示在物品之后、提示框之前绘制。青色角标按时淡出，底下的品质框持续保留。测试分别核对红框的 68 个边缘像素、普通物资的白色品质条和 28 个临时角标像素。`python3 -B tools/minestom/short-crate-shots/test_plates.py` 可离线比对原版和增强模式的底纹以及所有新生成的模型文件。

## 1.9.0 发现物资提示

打开物资箱后，留意带扫描动画的格子。服务端揭示物资时，原格四角出现亮青色标记，700 毫秒内淡出。标记贴着原版物品格外缘，每条角边长 4 个逻辑像素、宽 1 像素，不覆盖数量或鼠标提示。无需设置快捷键。

仅在已确认的 Craftov 会话中启用。当前窗口要有「全部拾取」模型，并实际显示过该格的扫描图标。服务端发送单格或整页更新后，客户端才会对原格新出现的物资绘制标记。首次打开、关窗重开和翻页都会从当前可见内容开始，单纯移动鼠标或客户端预测的点击不会触发。离开当前子服后原窗口的标记失效。无须额外网络消息。

在 1280×720、缩放 2 和 4、有无服务端资源包的八组原版和增强版实机检查中，第三格从扫描图标变为量子处理器，第四格变为扫描中。1.9.0 在第三格外缘仅改变 28 个逻辑像素，淡出后全部恢复。原版对照未出现临时高亮，带包原版保留物资的常驻品质边框。另用真实 Velocity 在同一连接中往返普通服和 Craftov，验证重新握手及专属按键恢复。共享箱的实际领取另用四个隔离账号核对。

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

复测高亮时，用 `--reveal-scale 2` 或 `--reveal-scale 4` 显式指定缩放。依次运行各场景，避免重新构建正在使用的临时服务端。

```sh
for scale in 2 4; do
    for extra in "" "--inf" "--plain" "--inf --plain"; do
        python3 -B tools/minestom/short-crate-shots/client.py --reveal-scale "$scale" $extra || exit 1
    done
done
```
