package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.minestom.hud.RaidHud;
import net.infnetwork.snowball.craftov.minestom.world.RaidBlocks;
import net.infnetwork.snowball.craftov.minestom.world.ExitLayout.Type;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.minestom.server.coordinate.Point;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.coordinate.Vec;
import net.minestom.server.entity.Player;
import net.minestom.server.instance.Instance;
import net.minestom.server.network.packet.server.SendablePacket;
import net.minestom.server.network.packet.server.play.ParticlePacket;
import net.minestom.server.particle.Particle;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/** Vanilla clients see the same markers and departure information without the optional HUD pack. */
final class ExitView {
    private ExitView() {}

    private static TextColor color(RaidExits.State state) {
        return TextColor.color(switch (state) {
            case SHUT -> 0x5A5A5A;
            case WAITING -> 0xFFAA3C;
            case OPEN -> 0x50E678;
        });
    }

    private static final String ARROWS = "↑↗→↘↓↙←↖";
    private static final String[] CARDINAL = {"北", "东北", "东", "东南", "南", "西南", "西", "西北"};

    private static int bearing(Pos pos, Point target) {
        double yaw = Math.toDegrees(Math.atan2(pos.x() - target.x(), target.z() - pos.z()));
        return Math.floorMod(Math.round((yaw - pos.yaw()) / 45), 8);
    }

    // Show the other bearings without competing with a hold or a personal blocker.
    static Component compass(RaidExits.Update update, Pos pos) {
        if (update.step() != null || update.points().size() <= 1) return Component.empty();
        var directions = new RaidExits.State[8];
        for (var point : update.points()) {
            if (point.window().state() == RaidExits.State.SHUT) continue;
            int index = bearing(pos, point.gate().exit.center());
            if (directions[index] != RaidExits.State.OPEN) {
                directions[index] = point.blocked() == null ? RaidExits.State.OPEN : RaidExits.State.WAITING;
            }
        }
        var result = Component.text();
        for (int i = -4; i < 4; i++) {
            int index = Math.floorMod(i, 8);
            if (directions[index] == null) continue;
            result.append(Component.text(" " + ARROWS.charAt(index), directions[index] == RaidExits.State.OPEN
                    ? NamedTextColor.GREEN : NamedTextColor.GRAY));
        }
        return result.build();
    }

    private static String direction(Pos pos, Point target) {
        return ARROWS.charAt(bearing(pos, target)) + " " + (int) Math.ceil(pos.distance(target)) + " 米";
    }

    /** The arrow turns with the player. The cardinal label is fixed to the map. */
    static String guidance(Pos pos, Point target) {
        if (pos.x() == target.x() && pos.z() == target.z()) {
            double dy = target.y() - pos.y();
            if (dy == 0) return "当前位置 · 0 米";
            return (dy > 0 ? "正上方" : "正下方") + " · " + (int) Math.ceil(Math.abs(dy)) + " 米";
        }
        return direction(pos, target) + " · " + CARDINAL[bearing(pos.withYaw(180), target)];
    }

    static RaidHud.@Nullable Target target(RaidExits.Update update, int switchSeconds) {
        var step = update.step();
        var point = step == null ? update.nearest() : step.point();
        if (point == null) return null;
        var gate = point.gate();
        var exit = gate.exit;
        if (point.blocked() != null) {
            return new RaidHud.Target(exit.name(), exit.center(), 0, 0, point.blocked(), true);
        }
        var hints = new ArrayList<String>();
        if (update.left()) hints.add("已离开撤离区域");
        if (exit.fee() > 0) hints.add("付费 ◈" + exit.fee());
        if (exit.capacity() > 0) hints.add("余 " + gate.remaining() + "/" + exit.capacity() + " 人");
        if (exit.type() == Type.NO_BACKPACK) hints.add("禁背包");
        Long until = point.window().departure();
        if (until != null) {
            hints.add(step == null ? "电闸 " + Math.ceilDiv(until - point.window().tick(), 20L) + "秒后出发" : "电闸发车");
        }
        if (point.window().closesIn() > 0) hints.add(point.window().closesIn() + "秒后关闭");
        // A late arrival shares the lever's original clock, not the map's individual hold time.
        long total = (until == null ? exit.seconds() : switchSeconds) * 20L;
        return new RaidHud.Target(exit.name(), exit.center(), step == null ? 0 : step.ticksLeft(), total,
                String.join(" · ", hints), false);
    }

    static void list(Player player, RaidExits exits, long now, RaidExits.Access access) {
        player.sendMessage("撤离点情报 · 余额 ◈" + access.balance());
        for (var gate : exits.gates) {
            var exit = gate.exit;
            var point = exits.option(gate, now, access);
            var status = point.blocked();
            String detail = direction(player.getPosition(), exit.center()) + " · " + exit.type().label + " · "
                    + (status == null ? "已开放" : status);
            if (exit.type() != Type.SWITCH) detail += " · 等待 " + exit.seconds() + " 秒";
            if (exit.fee() > 0) detail += " · 费用 ◈" + exit.fee();
            if (exit.capacity() > 0) detail += " · 剩余 " + gate.remaining() + "/" + exit.capacity() + " 人";
            if (point.window().closesIn() > 0) detail += " · " + point.window().closesIn() + " 秒后关闭";
            if (gate.lever != null && gate.available) {
                var until = point.window().departure();
                detail += " · " + gate.lever.name() + coords(gate.lever.block());
                if (until != null) detail += " · " + Math.max(0, (until - now + 19) / 20) + " 秒后出发";
            }
            player.sendMessage(Component.text("◆ " + exit.name() + coords(exit.center()) + " · " + detail,
                    color(point.window().state())));
        }
    }

    static String coords(Point p) {
        return " (" + p.blockX() + " " + p.blockY() + " " + p.blockZ() + ")";
    }

    static void tick(Instance world, RaidExits exits, RaidBlocks blocks, long now, int range) {
        for (var gate : exits.gates) {
            if (exits.justOpened(gate, now)) {
                world.playSound(Sound.sound(Key.key("craftov:extract.open"), Sound.Source.MASTER, .9f, 1f));
                world.sendMessage(Component.text("撤离点 " + gate.exit.name() + " 现已开放"
                        + (gate.exit.capacity() > 0 ? "，仅限 " + gate.exit.capacity() + " 人" : "")));
            }
            if (now % 10 == 0 && !world.getPlayers().isEmpty()) draw(world, exits, gate, now, range);
        }
        for (var lever : exits.switches.values()) {
            Long until = exits.departure(lever);
            if (until == null) continue;
            if (now >= until) blocks.power(lever.block(), false);
        }
    }

    private static final int BEAM_LAYERS = 8;
    private static final double BEAM_STEP = 1.5;
    private static final Vec BEAM_SPREAD = new Vec(.05, .2, .05);

    // Dust lingers after a packet is delivered. Stop sending layers near eye height
    // on approach, before the viewer reaches the column. Other floors keep their cue.
    static int hiddenLayers(Pos center, Pos viewer, double eyeHeight) {
        double dx = viewer.x() - center.x(), dz = viewer.z() - center.z();
        if (dx * dx + dz * dz > 8 * 8) return 0;
        double eye = viewer.y() - center.y() + eyeHeight;
        int mask = 0;
        for (int i = 0; i < BEAM_LAYERS; i++) {
            if (Math.abs(eye - i * BEAM_STEP) <= 1.25) mask |= 1 << i;
        }
        return mask;
    }

    private static void draw(Instance world, RaidExits exits, RaidExits.Gate gate, long now, int range) {
        var state = exits.state(gate, now);
        Pos c = gate.exit.center();
        var tint = color(state);
        List<Player> near = world.getPlayers().stream()
                .filter(p -> p.getPosition().distanceSquared(c) <= (double) range * range).toList();
        if (!near.isEmpty()) {
            var dust = Particle.DUST.withProperties(tint, 1.3f);
            var ring = new ArrayList<SendablePacket>(24);
            for (int i = 0; i < 24; i++) {
                double angle = i * Math.PI / 12 + now * 0.02;
                Pos pos = c.add(Math.cos(angle) * gate.exit.radius(), .15, Math.sin(angle) * gate.exit.radius());
                ring.add(new ParticlePacket(dust, true, true, pos, Vec.ZERO, 0, 1));
            }
            for (Player player : near) player.sendPackets(ring);
        }
        if (state != RaidExits.State.SHUT) {
            var dust = Particle.DUST.withProperties(tint, 2f);
            var beam = new ArrayList<SendablePacket>(BEAM_LAYERS);
            for (int i = 0; i < BEAM_LAYERS; i++) {
                beam.add(new ParticlePacket(dust, true, true, c.add(0, i * BEAM_STEP, 0), BEAM_SPREAD, 0, 1));
            }
            for (Player player : world.getPlayers()) {
                int hidden = hiddenLayers(c, player.getPosition(), player.getEyeHeight());
                if (hidden == 0) player.sendPackets(beam);
                else for (int i = 0; i < BEAM_LAYERS; i++) {
                    if ((hidden & (1 << i)) == 0) player.sendPacket(beam.get(i));
                }
            }
        }
    }
}
