package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.minestom.cosmetic.Looks;
import net.infnetwork.snowball.craftov.minestom.cosmetic.Presets;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.trader.Trade;
import net.infnetwork.snowball.craftov.minestom.trader.Trader;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.minestom.server.entity.Player;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

/** Lobby-only profile actions. The confirmation belongs to one rendered page and expires with it. */
final class CosmeticMenu {
    private final Looks looks = Looks.STANDARD;
    private final TerminalMenu terminal;
    private final LootCatalog catalog;
    private final Presets plans;
    private final Function<Player, @Nullable Profile> current;
    private final TradeMenu.Submit submit;
    private final LookPreview preview;

    CosmeticMenu(TerminalMenu terminal, LootCatalog catalog, Function<Player, @Nullable Profile> current,
                 TradeMenu.Submit submit, LookPreview preview) {
        this.terminal = terminal;
        this.catalog = catalog;
        this.current = current;
        this.submit = submit;
        this.preview = preview;
        plans = new Presets(catalog, new Trader(catalog));
    }

    void open(Player player, boolean presets) {
        Profile p = current.apply(player);
        if (p == null) {
            player.sendMessage("请在大厅未排队时使用配装方案和外观。");
            return;
        }
        if (presets) presets(player, p);
        else forms(player, p, looks.selected(p));
    }

    private void show(Player player, Profile p, TerminalDialog page, Runnable back) {
        var stash = p.stash;
        var loadout = p.loadout;
        terminal.show(player, page, "返回", back, () -> current.apply(player) == p && player.getOpenInventory() == null
                && stash == p.stash && loadout == p.loadout);
    }

    private void edit(Player player, Profile p, Function<Profile, Trader.Result> action, Runnable redraw) {
        if (current.apply(player) != p) return;
        var trade = new Trade(p, action);
        if (!trade.result().changed()) {
            player.sendMessage(trade.result().message());
            redraw.run();
        } else submit.save(player, trade, redraw);
    }

    private void confirm(Player player, Profile p, String title, String price, Runnable action, Runnable back) {
        var page = new TerminalDialog(null, title);
        long start = System.nanoTime();
        page.rows("cost", List.of(price, "请在 5 秒内确认，购买后不可退款。"));
        page.button("确认购买", price, () -> {
            if (System.nanoTime() - start < 5_000_000_000L) action.run();
            else {
                player.sendMessage("确认已过期，未扣款。");
                back.run();
            }
        });
        show(player, p, page, back);
    }

    private void forms(Player player, Profile p, String form) {
        if (current.apply(player) != p) return;
        var page = new TerminalDialog(null, "外观 · " + catalog.name(form));
        Runnable redraw = () -> forms(player, p, form);
        boolean owned = looks.owns(p, form);
        var worn = looks.worn(p, form);
        String access = looks.ownAll() ? "全部外观已拥有，可自由切换" : looks.open() ? "点券商店已开放" : "点券商店暂未开放";
        if (preview.available(player)) {
            page.headerButton("预览检视", "仅本人可见，不购买或装备", () -> previews(player, p, form, redraw));
        }
        page.rows("balance", List.of("点券 " + p.points, "当前使用 · " + looks.display(p, catalog).title(), access));
        for (String id : looks.forms()) {
            String state = looks.owns(p, id) ? "已解锁" : looks.price(id);
            page.button((form.equals(id) ? "✔ " : "") + catalog.name(id), state, () -> forms(player, p, id));
        }
        if (!owned) {
            String price = looks.price(form);
            if (looks.open() && looks.points(form) > 0) {
                page.button("解锁外观", price, () -> confirm(player, p, "解锁 · " + catalog.name(form), price,
                        () -> edit(player, p, draft -> looks.unlock(draft, form), redraw), redraw));
            } else page.rows("locked", List.of("未解锁 · " + price));
        } else if (!form.equals(looks.selected(p))) {
            page.button("使用此外观", catalog.name(form), () -> edit(player, p, draft -> looks.select(draft, form), redraw));
        }
        page.button("默认外观", "恢复原配色", () -> edit(player, p, draft -> looks.wear(draft, form, null), redraw));
        for (var skin : looks.cards(form)) {
            boolean available = looks.owns(p, skin);
            String state = worn == skin ? "已装备" : available ? "已拥有" : skin.price();
            page.preview(skin.model(), skin.title() + " · " + state, skin.lore());
            page.button(skin.title(), state, () -> {
                Runnable apply = () -> edit(player, p, draft -> looks.wear(draft, form, skin.id()), redraw);
                if (owned && !available && looks.open() && skin.points() > 0) {
                    confirm(player, p, "购买 · " + skin.title(), skin.price(), apply, redraw);
                } else apply.run();
            });
        }
        show(player, p, page, () -> terminal.main(player));
    }

    private void previews(Player player, Profile p, String form, Runnable back) {
        var page = new TerminalDialog(null, "预览检视 · " + catalog.name(form));
        page.rows("help", List.of("播放一次后返回，不扣点券。切换格位可结束预览。"));
        BooleanSupplier valid = () -> current.apply(player) == p && !terminal.showing(player);
        page.button("默认外观", catalog.name(form), () -> preview.start(player, catalog.model(form), catalog.name(form), valid, back));
        for (var skin : looks.cards(form)) {
            page.button(skin.title(), skin.lore(), () -> preview.start(player, skin.model(), skin.title(), valid, back));
        }
        show(player, p, page, back);
    }

    private void presets(Player player, Profile p) {
        if (current.apply(player) != p) return;
        var page = new TerminalDialog(null, "配装方案");
        Runnable redraw = () -> presets(player, p);
        page.rows("hint", List.of("每格先取首组库存，整组缺货时才向商人购买。", "安全箱和第 3 格外观保持不变。"));
        for (int i = 0; i < Presets.MAX; i++) {
            int slot = i;
            // Paper profiles store a dense list. Only its next index can be appended.
            if (slot == p.presets.size()) {
                page.button("空方案 " + (slot + 1), "保存当前配装", () -> edit(player, p, draft -> plans.capture(draft, slot), redraw));
                break;
            }
            var saved = p.presets.get(i);
            page.button(saved.name, "查看方案", () -> {
                var details = new TerminalDialog(null, "配装方案 · " + saved.name);
                var lines = new ArrayList<String>();
                new TreeMap<>(saved.slots).forEach((cell, id) -> {
                    if (id != null && lines.size() < 12) lines.add(catalog.name(id) + " ×" + saved.amounts.getOrDefault(cell, 1));
                });
                if (saved.slots.size() > 12) lines.add("……");
                lines.add("商人有售部分全部购买约 " + Trader.money(plans.estimate(saved)));
                var quote = plans.preview(p, slot);
                lines.add("本次预计花费 " + Trader.money(quote.cost()));
                lines.addAll(quote.shortages());
                details.rows("details", lines);
                details.button("一键配装", "优先使用库存", () -> edit(player, p, draft -> plans.apply(draft, slot, quote), redraw));
                details.button("覆盖保存", "以当前配装替换", () -> edit(player, p, draft -> plans.capture(draft, slot), redraw));
                details.button("删除方案", "只删除方案记录", () -> edit(player, p, draft -> plans.delete(draft, slot), redraw));
                show(player, p, details, redraw);
            });
        }
        show(player, p, page, () -> terminal.main(player));
    }
}
