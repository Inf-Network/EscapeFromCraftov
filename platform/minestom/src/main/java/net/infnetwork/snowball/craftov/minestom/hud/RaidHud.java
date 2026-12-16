package net.infnetwork.snowball.craftov.minestom.hud;

import net.infnetwork.snowball.craftov.core.hud.HandFrame;
import net.infnetwork.snowball.craftov.core.hud.HudFrame;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.pack.PackService;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextColor;
import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.Player;
import org.jspecify.annotations.Nullable;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/** A private navigation bar above the playfield and a position and squad strip above the hotbar. */
public final class RaidHud {
    private static final System.Logger LOG = System.getLogger(RaidHud.class.getName());
    private static final TextColor TEXT = TextColor.color(0xE9E5DA);
    private static final TextColor ACCENT = TextColor.color(0xF2B544);
    private static final TextColor OK = TextColor.color(0x7FD1AE);
    private static final TextColor DANGER = TextColor.color(0xFF6565);
    private static final TextColor MUTED = TextColor.color(0xA4AAB3);
    private static final Component DIVIDER = Component.text("  ·  ", MUTED);
    // The exported bitmap face has normal baselines. Layout-specific faces require BetterHud's shader offsets.
    private static final Key DIGITS = Key.key("betterhud:default");
    private static final Key LABELS = Key.key("craftov:text");
    private static final String[] ARROWS = {"↑", "↗", "→", "↘", "↓", "↙", "←", "↖"};
    private static final String[] DIRECTIONS = {"前方", "右前", "右侧", "右后", "后方", "左后", "左侧", "左前"};

    /** The game selects an available exit. Supply positive hold times only while extracting. */
    public record Target(String name, Pos center, long holdLeft, long holdTicks, String hint, boolean blocked) {
        public Target(String name, Pos center, long holdLeft, long holdTicks) {
            this(name, center, holdLeft, holdTicks, "", false);
        }
        public Target(String name, Pos center) { this(name, center, 0, 0); }
    }

    /** Only members of the viewer's raid squad. A disconnected member has no live position. */
    public record Mate(String name, @Nullable Pos position, int health, boolean down) {
        public Mate(String name, @Nullable Pos position) { this(name, position, 100, false); }
    }

    public record Status(int health, int stamina, int flags, String skill, int cooldown, boolean guideExit) {
        public Status(int health, int stamina, int flags, String skill, int cooldown) {
            this(health, stamina, flags, skill, cooldown, false);
        }
    }

    /** Tick-thread snapshot. A null target leaves the clock visible when no exit is available. */
    public record View(String map, Pos position, long ticksLeft, long durationTicks, @Nullable Target target,
                       int squad, List<Mate> mates, Component compass) {
        public View(String map, Pos position, long ticksLeft, long durationTicks, @Nullable Target target,
                    int squad, List<Mate> mates) {
            this(map, position, ticksLeft, durationTicks, target, squad, mates, Component.empty());
        }
        public View { mates = List.copyOf(mates); }
    }

    record Frame(Component title, BossBar.Color color, float progress, Component strip) {}

    private final PackService packs;
    private final boolean statusPanel;
    public enum HandMode { ATLAS, NATIVE, HIDDEN }
    private final Function<Player, HandMode> handMode;
    private record Layers(RaidOverlay state, @Nullable OverlayBoard board, @Nullable HitMarker marker, int directions,
                          @Nullable DefeatBadge badge, HandMode mode, HandFrame hand) {
        Component render() { return state.render(board, marker, directions, badge, mode != HandMode.ATLAS); }

        boolean sameTitle(@Nullable Layers before) {
            if (before == null || mode != before.mode) return false;
            if (mode == HandMode.ATLAS) return equals(before);
            // Only hand-only paints can delegate the panel. Their remaining atlas layers are independent.
            return state.reticle() == before.state.reticle() && state.prompt().equals(before.state.prompt())
                    && Objects.equals(state.clock(), before.state.clock()) && marker == before.marker
                    && directions == before.directions && Objects.equals(badge, before.badge);
        }
    }
    private record Paint(RaidOverlay state, @Nullable OverlayBoard board, float progress) {}
    private final Map<Player, Paint> queued = new IdentityHashMap<>();
    private final Map<Player, IncomingArcs> incoming = new IdentityHashMap<>();
    private final Map<Player, HitMarker.Flash> pending = new IdentityHashMap<>();
    private final Map<Player, DefeatBadge> streaks = new IdentityHashMap<>();
    private final Map<Player, NoticeRows> notices = new IdentityHashMap<>();
    private long tick;

    public static int noticeTicks() { return Math.clamp(NoticeRows.DURATION, 1, 1200); }

    /** Only a full atlas board can own a squad notice. All other displays retain the chat fallback. */
    public boolean squadNotice(Player viewer, String sender, String message, int color) {
        var next = queued.get(viewer);
        var last = previous.get(viewer);
        BossBar bar = bars.get(viewer);
        if (last == null || last.board == null || bar == null || (next != null && next.board == null)
                || !compatible(viewer)) return false;
        var feed = notices.computeIfAbsent(viewer, ignored -> new NoticeRows());
        if (!feed.add(sender, message, color, tick)) return false;
        var rows = feed.snapshot(tick);
        // Publish before reporting success. The next navigation tick may be five ticks away,
        // after another message, a down transition or a client renderer change.
        var shown = new Layers(last.state, last.board.withNotices(rows), last.marker, last.directions,
                last.badge, last.mode, last.hand);
        try {
            bar.name(shown.render());
        } catch (RuntimeException error) {
            forget(viewer);
            LOG.log(System.Logger.Level.WARNING, "Could not show squad notice", error);
            return false;
        }
        previous.put(viewer, shown);
        if (next != null) queued.put(viewer, new Paint(next.state, next.board.withNotices(rows), next.progress));
        return true;
    }

    private List<NoticeRows.Line> rows(Player viewer) {
        var feed = notices.get(viewer);
        if (feed == null) return List.of();
        var rows = feed.snapshot(tick);
        if (rows.isEmpty()) notices.remove(viewer);
        return rows;
    }

    public void beginTick(long now) {
        long previousTick = tick;
        tick = now;
        if (!streaks.isEmpty()) streaks.entrySet().removeIf(entry -> {
            var badge = entry.getValue();
            if (badge.faded(previousTick, now)) repaint(entry.getKey());
            return badge.expired(now);
        });
        if (!incoming.isEmpty()) incoming.entrySet().removeIf(entry -> {
            IncomingArcs arcs = entry.getValue();
            if (arcs.expire(now)) repaint(entry.getKey());
            return arcs.mask() == 0;
        });
        if (pending.isEmpty()) return;
        pending.entrySet().removeIf(entry -> {
            if (now < entry.getValue().until()) return false;
            repaint(entry.getKey());
            return true;
        });
    }

    public void incoming(Player viewer, Pos origin) {
        if (!viewer.isOnline() || !compatible(viewer)) return;
        int side = IncomingArcs.side(viewer.getPosition(), origin);
        if (side < 0) return;
        incoming.computeIfAbsent(viewer, ignored -> new IncomingArcs()).show(side, tick);
        // INF can own every other layer while the hand is empty.
        if (!repaint(viewer)) handOnly(viewer, RaidOverlay.EMPTY);
    }

    /** The caller owns score attribution. A sound or title failure must not interrupt settlement. */
    public void confirmed(Player viewer) {
        if (!viewer.isOnline()) return;
        try {
            var badge = DefeatBadge.next(streaks.get(viewer), tick);
            streaks.put(viewer, badge);
            if (compatible(viewer)) {
                if (!repaint(viewer)) handOnly(viewer, RaidOverlay.EMPTY);
                mark(viewer, HitMarker.DEFEAT);
            }
            viewer.playSound(badge.sound(packs.loaded(viewer)));
        } catch (RuntimeException error) {
            LOG.log(System.Logger.Level.WARNING, "Could not show personal score", error);
        }
    }

    public boolean mark(Player viewer, HitMarker marker) {
        if (!viewer.isOnline() || !compatible(viewer) || !repaint(viewer)) return false;
        pending.put(viewer, marker.start(tick, pending.get(viewer)));
        return true;
    }

    private boolean repaint(Player viewer) {
        if (queued.containsKey(viewer)) return true;
        Layers layers = previous.get(viewer);
        BossBar bar = bars.get(viewer);
        if (bar == null || layers == null) return false;
        queued.put(viewer, new Paint(layers.state, layers.board, bar.progress()));
        return true;
    }

    /** A marker, a new hand and updated navigation can all arrive in one input frame. */
    public void flush() {
        // An idle hand may have no queued repaint when a pack, lease or active seat is lost.
        previous.forEach((viewer, layers) -> {
            if (layers.hand == HandFrame.EMPTY || queued.containsKey(viewer)) return;
            if (!viewer.isOnline() || !compatible(viewer) || handMode.apply(viewer) != HandMode.NATIVE) repaint(viewer);
        });
        if (queued.isEmpty()) return;
        try {
            queued.forEach((viewer, paint) -> {
                try {
                    HitMarker marker = marker(viewer);
                    DefeatBadge badge = streaks.get(viewer);
                    if (badge != null && !badge.visible(tick)) badge = null;
                    var arcs = incoming.get(viewer);
                    int directions = arcs == null ? 0 : arcs.mask();
                    if (!viewer.isOnline() || !compatible(viewer)) {
                        removeLayers(viewer, true);
                    } else if (paint.board == null && paint.state.clock() == null && paint.state.held().isEmpty()
                            && paint.state.reticle() == Reticle.HIDDEN && marker == null && directions == 0 && badge == null) {
                        // A crate may already have written search progress to the action bar this tick.
                        removeLayers(viewer, false);
                    } else {
                        HandMode mode = paint.board == null && !paint.state.held().isEmpty()
                                ? handMode.apply(viewer) : HandMode.ATLAS;
                        Layers before = previous.get(viewer);
                        HandFrame last = before == null ? HandFrame.EMPTY : before.hand;
                        HandFrame hand = mode == HandMode.NATIVE ? paint.state.handFrame(last) : HandFrame.EMPTY;
                        overlay(viewer, before, new Layers(paint.state, paint.board, marker, directions, badge, mode, hand), paint.progress);
                    }
                } catch (RuntimeException error) {
                    forget(viewer);
                    LOG.log(System.Logger.Level.WARNING, "Could not update hand layer", error);
                }
            });
        } finally {
            queued.clear();
        }
    }

    /** Refresh the right panel between navigation frames, including an empty-to-held switch. */
    public void refreshHand(Player viewer, LootCatalog catalog, Cargo bag, Reticle reticle, HandProgress action, boolean enhanced) {
        if (!viewer.isOnline()) return;
        Layers layers = previous.get(viewer);
        BossBar bar = bars.get(viewer);
        int slot = viewer.getHeldSlot();
        if (layers == null || bar == null) {
            if (enhanced) handOnly(viewer, RaidOverlay.handOnly(catalog, bag, slot, reticle, action));
            return;
        }
        var next = layers.state.refreshHand(catalog, bag, slot, reticle, action);
        if (next != layers.state) queued.put(viewer, new Paint(next, layers.board, bar.progress()));
    }

    static void replaceTitle(BossBar bar, Component title, Runnable invalidate) {
        try { bar.name(title); }
        catch (RuntimeException failure) {
            invalidate.run();
            throw failure;
        }
    }

    private @Nullable HitMarker marker(Player viewer) {
        var value = pending.get(viewer);
        return value == null ? null : value.kind();
    }
    private final Map<Player, Layers> previous = new IdentityHashMap<>();
    private final Map<Player, StatusPanel> panels = new IdentityHashMap<>();
    // A delayed quit must only remove the old connection's display.
    private final Map<Player, BossBar> bars = new IdentityHashMap<>();

    public RaidHud(PackService packs, boolean statusPanel) {
        this(packs, statusPanel, viewer -> HandMode.ATLAS);
    }

    public RaidHud(PackService packs, boolean statusPanel, Function<Player, HandMode> handMode) {
        this.statusPanel = statusPanel;
        this.packs = packs;
        this.handMode = handMode;
    }

    public boolean compatible(Player player) { return packs.loaded(player, OverlayAtlas.SHA1); }

    /** Practice and enhanced clients supply their own navigation and status displays. */
    public void handOnly(Player viewer, @Nullable RaidOverlay state) {
        notices.remove(viewer);
        if (state == null) clear(viewer);
        else queued.put(viewer, new Paint(state, null, 0));
    }

    private void overlay(Player viewer, @Nullable Layers before, Layers layers, float progress) {
        // Preserve the existing bar's position on late pack loading. The shader reads row one.
        StatusPanel panel = panels.remove(viewer);
        if (panel != null) panel.close(viewer::sendPacket);
        BossBar bar = bars.get(viewer);
        if (bar == null) {
            bar = BossBar.bossBar(layers.render(), progress, BossBar.Color.YELLOW, BossBar.Overlay.PROGRESS);
            bars.put(viewer, bar);
            viewer.showBossBar(bar);
        } else {
            if (before == null) viewer.sendActionBar(Component.empty());
            if (!layers.sameTitle(before)) replaceTitle(bar, layers.render(), () -> forget(viewer));
            bar.color(BossBar.Color.YELLOW).progress(progress);
        }
        if (layers.hand != (before == null ? HandFrame.EMPTY : before.hand)) {
            viewer.sendPluginMessage("craftov:hand", layers.hand.encode());
        }
        previous.put(viewer, layers);
    }

    private void forget(Player viewer) {
        notices.remove(viewer);
        Layers before = previous.remove(viewer);
        if (before != null && before.hand != HandFrame.EMPTY && viewer.isOnline()) {
            try {
                viewer.sendPluginMessage("craftov:hand", HandFrame.EMPTY.encode());
            } catch (RuntimeException error) {
                // A closing connection must not interrupt the rest of the seat teardown.
                LOG.log(System.Logger.Level.WARNING, "Could not clear hand layer", error);
            }
        }
    }

    /** Call on the game tick while the viewer is in the raid instance. */
    public void update(Player viewer, View view, @Nullable Status status) {
        update(viewer, view, status, null, "", "", 0);
    }

    public void update(Player viewer, View view, @Nullable Status status, @Nullable RaidOverlay state,
                       String tier, String operator, long value) {
        if (state != null && status != null) {
            Target target = view.target();
            float progress = target != null && !target.blocked() && target.holdLeft() > 0 && target.holdTicks() > 0
                    ? 1 - ratio(target.holdLeft(), target.holdTicks()) : ratio(view.ticksLeft() / 20, view.durationTicks() / 20);
            queued.put(viewer, new Paint(state, OverlayBoard.capture(view, status, tier, operator, value, rows(viewer)), progress));
            return;
        }
        queued.remove(viewer);
        pending.remove(viewer);
        incoming.remove(viewer);
        forget(viewer);
        if (statusPanel && status != null) {
            panels.computeIfAbsent(viewer, ignored -> new StatusPanel())
                    .update(viewer::sendPacket, status, view.mates(), packs.loaded(viewer));
        }
        Frame frame = render(view, packs.loaded(viewer));
        BossBar bar = bars.get(viewer);
        if (bar == null) {
            bar = BossBar.bossBar(frame.title(), frame.progress(), frame.color(), BossBar.Overlay.PROGRESS);
            bars.put(viewer, bar);
            viewer.showBossBar(bar);
        } else {
            bar.name(frame.title()).color(frame.color()).progress(frame.progress());
        }
        viewer.sendActionBar(frame.strip());
    }

    /** Clear both surfaces before the lobby transfer, including when settlement still has to save. */
    public void clear(Player viewer) {
        streaks.remove(viewer);
        hide(viewer);
    }

    /** Yield the surfaces to another renderer without ending this connection's scoring window. */
    public void hide(Player viewer) {
        queued.remove(viewer);
        removeLayers(viewer, true);
    }

    private void removeLayers(Player viewer, boolean clearStrip) {
        pending.remove(viewer);
        incoming.remove(viewer);
        forget(viewer);
        StatusPanel panel = panels.remove(viewer);
        if (panel != null && viewer.isOnline()) panel.close(viewer::sendPacket);
        BossBar bar = bars.remove(viewer);
        if (bar == null) return;
        // Hiding the last viewer alone leaves the Minestom manager holding the bar.
        MinecraftServer.getBossBarManager().destroyBossBar(bar);
        if (clearStrip && viewer.isOnline()) viewer.sendActionBar(Component.empty());
    }

    /** Use the same authoritative target, distance and private party list as the vanilla surfaces. */
    public static HudFrame snapshot(View view, int health, int stamina, int flags) {
        Pos pos = view.position();
        Target target = view.target();
        boolean blocked = target != null && target.blocked();
        boolean holding = target != null && !blocked && target.holdLeft() > 0 && target.holdTicks() > 0;
        String bearing = target == null || blocked || holding ? "" : direction(pos, target.center(), true)
                + " " + metres(pos, target.center()) + "米";
        List<String> mates = view.mates().stream().limit(2).map(mate -> shorten(mate.name(), 10) + " "
                + (mate.position() == null ? "断线" : metres(pos, mate.position()) + "m")).toList();
        return new HudFrame(Math.clamp(view.ticksLeft(), 0, Integer.MAX_VALUE), health, stamina,
                flags | (blocked ? HudFrame.BLOCKED : 0), holding ? Math.clamp(target.holdLeft(), 1, Integer.MAX_VALUE) : 0,
                holding ? Math.clamp(Math.max(target.holdTicks(), target.holdLeft()), 1, Integer.MAX_VALUE) : 0,
                pos.blockX(), pos.blockY(), pos.blockZ(), view.squad(), view.map(), target == null ? "" : target.name(),
                bearing, target == null ? "" : target.hint(),
                PlainTextComponentSerializer.plainText().serialize(view.compass()).strip(), mates);
    }

    static Frame render(View view, boolean loaded) {
        long seconds = Math.ceilDiv(Math.max(0, view.ticksLeft()), 20L);
        boolean urgent = seconds <= 60;
        Target target = view.target();
        boolean holding = target != null && target.holdLeft() > 0 && target.holdTicks() > 0;
        var title = Component.text().append(Component.text(shorten(view.map(), 7), TEXT)).append(DIVIDER)
                .append(number(clock(seconds), urgent ? DANGER : ACCENT, loaded)).append(DIVIDER);
        BossBar.Color color = urgent ? BossBar.Color.RED : BossBar.Color.BLUE;
        float progress = ratio(seconds, Math.ceilDiv(view.durationTicks(), 20L));
        if (target == null) {
            title.append(Component.text("暂无可用撤离点", MUTED));
        } else if (target.blocked()) {
            title.append(Component.text(shorten(target.name(), 9) + "  ", TEXT))
                    .append(Component.text(target.hint(), ACCENT));
        } else if (holding) {
            color = BossBar.Color.GREEN;
            progress = 1 - ratio(target.holdLeft(), target.holdTicks());
            title.append(Component.text(shorten(target.name(), 9) + "  撤离中 ", OK))
                    .append(number(Math.ceilDiv(target.holdLeft(), 20L) + "秒", OK, loaded));
        } else {
            Pos pos = view.position();
            title.append(Component.text(shorten(target.name(), 9) + "  ", TEXT))
                    .append(number(direction(pos, target.center(), loaded), OK, loaded))
                    .append(number("  " + metres(pos, target.center()) + "米", OK, loaded));
        }

        if (target != null && !target.blocked() && !target.hint().isEmpty()) {
            title.append(DIVIDER).append(Component.text(target.hint(), ACCENT));
        } else if (!view.compass().equals(Component.empty())) {
            title.append(DIVIDER).append(view.compass());
        }

        Pos pos = view.position();
        var strip = Component.text().append(number("X " + pos.blockX() + "  Y " + pos.blockY() + "  Z " + pos.blockZ(), TEXT, loaded))
                .append(DIVIDER).append(Component.text("小队 " + view.squad(), ACCENT));
        if (view.mates().isEmpty()) strip.append(Component.text("  单人", MUTED));
        for (Mate mate : view.mates()) {
            strip.append(Component.text("  " + shorten(mate.name(), 7) + " ", TEXT));
            if (mate.position() == null) strip.append(Component.text("断线", ACCENT));
            else strip.append(number(metres(pos, mate.position()) + "m", OK, loaded));
        }
        if (loaded) {
            title.font(LABELS);
            strip.font(LABELS);
        }
        return new Frame(title.build(), color, progress, strip.build());
    }

    private static Component number(String value, TextColor color, boolean loaded) {
        Component text = Component.text(value, color);
        return loaded ? text.font(DIGITS) : text;
    }

    // Minecraft yaw zero faces +Z and grows clockwise. Do not invent a heading directly above an exit.
    static String direction(Pos from, Pos to, boolean loaded) {
        double dx = to.x() - from.x(), dz = to.z() - from.z();
        if (dx * dx + dz * dz < 0.25) return to.y() > from.y() ? "上方" : to.y() < from.y() ? "下方" : "此处";
        double angle = Math.toDegrees(Math.atan2(-dx, dz)) - from.yaw();
        int sector = Math.floorMod((int) Math.floor((angle + 22.5) / 45), 8);
        return (loaded ? ARROWS[sector] + " " : "") + DIRECTIONS[sector];
    }

    static int metres(Pos from, Pos to) {
        return (int) Math.ceil(from.distance(to));
    }

    private static float ratio(long left, long total) {
        return total <= 0 ? 0 : Math.clamp((float) left / total, 0, 1);
    }

    static String clock(long seconds) {
        return (seconds < 600 ? "0" : "") + seconds / 60 + (seconds % 60 < 10 ? ":0" : ":") + seconds % 60;
    }

    static String shorten(String text, int limit) {
        return text.codePointCount(0, text.length()) <= limit ? text : text.substring(0, text.offsetByCodePoints(0, limit - 1)) + "…";
    }
}
