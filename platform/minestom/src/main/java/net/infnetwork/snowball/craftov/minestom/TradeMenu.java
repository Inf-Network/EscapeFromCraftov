package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.trader.Letters;
import net.infnetwork.snowball.craftov.minestom.trader.Trade;
import net.infnetwork.snowball.craftov.minestom.trader.Trader;
import net.infnetwork.snowball.craftov.minestom.trader.Trader.Tab;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.minestom.server.MinecraftServer;
import net.minestom.server.component.DataComponents;
import net.minestom.server.entity.Player;
import net.minestom.server.event.inventory.InventoryPreClickEvent;
import net.minestom.server.event.player.PlayerPacketEvent;
import net.minestom.server.inventory.InventoryType;
import net.minestom.server.inventory.click.Click;
import net.minestom.server.item.ItemStack;
import net.minestom.server.item.Material;
import net.minestom.server.network.packet.client.play.ClientClickWindowPacket;
import net.minestom.server.network.packet.server.play.SetSlotPacket;
import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.UUID;
import java.util.function.ToLongFunction;

import static net.infnetwork.snowball.craftov.minestom.trader.Trader.money;

/** Private lobby windows. A successful edit retires the whole snapshot before queuing the write. */
final class TradeMenu {
    @FunctionalInterface
    interface Submit { void save(Player player, Trade trade, Runnable redraw); }

    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault());
    private static final int PAGE = 45;
    private final LootCatalog catalog;
    private final Trader trader;
    private final Letters letters;
    private final CargoMenu equipment;
    private final Function<Player, @Nullable Profile> current;
    private final Submit submit;

    TradeMenu(LootCatalog catalog, CargoMenu equipment, Function<Player, @Nullable Profile> current, Submit submit) {
        this(catalog, equipment, current, submit, ignored -> 0);
    }

    TradeMenu(LootCatalog catalog, CargoMenu equipment, Function<Player, @Nullable Profile> current, Submit submit,
              ToLongFunction<UUID> listed) {
        this.catalog = catalog;
        this.trader = new Trader(catalog, listed);
        this.letters = new Letters(catalog);
        this.equipment = equipment;
        this.current = current;
        this.submit = submit;
    }

    boolean owns(Player player) {
        return player.getOpenInventory() instanceof Panel panel && panel.owner == this;
    }

    void install() {
        // A late stash click can hit a purchase or claim after the window ID wraps.
        // Check the wire revision before Minestom reduces the action to a slot number.
        MinecraftServer.getGlobalEventHandler().addListener(PlayerPacketEvent.class, event -> {
            if (!(event.getPacket() instanceof ClientClickWindowPacket click)) return;
            Player player = event.getPlayer();
            if (!(player.getOpenInventory() instanceof Panel panel) || panel.owner != this
                    || click.windowId() != panel.getWindowId() || click.stateId() == panel.revision) return;
            event.setCancelled(true);
            Server.next(() -> {
                if (player.isOnline() && player.getOpenInventory() == panel && !panel.retired) panel.update(player);
            });
        });
        MinecraftServer.getGlobalEventHandler().addListener(InventoryPreClickEvent.class, event -> {
            var player = event.getPlayer();
            if (!(player.getOpenInventory() instanceof Panel panel) || panel.owner != this) return;
            event.setCancelled(true);
            Click click = event.getClick();
            boolean shift = click instanceof Click.LeftShift || click instanceof Click.RightShift;
            if (!shift && !(click instanceof Click.Left || click instanceof Click.Right)) return;
            boolean bottom = event.getInventory() == player.getInventory();
            if (!bottom && event.getInventory() != panel) return;
            Server.next(() -> {
                if (player.getOpenInventory() != panel || panel.retired || !player.getInventory().getCursorItem().isAir()) return;
                Profile p = current.apply(player);
                if (p != panel.profile || p.loadout != panel.loadout || p.mail != panel.mail) return;
                panel.click(player, click.slot(), bottom, shift, click instanceof Click.Right);
            });
        });
    }

    void command(Player player, String command) {
        Profile p = current.apply(player);
        if (p == null) {
            player.sendMessage("请回到大厅并等待当前操作结束。");
            return;
        }
        equipment.close(player);
        switch (command) {
            case "kit" -> order(player, p, actor -> trader.kit(actor, System.currentTimeMillis()), null);
            case "mail" -> player.openInventory(new Panel(player, p, null, 0));
            case "trader" -> player.openInventory(new Panel(player, p, Tab.WEAPON, 0));
            default -> throw new IllegalArgumentException(command);
        }
    }

    private record RepairOffer(String hint, Runnable click) {}

    void repairTile(Player player, TerminalDialog page, Runnable back) {
        Profile p = current.apply(player);
        if (p == null) return;
        var offer = repairOffer(player, p, null, back);
        page.tile("repair", "一键维修", "normal", offer.hint(), offer.click());
    }

    private RepairOffer repairOffer(Player player, Profile owner, @Nullable Panel panel, Runnable back) {
        var loadout = owner.loadout;
        Trader.RepairQuote quote;
        try {
            quote = trader.repairQuote(owner);
        } catch (ArithmeticException invalid) {
            String error = "护甲耐久或费用异常，无法维修。";
            return new RepairOffer(error, () -> player.sendMessage(error));
        }
        return new RepairOffer(quote.description(), () -> {
            if (current.apply(player) != owner || owner.loadout != loadout) {
                player.sendMessage("配装已变化，请重新查看维修报价。");
                return;
            }
            order(player, owner, draft -> trader.repair(draft, quote), panel, back);
        });
    }

    private void order(Player user, Profile p, Function<Profile, Trader.Result> action, @Nullable Panel page) {
        order(user, p, action, page, () -> {});
    }

    private void order(Player user, Profile p, Function<Profile, Trader.Result> action, @Nullable Panel page,
                       Runnable back) {
        Trade trade;
        try {
            trade = new Trade(p, action);
        } catch (ArithmeticException invalid) {
            user.sendMessage("金额或数量超出范围，操作已取消。");
            return;
        }
        if (!trade.result().changed()) {
            user.sendMessage(trade.result().message());
            back.run();
            return;
        }
        if (page != null) page.retired = true;
        submit.save(user, trade, () -> {
            if (page != null && user.getOpenInventory() == page && current.apply(user) == p) {
                user.openInventory(new Panel(user, p, page.tab, page.page));
            }
            back.run();
        });
    }

    private static Component label(String text) {
        return Component.text(text, NamedTextColor.GOLD).decoration(TextDecoration.ITALIC, false);
    }

    private static ItemStack icon(String model, String name, String... description) {
        List<Component> lore = new ArrayList<>();
        for (String line : description) {
            lore.add(Component.text(line, NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false));
        }
        return ItemStack.builder(Material.PAPER).set(DataComponents.ITEM_MODEL, model).customName(label(name)).lore(lore).build();
    }

    private ItemStack letter(Profile.Mail mail) {
        List<String> lines = new ArrayList<>();
        lines.add(WHEN.format(Instant.ofEpochMilli(mail.time)));
        lines.addAll(mail.body.lines().toList());
        if (mail.money > 0) lines.add("附件 · " + money(mail.money));
        for (ItemRecord item : mail.items) lines.add("附件 · " + catalog.name(item.id) + " ×" + item.amount);
        lines.add(mail.claimed ? "已读 · Shift 点击删除" : mail.hasAttachments() ? "点击领取全部附件" : "点击标为已读");
        return icon("craftov:ui/icon_mail", (mail.claimed ? "已读 · " : "未读 · ") + mail.title, lines.toArray(String[]::new))
                .with(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, !mail.claimed);
    }

    private final class Panel extends PersonalMenu {
        private final TradeMenu owner = TradeMenu.this;
        private final int revision;
        private final Profile profile;
        private final Map<Integer, ItemRecord> loadout;
        private final List<Profile.Mail> mail;
        private final @Nullable Tab tab;
        private final int page;
        private final List<String> stock;
        private final @Nullable RepairOffer repair;
        private boolean retired;

        Panel(Player player, Profile p, @Nullable Tab tab, int requested) {
            super(InventoryType.CHEST_6_ROW, tab == null ? label("系统邮件 · 未读 " + Letters.unread(p))
                    : equipment.background(player, "trader", label("商人 · " + tab.title + " · " + money(p.money))));
            this.revision = WindowRevisions.issue(player, getWindowId(), false);
            this.profile = p;
            this.loadout = p.loadout;
            this.mail = p.mail;
            this.tab = tab;
            this.page = Math.clamp(requested, 0, Math.max(0, Math.ceilDiv(mail.size(), PAGE) - 1));
            this.stock = tab == null ? List.of() : trader.stock(tab);
            this.repair = tab == Tab.SERVICE ? repairOffer(player, p, this, () -> {}) : null;
            if (tab == null) drawMail();
            else drawShop();
        }

        private void drawShop() {
            for (Tab option : Tab.values()) {
                String name = (tab == option ? "▶ " : "") + option.title;
                setItemStack(45 + option.ordinal(), icon("craftov:ui/tab_" + option.name().toLowerCase(Locale.ROOT),
                        name, "余额 " + money(profile.money), "点击下方物品询价 · Shift 点击出售整组"));
            }
            if (tab == Tab.SERVICE) {
                long remaining = trader.remaining(profile, System.currentTimeMillis());
                long assets = trader.assets(profile);
                setItemStack(10, icon("craftov:ui/icon_freekit", "免费补给",
                        "战备 " + money(trader.gear(profile)) + " / " + money(trader.maxGear),
                        assets == Long.MAX_VALUE ? "交易行资产暂不可用" : "总资产 " + money(assets) + " / " + money(trader.maxAssets),
                        remaining > 0 ? "剩余冷却 " + Math.ceilDiv(remaining, 1000) + " 秒" : "点击领取 · 补给本身不能变现"));
                setItemStack(12, icon("craftov:ui/icon_mail", "系统邮件", "未读 " + Letters.unread(profile) + " 封"));
                setItemStack(14, icon("craftov:ui/icon_stash", "仓库与配装"));
                setItemStack(16, icon("craftov:ui/icon_upgrade", "仓库与安全箱扩容", "查看价格"));
                setItemStack(22, icon("craftov:ui/icon_sell", "一键出售物资", "仅出售随身物资，不含收藏品"));
                setItemStack(24, icon("craftov:ui/icon_repair", "维修全部护甲", "已穿戴和随身携带的护甲、头盔", repair.hint()));
                return;
            }
            for (int i = 0; i < Math.min(PAGE, stock.size()); i++) {
                String id = stock.get(i);
                String left = "左键购买 ×" + trader.quantity(id, false) + " · " + money(trader.price(id, false));
                String right = "右键购买 ×" + trader.quantity(id, true) + " · " + money(trader.price(id, true));
                setItemStack(i, icon(catalog.model(id), catalog.name(id), left, right, "优先随身，放不下的存入仓库"));
            }
        }

        private void drawMail() {
            for (int i = 0; i < PAGE && page * PAGE + i < mail.size(); i++) {
                setItemStack(i, letter(mail.get(mail.size() - 1 - page * PAGE - i)));
            }
            if (mail.isEmpty()) setItemStack(22, icon("craftov:ui/icon_mail", "没有系统邮件"));
            if (page > 0) setItemStack(45, icon("craftov:ui/arrow_left", "上一页"));
            if ((page + 1) * PAGE < mail.size()) setItemStack(53, icon("craftov:ui/arrow_right", "下一页"));
            setItemStack(46, icon("craftov:ui/icon_stash", "返回仓库"));
            setItemStack(48, icon("craftov:ui/icon_fill", "全部领取", "按时间从早到晚，仓库放不下时停止"));
            setItemStack(49, icon("craftov:ui/icon_mail", "暂存箱", "点击查看暂存物品"));
            setItemStack(50, icon("craftov:ui/icon_cancel", "删除已读邮件", "保留所有未领取的邮件"));
        }

        @Override public void update(Player player) { CargoMenu.syncWindow(this, player, revision); }

        @Override public void sendSlotRefresh(int slot, ItemStack item) {
            sendPacketToViewers(new SetSlotPacket(getWindowId(), revision, (short) slot, item));
        }

        void click(Player player, int slot, boolean bottom, boolean shift, boolean right) {
            if (slot < 0) return;
            if (bottom) {
                if (tab == null || slot >= Cargo.PACK || slot == Cargo.KNIFE || slot == Cargo.TERMINAL) return;
                ItemRecord item = loadout.get(slot);
                if (item == null) return;
                if (!shift) player.sendMessage("商人收购价 " + money(trader.quote(item)) + " · Shift 点击出售整组");
                else order(player, profile, p -> trader.sell(p, slot), this);
                return;
            }
            if (slot >= getSize() || getItemStack(slot).isAir()) return;
            if (tab == null) {
                if (slot < PAGE && page * PAGE + slot < mail.size()) {
                    var selected = mail.get(mail.size() - 1 - page * PAGE - slot);
                    order(player, profile, p -> letters.open(p, selected.id, shift && selected.claimed), this);
                } else if (!shift) switch (slot) {
                    case 45, 53 -> player.openInventory(new Panel(player, profile, null, page + (slot == 45 ? -1 : 1)));
                    case 46 -> equipment.open(player, CargoMenu.View.STASH);
                    case 48 -> order(player, profile, letters::claimAll, this);
                    case 49 -> equipment.open(player, CargoMenu.View.MAIL);
                    case 50 -> order(player, profile, letters::clearRead, this);
                }
            } else if (!shift) {
                if (slot >= 45) player.openInventory(new Panel(player, profile, Tab.values()[slot - 45], 0));
                else if (tab == Tab.SERVICE) switch (slot) {
                    case 10 -> order(player, profile, p -> trader.kit(p, System.currentTimeMillis()), this);
                    case 12 -> command(player, "mail");
                    case 14 -> equipment.open(player, CargoMenu.View.STASH);
                    case 16 -> equipment.capacity(player);
                    case 22 -> order(player, profile, trader::sellValuables, this);
                    case 24 -> repair.click().run();
                } else if (slot < stock.size()) order(player, profile, p -> trader.buy(p, stock.get(slot), right), this);
            }
        }
    }
}
