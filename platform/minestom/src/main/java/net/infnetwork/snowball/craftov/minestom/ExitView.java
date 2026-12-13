package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.minestom.world.ExitLayout.Lever;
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
import net.minestom.server.network.packet.server.play.BlockChangePacket;
import net.minestom.server.network.packet.server.play.ParticlePacket;
import net.minestom.server.particle.Particle;

import java.util.ArrayList;
import java.util.Comparator;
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

    private static int bearing(Pos pos, Point target) {
        double yaw = Math.toDegrees(Math.atan2(pos.x() - target.x(), target.z() - pos.z()));
        return Math.floorMod(Math.round((yaw - pos.yaw()) / 45), 8);
    }

    // A compact vanilla compass. When two points share a bearing, show the open one.
    static Component compass(RaidExits exits, Pos pos, long now) {
        var directions = new RaidExits.State[8];
        for (var gate : exits.gates) {
            var state = exits.state(gate, now);
            if (state == RaidExits.State.SHUT) continue;
            int index = bearing(pos, gate.exit.center());
            if (directions[index] != RaidExits.State.OPEN) directions[index] = state;
        }
        var result = Component.text();
        for (int i = -4; i < 4; i++) {
            int index = Math.floorMod(i, 8);
            if (directions[index] == null) continue;
            result.append(Component.text("◆" + ARROWS.charAt(index) + " ", directions[index] == RaidExits.State.OPEN
                    ? NamedTextColor.GREEN : NamedTextColor.GRAY));
        }
        return result.build();
    }

    private static String direction(Pos pos, Point target) {
        return ARROWS.charAt(bearing(pos, target)) + " " + (int) Math.ceil(pos.distance(target)) + " 米";
    }

    static String nearest(RaidExits exits, Pos pos, long now) {
        return exits.gates.stream().filter(g -> exits.state(g, now) == RaidExits.State.OPEN)
                .min(Comparator.comparingDouble(g -> pos.distanceSquared(g.exit.center())))
                .map(g -> g.exit.name() + " " + direction(pos, g.exit.center())).orElse("暂无已开放的撤离点");
    }

    static void list(Player player, RaidExits exits, long now, RaidExits.Access access) {
        player.sendMessage("撤离点情报 · 余额 ◈" + access.balance());
        for (var gate : exits.gates) {
            var exit = gate.exit;
            var status = exits.blocker(gate, now, access);
            String detail = direction(player.getPosition(), exit.center()) + " · " + exit.type().label + " · "
                    + (status == null ? "已开放" : status);
            if (exit.type() != Type.SWITCH) detail += " · 等待 " + exit.seconds() + " 秒";
            if (exit.fee() > 0) detail += " · 费用 ◈" + exit.fee();
            if (exit.capacity() > 0) detail += " · 剩余 " + gate.remaining() + "/" + exit.capacity() + " 人";
            if (exit.closes() > exits.elapsed(now)) detail += " · " + (exit.closes() - exits.elapsed(now)) + " 秒后关闭";
            if (gate.lever != null && gate.available) {
                var until = exits.departure(gate.lever);
                detail += " · " + gate.lever.name() + coords(gate.lever.block());
                if (until != null) detail += " · " + Math.max(0, (until - now + 19) / 20) + " 秒后出发";
            }
            player.sendMessage(Component.text("◆ " + exit.name() + coords(exit.center()) + " · " + detail,
                    color(exits.state(gate, now))));
        }
    }

    private static String coords(Point p) {
        return " (" + p.blockX() + " " + p.blockY() + " " + p.blockZ() + ")";
    }

    static void tick(Instance world, RaidExits exits, long now, int range) {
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
            if (now >= until || now % 20 == 0) power(world, lever, now < until);
        }
    }

    // Chunk resends and reconnects can restore the unpowered template, so refresh active levers.
    static void power(Instance world, Lever lever, boolean active) {
        if (world.getChunkAt(lever.block()) == null) return;
        var block = world.getBlock(lever.block());
        if (block.getProperty("powered") == null) return;
        var packet = new BlockChangePacket(lever.block(), block.withProperty("powered", Boolean.toString(active)));
        for (Player player : world.getPlayers()) player.sendPacket(packet);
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
            var beam = new ArrayList<SendablePacket>(8);
            for (int i = 0; i < 8; i++) {
                beam.add(new ParticlePacket(dust, true, true, c.add(0, i * 1.5, 0), new Vec(.05, .2, .05), 0, 1));
            }
            for (Player player : world.getPlayers()) player.sendPackets(beam);
        }
    }
}
