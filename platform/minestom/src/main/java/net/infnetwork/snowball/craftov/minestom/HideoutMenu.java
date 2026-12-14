package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.economy.Capacity;
import net.infnetwork.snowball.craftov.economy.HideoutTable;
import net.infnetwork.snowball.craftov.economy.HideoutTable.Cost;
import net.infnetwork.snowball.craftov.economy.HideoutTable.Facility;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.trader.Hideout;
import net.infnetwork.snowball.craftov.minestom.trader.Trade;
import net.infnetwork.snowball.craftov.minestom.trader.Trader.Result;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.minestom.server.entity.Player;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import static net.infnetwork.snowball.craftov.minestom.trader.Trader.money;

/** One-use terminal actions. Every quote expires with its lobby inventory or profile session. */
final class HideoutMenu {
    private final CargoMenu equipment;
    private final Accounts accounts;
    private final LootCatalog catalog;
    private final TerminalMenu terminal;
    private final Function<Player, @Nullable Cargo> editable;
    private final TradeMenu.Submit submit;
    private final Hideout rules;

    HideoutMenu(CargoMenu equipment, Accounts accounts, LootCatalog catalog, TerminalMenu terminal,
                Function<Player, @Nullable Cargo> editable, TradeMenu.Submit submit) {
        this.equipment = equipment;
        this.accounts = accounts;
        this.catalog = catalog;
        this.terminal = terminal;
        this.editable = editable;
        this.submit = submit;
        rules = new Hideout(catalog);
    }

    void open(Player player) { show(player, null, false); }
    void capacity(Player player) { show(player, null, true); }

    private void show(Player player, @Nullable Facility facility, boolean expansion) {
        var cargo = editable.apply(player);
        var p = accounts.lobbyProfile(player.getUuid());
        if (cargo == null || cargo.inRaid() || p == null) {
            player.sendMessage("请回到大厅并等待当前操作结束。");
            return;
        }
        Runnable refresh = () -> show(player, facility, expansion);
        String title = expansion ? "仓库与安全箱扩容" : facility == null ? "藏身处" : facility.name();
        var page = new TerminalDialog(null, title + " · " + money(p.money));
        long now = System.currentTimeMillis();
        if (expansion) expansions(player, p, page, refresh);
        else if (facility != null) detail(player, p, page, facility, now, refresh);
        else {
            var lines = new ArrayList<String>();
            for (var f : HideoutTable.FACILITIES) {
                lines.add(f.name() + " Lv." + Hideout.level(p, f.id()) + " · " + status(p, f, now));
                page.button(f.name(), f.blurb(), () -> show(player, f, false));
            }
            page.rows("facilities", lines);
            page.button("扩容", "查看仓库与安全箱价格", () -> capacity(player));
            page.button("暂存箱", "领取制作成品", () -> equipment.open(player, CargoMenu.View.MAIL));
        }
        boolean main = facility == null && !expansion;
        terminal.show(player, page, main ? "‹ 返回终端" : "‹ 藏身处", () -> {
            if (main) terminal.main(player);
            else open(player);
        }, () -> editable.apply(player) == cargo && accounts.lobbyProfile(player.getUuid()) == p
                && player.getOpenInventory() == null);
    }

    private String status(Profile p, Facility f, long now) {
        if (f.id().equals("intel")) return money(rules.rate(p)) + "/小时 · 可领 " + money(rules.pending(p, now));
        if (f.recipes().isEmpty()) return f.blurb();
        var job = p.crafts.get(f.id());
        if (job == null) return Hideout.level(p, f.id()) == 0 ? "未建造" : "空闲";
        var r = HideoutTable.recipe(f, job.recipe);
        if (r == null || job.endsAt <= 0) return "生产记录异常，已保留";
        return catalog.name(r.output()) + " ×" + r.amount() + (job.endsAt <= now ? " · 可领取"
                : " · 剩余 " + Math.ceilDiv(job.endsAt - now, 1000) + " 秒");
    }

    private String cost(Profile p, Cost cost) {
        StringBuilder text = new StringBuilder(money(cost.money()));
        cost.items().forEach((id, count) -> text.append(" · ").append(catalog.name(id)).append(" ")
                .append(Hideout.have(p, id)).append('/').append(count));
        return text.toString();
    }

    private void detail(Player player, Profile p, TerminalDialog page, Facility f, long now, Runnable refresh) {
        int level = Hideout.level(p, f.id());
        var lines = new ArrayList<String>();
        lines.add("Lv." + level + " · " + status(p, f, now));
        if (level >= 0 && level < f.maxLevel()) {
            String price = cost(p, f.upgrades().get(level));
            lines.add("升级至 Lv." + (level + 1) + " · " + price);
            if (!f.id().equals("generator") && Hideout.level(p, "generator") <= level) lines.add("需要发电机 Lv." + (level + 1));
            page.button(level == 0 ? "建造" : "升级", price,
                    () -> edit(player, p, d -> rules.upgrade(d, f, System.currentTimeMillis()), refresh));
        } else lines.add("已达最高等级");
        if (f.id().equals("intel")) {
            lines.add(f.blurb());
            page.button("领取情报收益", "按领取时刻结算", () -> edit(player, p, d -> rules.claim(d, System.currentTimeMillis()), refresh));
        } else if (p.crafts.containsKey(f.id())) {
            page.button("领取成品", "完成后存入暂存箱", () -> edit(player, p, d -> rules.collect(d, f, System.currentTimeMillis()), refresh));
        } else if (!f.recipes().isEmpty()) {
            lines.add("材料显示为持有量/需求量，先扣仓库再扣随身物资。");
            for (var r : f.recipes()) {
                String label = catalog.name(r.output()) + " ×" + r.amount();
                String hint = "Lv." + r.level() + " · " + r.minutes() + " 分钟 · " + cost(p, r.cost());
                page.button(label, hint, () -> edit(player, p, d -> rules.start(d, f, r.id(), System.currentTimeMillis()), refresh));
            }
        }
        page.rows("facility", lines);
        page.button("刷新", "重新查看当前进度", refresh);
    }

    private void expansions(Player player, Profile p, TerminalDialog page, Runnable refresh) {
        boolean stash = p.stashCapacity >= 120 && p.stashCapacity <= Capacity.MAX_STASH - Capacity.STASH_STEP;
        boolean secure = p.secureTier >= 1 && p.secureTier < Capacity.MAX_TIER;
        String stashPrice = stash ? money(Capacity.stashPrice(p.stashCapacity)) : "已达上限";
        String securePrice = secure ? money(Capacity.securePrice(p.secureTier + 1)) : "已达上限";
        page.rows("capacity", List.of("仓库 " + p.stashCapacity + " 格 · " + stashPrice,
                "安全箱 " + Capacity.secureSlots(p.secureTier) + " 格 · " + securePrice));
        if (stash) page.button("仓库扩容 +30", stashPrice, () -> edit(player, p, d -> Hideout.expand(d, false), refresh));
        if (secure) page.button("安全箱升级 +2", securePrice, () -> edit(player, p, d -> Hideout.expand(d, true), refresh));
    }

    private void edit(Player player, Profile p, Function<Profile, Result> change, Runnable refresh) {
        try {
            var trade = new Trade(p, change);
            if (trade.result().changed()) submit.save(player, trade, refresh);
            else {
                player.sendMessage(trade.result().message());
                refresh.run();
            }
        } catch (ArithmeticException error) {
            player.sendMessage("数值超出范围，操作已取消。");
        }
    }
}
