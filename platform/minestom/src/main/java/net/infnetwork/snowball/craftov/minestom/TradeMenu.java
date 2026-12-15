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
import java.util.HashMap;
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
    private static final String LEGACY_CONTAINER = "含未知物品的容器将原样入仓，暂时无法穿戴";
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
                    || click.windowId() == panel.getWindowId() && click.stateId() == panel.revision) return;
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
                if (!player.isOnline() || player.isRemoved() || player.getOpenInventory() != panel || panel.retired
                        || !player.getInventory().getCursorItem().isAir()) return;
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
        if (!trade.result().needsCommit()) {
            user.sendMessage(trade.result().message());
            back.run();
            return;
        }
        if (page != null) page.retired = true;
        submit.save(user, trade, () -> {
            if (page != null && user.getOpenInventory() == page && current.apply(user) == p) {
                user.openInventory(new Panel(user, p, page.tab, page.layout.anchor()));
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
        for (ItemRecord item : mail.items) {
            // Malformed attachments must not prevent the owner from opening other letters.
            if (item == null || item.id == null || item.id.isBlank()) lines.add("附件 · 物品记录异常");
            else lines.add("附件 · " + catalog.name(item.id) + " ×" + item.amount);
        }
        if (mail.escrowReviewUid != null) lines.add("附件归属待核对，已暂停领取，请联系管理员");
        else {
            if (warnContainer(mail)) lines.add(LEGACY_CONTAINER);
            lines.add(mail.claimed ? "已读 · Shift 点击删除" : mail.hasAttachments() ? "点击领取全部附件" : "点击标为已读");
        }
        String state = mail.escrowReviewUid != null ? "待核对" : mail.claimed ? "已读" : "未读";
        return icon("craftov:ui/icon_mail", state + " · " + mail.title, lines.toArray(String[]::new))
                .with(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, !mail.claimed);
    }

    private boolean warnContainer(Profile.Mail mail) {
        return !mail.claimed && mail.escrowReviewUid == null && mail.items.stream().anyMatch(i -> i != null && catalog.hasUnknownContents(i));
    }

    private record MailAction(String id, boolean claimed) {}

    private Component title(Player player, Profile p, @Nullable Tab tab, TradePage layout) {
        String counter = layout.pages() == 1 ? "" : " · " + (layout.page() + 1) + "/" + layout.pages();
        if (layout.compact()) {
            String heading = tab == null ? "系统邮件 · 未读 " + Letters.unread(p) : "商人 · " + tab.title;
            return Component.text(heading + counter, NamedTextColor.DARK_GRAY);
        }
        return tab == null ? label("系统邮件 · 未读 " + Letters.unread(p) + counter)
                : equipment.background(player, "trader", label("商人 · " + tab.title + " · " + money(p.money) + counter));
    }

    private final class Panel extends PersonalMenu {
        private final TradeMenu owner = TradeMenu.this;
        private final int revision;
        private final Profile profile;
        private final Map<Integer, ItemRecord> loadout;
        private final List<Profile.Mail> mail;
        private final @Nullable Tab tab;
        private final TradePage layout;
        private final boolean plainCompact;
        private final Map<Integer, MailAction> lettersBySlot = new HashMap<>();
        private final List<String> stock;
        private final @Nullable RepairOffer repair;
        private boolean retired;

        Panel(Player player, Profile p, @Nullable Tab tab, int requested) {
            var products = tab == null ? List.<String>of() : trader.stock(tab);
            var range = new TradePage(StashPage.compactTrade(player), tab == null,
                    tab == null ? p.mail.size() : products.size(), requested);
            super(range.compact() ? InventoryType.SHULKER_BOX : InventoryType.CHEST_6_ROW,
                    TradeMenu.this.title(player, p, tab, range));
            this.revision = WindowRevisions.issue(player, getWindowId(), false);
            this.profile = p;
            this.loadout = p.loadout;
            this.mail = p.mail;
            this.tab = tab;
            this.layout = range;
            // Consult the same per-viewer artwork decision as the full shop, without drawing
            // the six-row background in the short window or maintaining a second pack state.
            this.plainCompact = range.compact() && equipment.background(player, "trader", Component.empty()).equals(Component.empty());
            this.stock = products;
            this.repair = tab == Tab.SERVICE ? repairOffer(player, p, this, () -> {}) : null;
            if (tab == null) drawMail();
            else drawShop();
            drawNavigation();
        }

        private ItemStack control(String id, String name, String... lines) {
            var item = icon("craftov:ui/" + id, name, lines);
            if (!plainCompact) return item;
            String model = switch (id) {
                case "tab_weapon" -> "iron_pickaxe";
                case "tab_ammo" -> "flint";
                case "tab_helmet" -> "iron_helmet";
                case "tab_throwable" -> "snowball";
                case "tab_attachment" -> "spyglass";
                case "tab_service" -> "crafting_table";
                case "icon_freekit" -> "bundle";
                case "icon_sell" -> "sunflower";
                case "icon_repair" -> "anvil";
                case "icon_fill" -> "hopper";
                case "icon_cancel" -> "barrier";
                case "icon_mailbox" -> "ender_chest";
                default -> null;
            };
            return model == null ? item : item.with(DataComponents.ITEM_MODEL, "minecraft:" + model);
        }

        private void drawNavigation() {
            var toggle = ItemStack.builder(Material.CHEST).amount(layout.compact() ? 6 : 3)
                    .customName(Component.text(layout.compact() ? "切换为六行 · 标准" : "切换为三行 · 紧凑",
                            NamedTextColor.AQUA).decoration(TextDecoration.ITALIC, false))
                    .lore(List.of(label("与仓库共用本次连接的选择"))).build();
            setItemStack(layout.toggleSlot(), toggle);
            if (layout.page() > 0) setItemStack(layout.previous(), icon("craftov:ui/arrow_left", "上一页"));
            if (layout.page() + 1 < layout.pages()) setItemStack(layout.next(), icon("craftov:ui/arrow_right", "下一页"));
            if (layout.compact()) {
                var status = "第 " + (layout.page() + 1) + "/" + layout.pages() + " 页";
                setItemStack(16, icon("craftov:ui/icon_value", "余额 " + money(profile.money), status));
            }
        }

        private int service(int slot) {
            if (!layout.compact()) return slot;
            return switch (slot) {
                case 10 -> 1;
                case 12 -> 3;
                case 14 -> 5;
                case 16 -> 10;
                case 22 -> 12;
                case 24 -> 14;
                default -> throw new IllegalArgumentException("Unknown service slot");
            };
        }

        private void drawShop() {
            for (Tab option : Tab.values()) {
                String name = (tab == option ? "▶ " : "") + option.title;
                setItemStack(layout.bar() + option.ordinal(), control("tab_" + option.name().toLowerCase(Locale.ROOT),
                        name, "余额 " + money(profile.money), "点击下方物品询价 · Shift 点击出售整组"));
            }
            if (tab == Tab.SERVICE) {
                long remaining = trader.remaining(profile, System.currentTimeMillis());
                long assets = trader.assets(profile);
                setItemStack(service(10), control("icon_freekit", "免费补给",
                        "战备 " + money(trader.gear(profile)) + " / " + money(trader.maxGear),
                        assets == Long.MAX_VALUE ? "交易行资产暂不可用" : "总资产 " + money(assets) + " / " + money(trader.maxAssets),
                        remaining > 0 ? "剩余冷却 " + Math.ceilDiv(remaining, 1000) + " 秒" : "点击领取 · 补给本身不能变现"));
                setItemStack(service(12), control("icon_mail", "系统邮件", "未读 " + Letters.unread(profile) + " 封"));
                setItemStack(service(14), control("icon_stash", "仓库与配装"));
                setItemStack(service(16), control("icon_upgrade", "仓库与安全箱扩容", "查看价格"));
                setItemStack(service(22), control("icon_sell", "一键出售物资", "仅出售随身物资，不含收藏品"));
                setItemStack(service(24), control("icon_repair", "维修全部护甲", "已穿戴和随身携带的护甲、头盔", repair.hint()));
                return;
            }
            for (int i = 0; i < layout.bar(); i++) {
                int index = layout.index(i);
                if (index < 0) continue;
                String id = stock.get(index);
                String left = "左键购买 ×" + trader.quantity(id, false) + " · " + money(trader.price(id, false));
                String right = "右键购买 ×" + trader.quantity(id, true) + " · " + money(trader.price(id, true));
                setItemStack(i, icon(catalog.model(id), catalog.name(id), left, right, "优先随身，放不下的存入仓库"));
            }
        }

        private void drawMail() {
            for (int slot = 0; slot < layout.bar(); slot++) {
                int index = layout.index(slot);
                if (index < 0) continue;
                var selected = mail.get(mail.size() - 1 - index);
                setItemStack(slot, letter(selected));
                lettersBySlot.put(slot, new MailAction(selected.id, selected.claimed));
            }
            if (mail.isEmpty()) setItemStack(layout.compact() ? 4 : 22, control("icon_mail", "没有系统邮件"));
            int bar = layout.bar();
            setItemStack(bar + 1, control("icon_stash", "返回仓库"));
            String order = "按时间从早到晚，仓库放不下时停止";
            setItemStack(bar + 3, mail.stream().anyMatch(TradeMenu.this::warnContainer)
                    ? control("icon_fill", "全部领取", LEGACY_CONTAINER, order)
                    : control("icon_fill", "全部领取", order));
            setItemStack(bar + 4, control(plainCompact ? "icon_mailbox" : "icon_mail", "暂存箱", "点击查看暂存物品"));
            setItemStack(bar + 5, control("icon_cancel", "删除已读邮件", "保留所有未领取的邮件"));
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
            if (slot == layout.toggleSlot() || slot == layout.previous() || slot == layout.next()) {
                if (shift) return;
                int anchor = layout.anchor();
                if (slot == layout.toggleSlot()) StashPage.compact(player, !layout.compact());
                else anchor = layout.first() + (slot == layout.previous() ? -layout.size() : layout.size());
                player.openInventory(new Panel(player, profile, tab, anchor));
                return;
            }
            if (tab == null) {
                var selected = lettersBySlot.get(slot);
                if (selected != null) {
                    order(player, profile, p -> letters.open(p, selected.id, shift && selected.claimed), this);
                } else if (!shift) switch (slot - layout.bar()) {
                    case 1 -> equipment.open(player, CargoMenu.View.STASH);
                    case 3 -> order(player, profile, letters::claimAll, this);
                    case 4 -> equipment.open(player, CargoMenu.View.MAIL);
                    case 5 -> order(player, profile, letters::clearRead, this);
                }
            } else if (!shift) {
                if (slot >= layout.bar()) player.openInventory(new Panel(player, profile, Tab.values()[slot - layout.bar()], 0));
                else if (tab == Tab.SERVICE) {
                    if (slot == service(10)) order(player, profile, p -> trader.kit(p, System.currentTimeMillis()), this);
                    else if (slot == service(12)) command(player, "mail");
                    else if (slot == service(14)) equipment.open(player, CargoMenu.View.STASH);
                    else if (slot == service(16)) equipment.capacity(player);
                    else if (slot == service(22)) order(player, profile, trader::sellValuables, this);
                    else if (slot == service(24)) repair.click().run();
                } else {
                    int index = layout.index(slot);
                    if (index >= 0) order(player, profile, p -> trader.buy(p, stock.get(index), right), this);
                }
            }
        }
    }
}
