package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.minestom.hud.HangarOverlay;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.rank.RankRules;
import net.infnetwork.snowball.craftov.storage.RankIndex;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.minestom.server.component.DataComponents;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.coordinate.Vec;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.EntityType;
import net.minestom.server.entity.Player;
import net.minestom.server.entity.metadata.display.AbstractDisplayMeta.BillboardConstraints;
import net.minestom.server.entity.metadata.display.ItemDisplayMeta;
import net.minestom.server.entity.metadata.display.TextDisplayMeta;
import net.minestom.server.entity.metadata.other.InteractionMeta;
import net.minestom.server.instance.Instance;
import net.minestom.server.item.ItemStack;
import net.minestom.server.item.Material;
import net.minestom.server.tag.Tag;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;

/** Non-persistent hangar displays and their shared, server-owned right-click targets. */
final class LobbyStations implements AutoCloseable {
    private static final int SPIN = 80;
    private static final Tag<Long> LAST_USE = Tag.Long("craftov:lobby_station_tick");
    private static final Pos BOARD = new Pos(7.5, 69.2, 20.5);

    enum Station {
        DEPLOY("deploy", "开始行动", Material.COMPASS, 0, -9),
        STASH("stash", "仓库", Material.CHEST, -13, -9),
        TRADER("trader", "商人", Material.EMERALD, -16, 1),
        MARKET("market", "交易行", Material.GOLD_INGOT, -13, 11),
        OPERATOR("operator", "干员", Material.IRON_HELMET, 16, 1),
        ESCORT("escort", "护航大厅", Material.SHIELD, 14, -12),
        COLLECTION("collection", "收藏室", Material.AMETHYST_SHARD, 13, 11),
        RANK("rank", "排位 · 战绩", Material.GOLDEN_HELMET, 7, 16),
        RANGE("range", "靶场", Material.TARGET, new Pos(9.5, 65, -4.4));

        final String command;
        final String title;
        final Material fallback;
        final Pos base;

        Pos labelPosition() { return base.add(0, this == RANGE ? 2.1 : 2.55, 0); }

        Station(String command, String title, Material fallback, int x, int z) {
            this(command, title, fallback, new Pos(x + .5, 65, z + .5));
        }

        Station(String command, String title, Material fallback, Pos base) {
            this.command = command;
            this.title = title;
            this.fallback = fallback;
            this.base = base;
        }
    }

    // Keep Minestom tracking and viewer updates, without integrating velocity on static markers.
    static final class Marker extends Entity {
        Marker(EntityType type) {
            super(type);
            setNoGravity(true);
            setHasPhysics(false);
            setSynchronizationTicks(Integer.MAX_VALUE);
        }
        @Override protected void movementTick() {}

        // Minestom aims visibility checks at the type's default eye height, which can
        // be inside a booth or the podium. Aim at the actual interaction volume instead.
        @Override public double getEyeHeight() { return getBoundingBox().height() / 2; }
    }

    private final Instance lobby;
    private final GuideWaypoints waypoints;
    private final Predicate<Player> loaded;
    private final Supplier<RankIndex.Board> standings;
    private final List<Entity> markers = new ArrayList<>();
    private final Map<Entity, Station> targets = new IdentityHashMap<>();
    private final List<Entity> variants = new ArrayList<>();
    private final List<ItemDisplayMeta> spinning = new ArrayList<>();
    private @Nullable TextDisplayMeta board;
    private boolean refreshPacks;
    private int turn;

    LobbyStations(Instance lobby, Predicate<Player> loaded, Supplier<RankIndex.Board> standings) {
        this.lobby = lobby;
        waypoints = new GuideWaypoints(lobby, loaded);
        this.loaded = loaded;
        this.standings = standings;
    }

    void install(LootCatalog catalog) {
        if (board != null) return;
        for (var station : Station.values()) {
            boolean range = station == Station.RANGE;
            Pos base = station.base;
            Pos at = range ? base.add(0, 1.6, -.1).withView((float) Math.toDegrees(Math.atan2(9, 4.9)), 0)
                    : base.add(0, 1.6, 0);
            // Visibility is per connection. A pending/declined pack never sees a missing model.
            model(at, ItemStack.of(station.fallback), 1.1f, true, loaded.negate());
            model(at, ItemStack.of(Material.PAPER).with(DataComponents.ITEM_MODEL, "craftov:station/" + station.command),
                    1.1f, true, loaded);
            label(station.labelPosition(), Component.text(station.title, NamedTextColor.WHITE), 110);
            target(station, base, range ? 1.2f : 1.6f, range ? 2.2f : 3.2f);
        }
        board = label(BOARD, leaders(standings.get()), 140);
        // A text display has no clickable bounds. Extend the podium down into reach of the aisle.
        target(Station.RANK, BOARD.sub(0, 2.2, 0), 2.6f, 2.8f);
        decor(catalog);
    }

    private void spawn(Entity entity, Pos at) {
        markers.add(entity);
        entity.setInstance(lobby, at).join();
    }

    private void target(Station station, Pos at, float width, float height) {
        var hit = new Marker(EntityType.INTERACTION);
        var meta = (InteractionMeta) hit.getEntityMeta();
        meta.setWidth(width);
        meta.setHeight(height);
        meta.setResponse(true);
        hit.setBoundingBox(width, height, width);
        targets.put(hit, station);
        spawn(hit, at);
    }

    private TextDisplayMeta label(Pos at, Component text, int alpha) {
        var marker = new Marker(EntityType.TEXT_DISPLAY);
        var meta = (TextDisplayMeta) marker.getEntityMeta();
        meta.setText(text);
        meta.setLineWidth(280);
        meta.setBrightness(15, 15);
        meta.setBillboardRenderConstraints(BillboardConstraints.CENTER);
        meta.setBackgroundColor(alpha << 24 | 0x0a0c10);
        spawn(marker, at);
        return meta;
    }

    private void model(Pos at, ItemStack item, float scale, boolean rotate, Predicate<Player> visible) {
        var marker = new Marker(EntityType.ITEM_DISPLAY);
        var meta = (ItemDisplayMeta) marker.getEntityMeta();
        meta.setItemStack(item);
        meta.setDisplayContext(ItemDisplayMeta.DisplayContext.FIXED);
        meta.setScale(new Vec(scale));
        meta.setBrightness(15, 15);
        if (rotate) {
            meta.setTransformationInterpolationDuration(SPIN);
            spinning.add(meta);
        } else if (scale < 1) meta.setBillboardRenderConstraints(BillboardConstraints.VERTICAL);
        marker.updateViewableRule(visible);
        variants.add(marker);
        spawn(marker, at);
    }

    private void decor(LootCatalog catalog) {
        String[] wall = {"m4c", "k47", "scr", "awr"};
        for (int i = 0; i < wall.length; i++) {
            var pos = new Pos(-20.5, (i % 2 == 0 ? 66.4 : 67.5), i < 2 ? -1.3 : 3.3, 90, 0);
            decor(catalog, wall[i], pos, 2f);
        }
        String[] cases = {"gold_crown", "lion_statue", "star_crystal", "master_chip", "gold_crown", "star_crystal"};
        for (int i = 0; i < cases.length; i++) {
            decor(catalog, cases[i], new Pos(i % 2 == 0 ? 18.5 : 21.5, 67, 8.5 + 3 * (i / 2)), .75f);
        }
    }

    private void decor(LootCatalog catalog, String item, Pos pos, float scale) {
        if (catalog.known(item)) model(pos, ItemStack.of(Material.PAPER)
                .with(DataComponents.ITEM_MODEL, catalog.model(item)), scale, false, loaded);
    }

    // Coalesce terminal pack replies on the game thread, after PackService has updated its status.
    void packChanged() { refreshPacks = true; }

    void guide(long now, Function<Player, Guide.@Nullable Step> next, Function<Player, @Nullable HangarOverlay> panels) {
        if (board != null) waypoints.tick(now, next, panels);
    }

    // The client can unload and re-enter the hangar before the next five-tick refresh.
    void clearGuide(Player player) { waypoints.update(player, null); }

    boolean guiding(Player player) { return waypoints.guiding(player); }

    void tick(long now) {
        if (board == null) return;
        if (refreshPacks) {
            refreshPacks = false;
            variants.forEach(Entity::updateViewableRule);
        }
        if (now % SPIN == 20) {
            turn = (turn + 1) % 6;
            double halfAngle = turn * Math.PI / 3;
            for (var meta : spinning) {
                meta.setNotifyAboutChanges(false);
                meta.setTransformationInterpolationStartDelta(0);
                meta.setLeftRotation(new float[]{0, (float) Math.sin(halfAngle), 0, (float) Math.cos(halfAngle)});
                meta.setNotifyAboutChanges(true);
            }
        }
        if (now % 600 == 40) board.setText(leaders(standings.get()));
    }

    static Component leaders(RankIndex.Board snapshot) {
        var text = Component.text().append(Component.text("排位赛 · 赛季榜", NamedTextColor.GOLD));
        int rank = 0;
        for (var row : snapshot.points()) {
            String name = row.name() == null ? "" : row.name().replaceAll("[\\p{Cc}\\p{Cf}§]", " ").strip();
            if (name.isEmpty()) name = "未知";
            if (name.codePointCount(0, name.length()) > 16) name = name.substring(0, name.offsetByCodePoints(0, 15)) + "…";
            text.append(Component.text("\n" + ++rank + ". " + name + "  ", NamedTextColor.WHITE))
                    .append(Component.text(RankRules.division(row.points()) + " " + row.points(), NamedTextColor.YELLOW));
        }
        if (snapshot.loading()) text.append(Component.text("\n榜单读取中", NamedTextColor.GRAY));
        else if (snapshot.incomplete()) text.append(Component.text("\n部分档案不可用", NamedTextColor.GRAY));
        else if (rank == 0) text.append(Component.text("\n暂无数据", NamedTextColor.GRAY));
        return text.build();
    }

    String prompt(Player player) {
        Entity hit = player.getLineOfSightEntity(3, e -> targets.containsKey(e) || e instanceof Player);
        Station station = hit == null ? null : available(player, hit);
        return station == null ? "" : "[右键] 使用 " + station.title;
    }

    private @Nullable Station available(Player player, Entity hit) {
        Station station = targets.get(hit);
        if (station == null || player.getInstance() != lobby || hit.getInstance() != lobby || hit.isRemoved()
                || !hit.isViewer(player) || player.getPosition().distanceSquared(hit.getPosition()) > 20.25
                || !player.hasLineOfSight(hit)) return null;
        return station;
    }

    @Nullable Station interact(Player player, Entity hit, long now) {
        Station station = available(player, hit);
        if (station == null) return null;
        Long last = player.getTag(LAST_USE);
        if (last != null && now - last < 5) return null;
        player.setTag(LAST_USE, now);
        return station;
    }

    @Override public void close() {
        waypoints.close();
        for (Entity marker : markers) if (!marker.isRemoved()) marker.remove();
        markers.clear();
        targets.clear();
        variants.clear();
        spinning.clear();
        board = null;
    }
}
