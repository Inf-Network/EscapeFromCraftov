package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.minestom.hud.HangarOverlay;
import net.infnetwork.snowball.craftov.minestom.LobbyStations.Station;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.minestom.server.MinecraftServer;
import net.minestom.server.component.DataComponents;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.coordinate.Vec;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.EntityType;
import net.minestom.server.entity.Player;
import net.minestom.server.entity.metadata.display.AbstractDisplayMeta;
import net.minestom.server.entity.metadata.display.ItemDisplayMeta;
import net.minestom.server.entity.metadata.display.TextDisplayMeta;
import net.minestom.server.instance.Instance;
import net.minestom.server.item.ItemStack;
import net.minestom.server.item.Material;
import org.jspecify.annotations.Nullable;

import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Predicate;

/** The next hangar stop has a private bearing and a distant arrow for each guided connection. */
final class GuideWaypoints implements AutoCloseable {
    private static final String[] DIRECTIONS = {"前方", "右前", "右侧", "右后", "后方", "左后", "左侧", "左前"};
    private static final int BOB = 10;
    // A close-up billboard clips the top HUD. Leave a half-block margin before showing it again.
    private static final double HIDE_AT = 4.5, RESTORE_AT = 5.0;
    private record Arrow(Station station, boolean packed) {}
    private record View(@Nullable Entity marker, BossBar bar, String objective, String bearing,
                        @Nullable HangarOverlay panel) {
        void clear(Player player) {
            if (marker != null) marker.removeViewer(player);
            // Hiding a bar alone leaves it registered. Other HUDs own their own bars and action text.
            MinecraftServer.getBossBarManager().destroyBossBar(bar);
        }
    }

    private final Instance lobby;
    private final Predicate<Player> loaded;
    private final Map<Arrow, Entity> arrows = new HashMap<>();
    private final Map<Player, View> views = new IdentityHashMap<>();

    GuideWaypoints(Instance lobby, Predicate<Player> loaded) {
        this.lobby = lobby;
        this.loaded = loaded;
    }

    void tick(long now, Function<Player, Guide.@Nullable Step> next) {
        tick(now, next, ignored -> null);
    }

    void tick(long now, Function<Player, Guide.@Nullable Step> next, Function<Player, @Nullable HangarOverlay> panels) {
        var players = lobby.getPlayers();
        views.entrySet().removeIf(entry -> {
            Player player = entry.getKey();
            if (players.contains(player) && player.isOnline() && player.getInstance() == lobby) return false;
            entry.getValue().clear(player);
            return true;
        });
        for (Player player : players) {
            if (player.isOnline() && player.getInstance() == lobby) update(player, next.apply(player), panels.apply(player));
        }
        if (now % BOB == 0) {
            var offset = new Vec(0, now % (BOB * 2) == 0 ? 0 : .18, 0);
            for (Entity marker : arrows.values()) {
                if (marker.getViewers().isEmpty()) continue;
                var meta = (AbstractDisplayMeta) marker.getEntityMeta();
                meta.setNotifyAboutChanges(false);
                meta.setTransformationInterpolationStartDelta(0);
                meta.setTranslation(offset);
                meta.setNotifyAboutChanges(true);
            }
        }
    }

    boolean guiding(Player player) {
        View view = views.get(player);
        return view != null && !view.objective.isEmpty();
    }

    void update(Player player, Guide.@Nullable Step step) { update(player, step, null); }

    void update(Player player, Guide.@Nullable Step step, @Nullable HangarOverlay panel) {
        Station station = step == null ? null : step.station();
        View old = views.get(player);
        if ((station == null && panel == null) || !player.isOnline() || player.getInstance() != lobby) {
            if (old != null) views.remove(player).clear(player);
            return;
        }
        Entity marker = null;
        String objective = "", direction = "";
        if (station != null) {
            Pos from = player.getPosition();
            double distance = Math.hypot(station.base.x() - from.x(), station.base.z() - from.z());
            boolean hidden = old != null && !old.objective.isEmpty() && old.marker == null;
            if (hidden ? distance >= RESTORE_AT : distance > HIDE_AT) {
                marker = arrows.computeIfAbsent(new Arrow(station, loaded.test(player)), this::spawn);
            }
            objective = switch (step) {
                case MODULE -> "靶场 · 菜单试装";
                case EXTRACT -> "开始行动 · 成功撤离";
                default -> station.title;
            };
            direction = bearing(from, station.base);
        }
        if (old != null && old.marker == marker && old.objective.equals(objective) && old.bearing.equals(direction)
                && java.util.Objects.equals(old.panel, panel)) return;
        Component title = panel == null ? Component.text("下一站 · " + objective, NamedTextColor.GOLD)
                .append(Component.text("   " + direction, NamedTextColor.WHITE)) : panel.render(objective, direction);
        if (old == null || old.marker != marker) {
            if (old != null && old.marker != null) old.marker.removeViewer(player);
            if (marker != null) marker.addViewer(player);
        }
        BossBar bar = old == null ? BossBar.bossBar(title, 1, BossBar.Color.YELLOW, BossBar.Overlay.PROGRESS) : old.bar;
        views.put(player, new View(marker, bar, objective, direction, panel));
        if (old == null) player.showBossBar(bar);
        else if (!bar.name().equals(title)) bar.name(title);
    }

    static String bearing(Pos from, Pos to) {
        double dx = to.x() - from.x(), dz = to.z() - from.z();
        double metres = Math.hypot(dx, dz);
        if (metres <= 3) return "附近 · 右键站点";
        // Minecraft yaw zero looks along +Z. Round to the nearest clockwise eighth turn.
        double angle = Math.toDegrees(Math.atan2(-dx, dz)) - from.yaw();
        int sector = Math.floorMod((int) Math.floor((angle + 22.5) / 45), 8);
        return DIRECTIONS[sector] + "  " + Math.round(metres) + " 米";
    }

    private Entity spawn(Arrow arrow) {
        var marker = new LobbyStations.Marker(arrow.packed ? EntityType.ITEM_DISPLAY : EntityType.TEXT_DISPLAY);
        // Never allow chunk tracking to expose this display, even on its first spawn packet.
        marker.setAutoViewable(false);
        var meta = (AbstractDisplayMeta) marker.getEntityMeta();
        meta.setBillboardRenderConstraints(AbstractDisplayMeta.BillboardConstraints.VERTICAL);
        meta.setBrightness(15, 15);
        meta.setViewRange(4f);
        meta.setTransformationInterpolationDuration(BOB);
        if (meta instanceof ItemDisplayMeta item) {
            item.setItemStack(ItemStack.of(Material.PAPER).with(DataComponents.ITEM_MODEL, "craftov:ui/waypoint"));
            item.setDisplayContext(ItemDisplayMeta.DisplayContext.FIXED);
            item.setScale(new Vec(1.05));
            item.setGlowColorOverride(0xf2b544);
            marker.setGlowing(true);
        } else {
            var text = (TextDisplayMeta) meta;
            text.setText(Component.text("↓", NamedTextColor.GOLD));
            text.setScale(new Vec(4.5));
            text.setBackgroundColor(0);
            text.setSeeThrough(true);
            text.setShadow(true);
        }
        // Fixed item displays are centred, while the text arrow is anchored at the bottom.
        // Leave the station label clear even at the lowest point of the bob.
        marker.setInstance(lobby, arrow.station.labelPosition().add(0, arrow.packed ? 1.0 : .55, 0)).join();
        return marker;
    }

    @Override public void close() {
        views.forEach((player, view) -> view.clear(player));
        views.clear();
        for (var marker : arrows.values()) if (!marker.isRemoved()) marker.remove();
        arrows.clear();
    }
}
