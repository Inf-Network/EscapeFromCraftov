# 准星附近的破坏裂纹（#709）

在带包的原版客户端上，透明方块仍有模型面，破坏进度可以沿这些面绘制黑色裂纹。`PointerSurface.SURFACE` 使用六面全开、`waterlogged=false` 的幽匿脉络。`pack.py` 为这个状态指定无父模型、`elements` 为空的模型，使裂纹没有可绘制的面。模型继续引用包内全透明的 `minecraft:block/sculk_vein` 粒子贴图。

本次导出新增两个文件。

- `assets/minecraft/blockstates/sculk_vein.json` 按面选择模型，保留其余 127 种状态的原版方向、旋转和 UV 锁定，包括含水六面和所有面都关闭时的原版回退。
- `assets/craftov/models/block/pointer_surface.json` 只声明粒子和空几何。全局 `destroy_stage_*`、其他方块、输入处理和 HUD 图形保持原样。

资源包只能按方块状态区分。如果地图放置了同样的干燥六面幽匿脉络，它也会使用空模型。导出器遇到冲突的同名文件、重复定义或覆盖这些路径的叠加层时会报错，以免覆盖其他自定义内容。

## 生成与校验

在工作树根目录准备原包的独立副本 `build/clear-pointer/source.zip`。执行以下命令，默认输出为 `build/minestom/pack/craftov.zip` 和旁边的 `.sha1` 文件。

```sh
python3 tools/minestom/pack.py --source build/clear-pointer/source.zip
python3 tools/minestom/hud_atlas.py
python3 -m unittest discover -s tools/minestom -p 'test_pack.py' -v
python3 tools/minestom/pack.py --source build/minestom/pack/craftov.zip --output build/clear-pointer/reexport.zip
cmp build/minestom/pack/craftov.zip build/clear-pointer/reexport.zip
```

本次用已导出的旧包验证，从 17,183 个条目增加到 17,185 个，原条目的内容全部一致。逐一对照本地 1.21.11、26.1、26.1.1、26.1.2、26.2、26.3 和 26.4 客户端 JAR 的方块状态定义，每个版本仅上述一种状态改变。此项为静态核对。

## 实机复测

使用带新 `hud/atlas.json` 的服务端和匹配 ZIP，确认包加载成功。旧服务端的图集摘要会使图形 HUD 和捕获面停用，可能导致误判。外部托管时也要同步更新包的 SHA‑1。

在 `/cv range` 原机位录制连续输入，逐帧核对准星周围、四角与地面交界处，检查黑色裂纹是否消失，同时确认持续输入、准星变化和界面计数仍正常。另在允许显示方块破坏进度的环境检查普通方块仍有裂纹。拒绝资源包时核对原版回退。
