# Minestom 原版资源包

在这个检出里运行 `python3 tools/minestom/pack.py`。脚本只读 `server/run/plugins/CraftEngine/generated/resource_pack.zip`，支持 `--source` 和 `--output`，无需启动 Paper。默认写入 `build/minestom/pack/craftov.zip` 和纯十六进制的 `craftov.zip.sha1`。

Paper 的 `PackService` 把生成器产物安装到 CraftEngine 与 BetterHud，BetterHud 在 CraftEngine 打包时合入位图、字体和着色器。导出器检查 ZIP、1.21.11 的格式与着色器叠加层、Craftov 资源、HUD 文字、面板、准星和罗盘的字体图集。导出时将根目录的 `rendertype_lines.fsh` 移进 75–96 格式的兼容层，保留 1.21.11、26.1 和 26.2 的原效果。26.3、26.4 使用内置线条着色器。Paper 的合包原件保留。若缺 HUD，请先确认 Paper 的合包流程已经完成。每次重新导出后都要同步发布 ZIP 和更新 SHA-1。

## 接入

将 ZIP 放到客户端可访问的静态 HTTP(S) 地址。外部 URL 模式只发送下载请求。本地 ZIP 模式用 `CRAFTOV_PACK_FILE` 指向导出包，经 PackBridge 转发回环包源。以下示例在仓库根目录执行，地址换成实际的 ZIP 直链。

```sh
export CRAFTOV_PACK_URL='https://example.org/craftov.zip'
export CRAFTOV_PACK_SHA1="$(cat build/minestom/pack/craftov.zip.sha1)"
```

外部 URL 默认使用原版菜单按钮。用与服务端同版本的导出器校验 ZIP，核对输出中的 `CRAFTOV_PACK_COMPACT_V1_SHA1`。仅在这行非空时，把它的值作为独立的环境变量一并配置。缺少声明或与当前 `CRAFTOV_PACK_SHA1` 不一致时，图形菜单保持文字和按钮。更换资源包或服务端面板后重新校验，清除过期声明。详见[奖励页兼容说明](../../docs/migration/reward-ui.md#如何确认兼容)。

`craftov.pack.url`、`craftov.pack.sha1`、`craftov.pack.compact_v1_sha1` 和 `craftov.pack.required` 这四个 JVM 系统属性优先于相应的环境变量。URL 和 SHA-1 都不填时不发包。填了其中一项就要提供完整有效的配置，否则初始化时报错。默认允许拒绝，显式设置 `CRAFTOV_PACK_REQUIRED=true` 时 Minestom 会断开未能加载的客户端。

全服共用一个 `new PackService()`。首次出生调用 `packs.join(player)`，断开连接调用 `packs.quit(player)`。`packs.enabled()` 表示已配置，`packs.status(player)` 返回 `Optional<ResourcePackStatus>`，首个回执之前和离线后为空。控制台记录每次请求的终态。

```java
player.sendActionBar(packs.hud(player, Component.text(hud, NamedTextColor.GOLD)));
```

每次刷新传入普通文本。只有本次连接对本包回报 `SUCCESSFULLY_LOADED` 时，`packs.loaded(player)` 才为真，`hud` 才应用 `craftov:text`。`ACCEPTED`、`DOWNLOADED`、拒绝和失败都保留原版显示。回执来自客户端，仅用于显示选择。使用匹配的服务器包时，独立服可直接绘制[局内图形 HUD](../../docs/migration/vanilla-hud.md)，无需加载 Paper 插件。

## 同步图形 HUD

导出器会在 BetterHud 的文字着色器中添加窄屏避让。重新导出后，运行 `python3 tools/minestom/hud_atlas.py`（需要 Pillow）从成品 ZIP 提取图片、字体宽度和摘要，再构建服务端。提交图集变化前应对照当前字体的坐标、罗盘和客户端截图。发行校验会对比 JAR 中的图集和实际 ZIP。外部托管同样需要使用完全一致的导出文件。
