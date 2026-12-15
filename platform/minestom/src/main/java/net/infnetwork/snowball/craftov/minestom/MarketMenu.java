package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog.Category;
import net.infnetwork.snowball.craftov.minestom.market.MarketPreview;
import net.infnetwork.snowball.craftov.minestom.market.MarketRules;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.infnetwork.snowball.craftov.storage.MarketBook;
import net.infnetwork.snowball.craftov.storage.MarketBook.Listing;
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
import net.minestom.server.tag.Tag;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;

import static net.infnetwork.snowball.craftov.minestom.trader.Trader.money;

/** Snapshot windows for the shared market. Every mutation rechecks the durable listing or stash record. */
final class MarketMenu {
    private static final Category[] TABS = {null, Category.WEAPON, Category.AMMO, Category.ARMOR,
            Category.HELMET, Category.MEDICAL, Category.VALUABLE, Category.COLLECTIBLE};
    private static final String[] LABELS = {"全部", "主装备", "弹药", "护甲", "头盔", "医疗", "物资", "收藏品"};
    // Player tags belong to a connection. Closing a screen keeps the choice, reconnecting resets it.
    private static final Tag<Boolean> COMPACT = Tag.Transient("craftov:compact_market");
    private static final String[] TAB_ICONS = {"tab_all", "tab_weapon", "tab_ammo", "tab_armor",
            "tab_helmet", "tab_medical", "tab_loot", "icon_collection"};
    private record Browse(int tab, String query, int anchor) {}
    private static final Browse ALL = new Browse(0, "", 0);

    // Use absolute entry offsets, so switching layouts keeps the same group in view.
    record Slice(int start, int capacity, int pages) {
        static Slice of(int count, int anchor, boolean compact) {
            int capacity = compact ? 9 : 36;
            int pages = Math.max(1, Math.ceilDiv(count, capacity));
            int current = Math.clamp(anchor / capacity, 0, pages - 1);
            return new Slice(current * capacity, capacity, pages);
        }
    }
    private static boolean compact(Player player) { return TerminalLayout.compact(player, player.getTag(COMPACT)); }
    static void autoRows(Player player) { player.removeTag(COMPACT); }
    static void compact(Player player, boolean value) { player.setTag(COMPACT, value); }

    // Long searches keep their full query in the text input. Bound only the title drawn
    // on the light 176 px shulker background, reserving room for the page counter.
    static String compactTitle(String title, Slice slice) {
        String suffix = slice.pages() > 1 ? "  " + (slice.start() / slice.capacity() + 1) + "/" + slice.pages() : "";
        int limit = Math.max(5, 17 - suffix.length());
        if (title.codePointCount(0, title.length()) > limit) {
            title = title.substring(0, title.offsetByCodePoints(0, limit - 1)) + "…";
        }
        return title + suffix;
    }

    private final Game game;
    private final LootCatalog catalog;
    private final MarketRules rules;
    private final MarketSearch searchInput = new MarketSearch();
    private MarketBook book;
    private final boolean disabled;

    MarketMenu(Game game, LootCatalog catalog, CompletableFuture<MarketBook> loaded) {
        this.game = game;
        this.catalog = catalog;
        this.rules = new MarketRules(catalog);
        // A corrupt book disables market activity without replacing a seller's escrow. A
        // pending journal is stricter: ProfileStore has to recover it before opening at all.
        try {
            book = loaded.join();
        } catch (CompletionException error) {
            System.getLogger(MarketMenu.class.getName()).log(System.Logger.Level.ERROR,
                    "Market closed: repair market.json before restart", error);
        }
        disabled = book == null;
    }

    long listedValue(UUID id) { return disabled ? Long.MAX_VALUE : rules.listedValue(book, id); }

    void install() {
        searchInput.install();
        // A recycled container ID can put a different listing under an old click. Check
        // the version before Minestom converts the packet to a slot-only click event.
        MinecraftServer.getGlobalEventHandler().addListener(PlayerPacketEvent.class, event -> {
            if (!(event.getPacket() instanceof ClientClickWindowPacket packet)) return;
            Player player = event.getPlayer();
            if (!(player.getOpenInventory() instanceof Page page) || page.owner != this
                    || packet.windowId() == page.getWindowId() && packet.stateId() == page.revision) return;
            event.setCancelled(true);
            Server.next(() -> {
                if (player.isOnline() && player.getOpenInventory() == page) page.update(player);
            });
        });
        MinecraftServer.getGlobalEventHandler().addListener(InventoryPreClickEvent.class, event -> {
            Player player = event.getPlayer();
            if (!(player.getOpenInventory() instanceof Page page) || page.owner != this) return;
            event.setCancelled(true);
            Click click = event.getClick();
            if (event.getInventory() != page || !(click instanceof Click.Left || click instanceof Click.Right)) return;
            Server.next(() -> {
                if (player.getOpenInventory() != page || page.used || !player.getInventory().getCursorItem().isAir()) return;
                if (game.lobbyEditor(player) != page.actor || page.actor.stash != page.stash
                        || page.target != null && !page.target.matches(page.actor)) {
                    if (page.target != null) player.sendMessage("仓库物品已变化，请重新选择。");
                    close(player);
                    return;
                }
                Runnable action = page.buttons.get(click.slot());
                if (action == null) return;
                page.used = true;
                action.run();
            });
        });
    }

    void close(Player player) {
        searchInput.dismiss(player);
        if (player.getOpenInventory() instanceof Page page && page.owner == this) player.closeInventory();
    }

    void command(Player player, String[] args) {
        if (disabled) {
            player.sendMessage("交易行暂停开放，数据读取失败。");
            return;
        }
        Profile actor = game.lobbyEditor(player);
        if (actor == null) {
            player.sendMessage("交易行只在大厅未排队时开放，请等待当前操作完成。");
            return;
        }
        close(player);
        try {
            String sub = args.length < 2 ? "browse" : args[1].toLowerCase(Locale.ROOT);
            switch (sub) {
                case "browse" -> browse(player, actor, ALL);
                case "search" -> search(player, actor, args.length > 2 ? args[2] : "");
                case "mine" -> offers(player, actor, null, 0, ALL);
                case "list" -> {
                    if (args.length == 2) stash(player, actor, 0, ALL);
                    else if (args.length == 4) {
                        int index = Integer.parseInt(args[2]) - 1;
                        if (index < 0 || index >= actor.stash.size()) throw new NumberFormatException();
                        list(player, actor, index, actor.stash.get(index), Long.parseLong(args[3]), null);
                    } else help(player);
                }
                case "buy", "cancel" -> {
                    Listing listing = args.length == 3 ? book.listings.get(args[2]) : null;
                    if (listing == null) player.sendMessage("商品不存在或已下架");
                    else select(player, actor, listing, sub.equals("cancel"), null);
                }
                default -> help(player);
            }
        } catch (NumberFormatException bad) {
            help(player);
        }
    }

    private static void help(Player p) {
        p.sendMessage("/cv market list <仓库序号> <整组售价> · search <物品名或ID> · mine · buy <挂单ID> · cancel <挂单ID>");
    }

    private void list(Player p, Profile actor, int index, ItemRecord item, long price, @Nullable Page source) {
        ItemRecord expected = item.copy();
        UUID seller = actor.uuid;
        submit(p, Set.of(seller), (draft, profiles) -> rules.list(draft, profiles.get(seller), index, expected, price,
                System.currentTimeMillis()), source, result -> {
            p.sendMessage("已上架「" + catalog.name(expected.id) + "」×" + expected.amount + "，售价 " + money(price)
                    + "，手续费 " + money(rules.fee(price)));
            if (actor.level < rules.minimumLevel()) p.sendMessage("等级 " + rules.minimumLevel() + " 前仅系统买家可购买，系统最高收购价 "
                    + money(rules.virtualPrice(expected)));
        });
    }

    private void select(Player p, Profile actor, Listing listing, boolean cancel, @Nullable Page source) {
        UUID id = actor.uuid;
        UUID seller = listing.seller;
        if (cancel || id.equals(seller)) {
            if (cancel && id.equals(seller)) {
                submit(p, Set.of(id), (draft, profiles) -> rules.cancel(draft, profiles.get(id), listing.id), source,
                        result -> p.sendMessage("已下架，物品已退回" + rules.returnDestination(listing.item) + "。"));
            } else {
                p.sendMessage(cancel ? "只能撤销自己的挂单" : "不能购买自己的商品");
                if (source != null) source.used = false;
            }
            return;
        }
        String buyer = game.terminalName(id);
        submit(p, Set.of(id, seller), (draft, profiles) -> rules.buy(draft, profiles.get(id), profiles.get(seller),
                listing.id, System.currentTimeMillis()), source, result -> {
            p.sendMessage("购入「" + catalog.name(listing.item.id) + "」×" + listing.item.amount + "，已存入仓库，支付 " + money(listing.price));
            game.marketNotice(seller, rules.soldNotice(listing, "玩家「" + buyer + "」"));
        });
    }

    private void submit(Player p, Set<UUID> ids, MarketBook.Order order, @Nullable Page page, Consumer<MarketBook.Result> success) {
        if (!game.exchange(ids, order, result -> {
            publish(result);
            if (result.refusal() == null) success.accept(result);
            else p.sendMessage(result.refusal());
            Profile current = game.lobbyEditor(p);
            if (page != null && current != null && p.getOpenInventory() == page) {
                if (page.returnToStash != null) page.returnToStash.run();
                else if (ids.size() == 1) offers(p, current, null, 0, page.origin);
                else browse(p, current, ALL);
            }
        })) {
            p.sendMessage("交易双方当前有其他操作，请稍后重试。");
            if (page != null) page.used = false;
        }
    }

    private void publish(MarketBook.Result result) {
        if (result.book() != null && result.book().revision > book.revision) book = result.book();
    }

    /** Each ten-second round rolls each eligible listing independently, then commits per seller. */
    void tick() {
        if (disabled) return;
        long now = System.currentTimeMillis();
        var selected = new HashMap<UUID, Map<String, Double>>();
        for (Listing l : book.listings.values()) {
            double roll = ThreadLocalRandom.current().nextDouble();
            if (l.expires > now && rules.allowed(l.item) && roll >= rules.virtualChance(book, l, now)) continue;
            selected.computeIfAbsent(l.seller, k -> new java.util.LinkedHashMap<>()).put(l.id, roll);
        }
        selected.forEach(this::settle);
    }

    private void settle(UUID id, Map<String, Double> draws) {
        // One transaction may include several sales and returns. Its completion is the publication barrier.
        var pending = new ArrayList<String>();
        game.exchange(Set.of(id), (draft, profiles) -> {
            long time = System.currentTimeMillis();
            for (var entry : draws.entrySet()) {
                rules.process(draft, profiles.get(id), entry.getKey(), time, entry.getValue(), pending::add);
            }
            return pending.isEmpty() ? "本轮无变更" : null;
        }, result -> {
            publish(result);
            if (result.refusal() == null) pending.forEach(text -> game.marketNotice(id, text));
        });
    }

    private void openSearch(Player player, Profile actor, String query, Runnable redraw) {
        // Keep the return route, not the old inventory and its listing callbacks.
        var stash = actor.stash;
        searchInput.open(player, query, () -> game.lobbyEditor(player) == actor && actor.stash == stash,
                keyword -> search(player, actor, keyword), redraw);
    }

    private void search(Player player, Profile actor, String keyword) {
        browse(player, actor, new Browse(0, keyword.toLowerCase(Locale.ROOT), 0));
    }

    private void browse(Player player, Profile actor, Browse location) {
        int tab = location.tab();
        String query = location.query();
        var groups = new TreeMap<String, List<Listing>>();
        long now = System.currentTimeMillis();
        for (var l : book.listings.values()) {
            String id = l.item.id;
            if (now >= l.expires || !rules.allowed(l.item) || (tab != 0 && catalog.category(id) != TABS[tab])) continue;
            if (!id.contains(query) && !catalog.name(id).toLowerCase(Locale.ROOT).contains(query)) continue;
            groups.computeIfAbsent(id, ignored -> new ArrayList<>()).add(l);
        }
        var ids = List.copyOf(groups.keySet());
        Runnable redraw = () -> browse(player, actor, location);
        var window = new Page(player, actor, "交易行 · " + (query.isBlank() ? LABELS[tab] : query),
                ids.size(), location.anchor(), query, location, redraw);
        window.rows(next -> browse(player, actor, new Browse(tab, query, next)), (slot, index) -> {
            String id = ids.get(index);
            var listings = groups.get(id);
            long lowest = listings.stream().mapToLong(MarketMenu::unit).min().orElseThrow();
            window.button(slot, icon(catalog.model(id), "在售商品", List.of(catalog.name(id)),
                    "最低单价 " + money(lowest), "在售 " + listings.size() + " 组",
                    "参考单价 " + money(rules.unitAnchor(id)),
                    book.reference.containsKey(id) ? "玩家成交均价 " + money(Math.round(rules.reference(book, id))) : "暂无玩家成交均价",
                    "点击查看挂单"), () -> offers(player, actor, id, 0, location));
        });
        player.openInventory(window);
    }

    private static long unit(Listing l) { return l.price / l.item.amount; }

    private void offers(Player p, Profile actor, @Nullable String itemId, int anchor, Browse origin) {
        var listings = book.listings.values().stream().filter(l -> itemId == null ? l.seller.equals(actor.uuid)
                : l.item.id.equals(itemId) && rules.allowed(l.item) && l.expires > System.currentTimeMillis())
                .sorted(Comparator.comparingLong(MarketMenu::unit)).toList();
        var window = new Page(p, actor, itemId == null ? "我的上架" : "交易行 · " + catalog.name(itemId),
                listings.size(), anchor, "", origin, () -> offers(p, actor, itemId, anchor, origin));
        window.back("返回商品列表", () -> browse(p, actor, origin));
        window.rows(next -> offers(p, actor, itemId, next, origin), (slot, index) -> {
            var l = listings.get(index);
            String hint = itemId == null ? "点击撤单 · 手续费不退" : rules.purchaseHint(actor, l, game.marketLevel(l.seller));
            // A full listing ID on one line clips the tooltip near the middle of a 320 px screen.
            var details = new ArrayList<String>();
            details.add("卖家 " + l.sellerName);
            details.add("整组 " + money(l.price));
            details.add("单价 " + money(unit(l)));
            details.add("剩余 " + Math.max(0, Math.ceilDiv(l.expires - System.currentTimeMillis(), 60_000L)) + " 分钟");
            details.add(hint);
            details.add("挂单 " + l.id.substring(0, Math.min(16, l.id.length())));
            if (l.id.length() > 16) details.add("     " + l.id.substring(16));
            window.button(slot, icon(catalog.model(l.item.id), itemId == null ? "我的上架" : "在售挂单",
                    stackInfo(l.item, ""), details.toArray(String[]::new)), () -> select(p, actor, l, itemId == null, window));
        });
        p.openInventory(window);
    }

    void fromStash(Player p, StashListing target, Runnable back) {
        if (disabled) {
            p.sendMessage("交易行暂停开放，数据读取失败。");
            return;
        }
        Profile actor = game.lobbyEditor(p);
        if (actor == null || !target.matches(actor)) {
            p.sendMessage("仓库物品已变化，请重新选择。");
            return;
        }
        var item = target.item();
        if (!rules.allowed(item)) {
            p.sendMessage(item.hasContents() ? "请先清空胸挂或背包。" : "该物品无法上架。");
            return;
        }
        price(p, actor, target, initialPrice(actor, item), ALL, back);
    }

    private long initialPrice(Profile actor, ItemRecord item) {
        return actor.level < rules.minimumLevel() ? rules.virtualPrice(item) : rules.anchor(item);
    }

    private void stash(Player p, Profile actor, int anchor, Browse origin) {
        var window = new Page(p, actor, "交易行 · 从仓库上架", actor.stash.size(), anchor,
                "", origin, () -> stash(p, actor, anchor, origin));
        window.back("返回商品列表", () -> browse(p, actor, origin));
        window.rows(next -> stash(p, actor, next, origin), (slot, index) -> {
            var item = actor.stash.get(index);
            var target = new StashListing(actor, index, item);
            long price = initialPrice(actor, item);
            window.button(slot, icon(catalog.model(item.id), "从仓库上架", stackInfo(item, (index + 1) + " · "),
                    rules.allowed(item) ? "点击设置整组售价" : "该物品无法上架"),
                    () -> price(p, actor, target, price, origin, null));
        });
        p.openInventory(window);
    }

    private void price(Player p, Profile actor, StashListing target, long requested, Browse origin, @Nullable Runnable back) {
        // Keep the original quote through price changes, layout toggles and search cancellation.
        if (!target.matches(actor)) {
            close(p);
            p.sendMessage("仓库物品已变化，请重新选择。");
            return;
        }
        int index = target.index();
        var item = target.item();
        long anchor = rules.anchor(item);
        long price = Math.clamp(requested, 1, rules.ceiling(item));
        var window = new Page(p, actor, "整组定价 · " + catalog.name(item.id), 0, 0, "", origin,
                () -> price(p, actor, target, price, origin, back));
        window.target = target;
        window.returnToStash = back;
        if (back != null) window.back("返回原仓库页", back);
        else window.back("返回仓库选物", () -> stash(p, actor, index, origin));
        var history = book.history.getOrDefault(item.id, List.of());
        var stack = stackInfo(item, "");
        var buyers = MarketPreview.buyers(rules, book, actor, item, price, System.currentTimeMillis());
        window.setItemStack(window.compact ? 0 : 4, icon(catalog.model(item.id), "整组定价", stack));
        var amounts = new ArrayList<>(List.of("手续费 " + money(rules.fee(price)), "税后入账 " + money(rules.payout(price)),
                "最高售价 " + money(rules.ceiling(item)), history.isEmpty() ? "暂无近期成交" : "近期成交单价"));
        for (long value : history.subList(Math.max(0, history.size() - 3), history.size())) amounts.add(money(value));
        window.setItemStack(window.compact ? 4 : 13, icon("craftov:ui/icon_value", "售价 " + money(price), buyers, amounts.toArray(String[]::new)));
        for (int delta : new int[]{-10, -1, 1, 10}) {
            long step = Math.max(1, Math.round(price * Math.abs(delta) / 100.0));
            int slot = switch (delta) { case -10 -> 10; case -1 -> 11; case 1 -> 15; default -> 16; };
            window.button(window.compact ? slot - 9 : slot, icon("craftov:ui/arrow_" + (delta > 0 ? "right" : "left"), (delta > 0 ? "+" : "") + delta + "%"),
                    () -> price(p, actor, target, price + Long.signum(delta) * step, origin, back));
        }
        long limit = rules.virtualPrice(item);
        int system = window.compact ? 9 : 20;
        if (limit > 0) window.button(system, icon("craftov:ui/icon_value", "系统收购价 " + money(limit), "点击按此定价"),
                () -> price(p, actor, target, limit, origin, back));
        else window.setItemStack(system, icon("craftov:ui/icon_value", "系统不收此物品"));
        for (int i = 0; i < 3; i++) {
            long value = Math.round(anchor * new double[]{0.9, 1, 1.2}[i]);
            window.button(system + 1 + i, icon("craftov:ui/icon_value", "参考价 ×" + new String[]{"0.9", "1", "1.2"}[i] + " · " + money(value)),
                    () -> price(p, actor, target, value, origin, back));
        }
        var summary = new ArrayList<>(stack);
        summary.addAll(buyers);
        window.button(window.compact ? 8 : 26, icon("craftov:ui/icon_start", "确认上架", summary, "整组 " + money(price),
                "上架手续费 " + money(rules.fee(price)), "税后入账 " + money(rules.payout(price))),
                () -> list(p, actor, index, item, price, window));
        p.openInventory(window);
    }

    // In a six-row chest at 320x180 the first row's tooltip title can be above the screen.
    // Keep the identity and wear together in the body, including the final confirmation.
    private List<String> stackInfo(ItemRecord item, String prefix) {
        var lines = new ArrayList<String>();
        lines.add(prefix + catalog.name(item.id) + " ×" + item.amount);
        lines.addAll(MarketPreview.condition(catalog, item));
        return lines;
    }

    private static ItemStack icon(String model, String name, String... lines) {
        return icon(model, name, List.of(), lines);
    }

    private static ItemStack icon(String model, String name, List<String> highlights, String... lines) {
        var lore = new ArrayList<Component>();
        for (String line : highlights) lore.add(Component.text(line, NamedTextColor.YELLOW).decoration(TextDecoration.ITALIC, false));
        for (String line : lines) lore.add(Component.text(line, NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false));
        return ItemStack.builder(Material.PAPER).set(DataComponents.ITEM_MODEL, model)
                .customName(Component.text(name, NamedTextColor.GOLD).decoration(TextDecoration.ITALIC, false)).lore(lore).build();
    }

    private final class Page extends PersonalMenu {
        private final MarketMenu owner = MarketMenu.this;
        private final int revision;
        private final boolean compact;
        private final int size;
        private final Slice slice;
        private final Browse origin;
        private final Profile actor;
        private final List<ItemRecord> stash;
        private final Map<Integer, Runnable> buttons = new HashMap<>();
        private @Nullable StashListing target;
        private @Nullable Runnable returnToStash;
        private boolean used;

        Page(Player p, Profile actor, String title, int size, int anchor, String query, Browse origin, Runnable redraw) {
            // Vanilla's generic three-row chest is 168 px high. The same 27 cells in a
            // shulker screen occupy 166 px and fit above the bottom edge at 320 x 180.
            boolean small = compact(p);
            var range = Slice.of(size, anchor, small);
            super(small ? InventoryType.SHULKER_BOX : InventoryType.CHEST_6_ROW,
                    small ? Component.text(compactTitle(title, range), NamedTextColor.DARK_GRAY)
                            : Component.text(title, NamedTextColor.GOLD));
            revision = WindowRevisions.issue(p, getWindowId(), false);
            compact = small;
            this.size = size;
            slice = range;
            this.actor = actor;
            this.origin = origin;
            stash = actor.stash;
            int bar = getSize() - 18;
            for (int tab = 0; tab < TABS.length; tab++) {
                int index = tab;
                String model = compact ? TAB_ICONS[tab] : "tab_market";
                button(bar + 9 + tab, icon("craftov:ui/" + model, LABELS[tab]),
                        () -> browse(p, actor, new Browse(index, "", 0)));
            }
            button(bar + 4, icon("craftov:ui/icon_market", "从仓库上架", "余额 " + money(actor.money)),
                    () -> stash(p, actor, 0, origin));
            button(bar + 5, icon("craftov:ui/icon_value", "按名称或物品 ID 搜索", "点击输入关键词"),
                    () -> openSearch(p, actor, query, redraw));
            // A vanilla chest with the destination row count stays recognizable without a pack.
            var toggle = ItemStack.builder(Material.CHEST).amount(compact ? 6 : 3)
                    .customName(Component.text(compact ? "切换为六行 · 标准" : "切换为三行 · 紧凑", NamedTextColor.AQUA)
                            .decoration(TextDecoration.ITALIC, false))
                    .lore(List.of(Component.text("本次连接内记住选择", NamedTextColor.GRAY)
                            .decoration(TextDecoration.ITALIC, false))).build();
            button(bar + 7, toggle, () -> {
                MarketMenu.compact(p, !compact);
                redraw.run();
            });
            button(bar + 17, icon("craftov:ui/icon_mail", "我的上架", "点击挂单撤回暂存箱"),
                    () -> offers(p, actor, null, 0, origin));
        }

        private void back(String label, Runnable action) {
            button(getSize() - 12, icon("craftov:ui/arrow_left", label), action);
        }

        private void button(int slot, ItemStack icon, Runnable action) {
            setItemStack(slot, icon);
            buttons.put(slot, action);
        }

        private void rows(java.util.function.IntConsumer change, java.util.function.BiConsumer<Integer, Integer> show) {
            int start = slice.start(), capacity = slice.capacity();
            for (int i = 0; i < capacity && start + i < size; i++) show.accept(i, start + i);
            if (size == 0) setItemStack(compact ? 4 : 22, icon("craftov:ui/icon_market", "暂无商品"));
            if (slice.pages() > 1) setItemStack(capacity + 1, icon("craftov:ui/icon_catalog",
                    "第 " + (start / capacity + 1) + " / " + slice.pages() + " 页", "每页 " + capacity + " 组"));
            if (start > 0) button(capacity, icon("craftov:ui/arrow_left", "上一页"), () -> change.accept(start - capacity));
            if (start + capacity < size) button(capacity + 8, icon("craftov:ui/arrow_right", "下一页"),
                    () -> change.accept(start + capacity));
        }

        @Override public void update(Player p) { CargoMenu.syncWindow(this, p, revision); }

        @Override public void sendSlotRefresh(int slot, ItemStack item) {
            sendPacketToViewers(new SetSlotPacket(getWindowId(), revision, (short) slot, item));
        }
    }
}
