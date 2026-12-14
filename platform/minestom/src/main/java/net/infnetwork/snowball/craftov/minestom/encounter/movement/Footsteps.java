package net.infnetwork.snowball.craftov.minestom.encounter.movement;

import net.infnetwork.snowball.craftov.minestom.encounter.RaidAccess;
import net.infnetwork.snowball.craftov.minestom.world.RaidBlocks;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.Player;
import net.minestom.server.instance.block.Block;
import org.jspecify.annotations.Nullable;

import java.util.concurrent.ThreadLocalRandom;

/** Distance-based steps. Air travel accrues a stride, paid only on touching down. */
final class Footsteps {
    static final MovementRules.Steps RULE = MovementRules.INSTANCE.steps;
    enum Kind { WALK, RUN, LAND, SLIDE }
    private @Nullable Pos last;
    private double walked, top, rise;
    private boolean grounded;

    @Nullable Kind step(Pos at, boolean ground, boolean silent, boolean sprint) {
        var from = last;
        last = at;
        double dy = from == null ? 0 : at.y() - from.y();
        double moved = from == null ? 0 : Math.hypot(at.x() - from.x(), at.z() - from.z());
        if (from == null || moved > 4 || Math.abs(dy) > 4 || silent) {
            walked = rise = 0;
            grounded = ground;
            top = at.y();
            return null;
        }
        boolean bounced = !grounded && rise < -.001 && dy > .001;
        if (Math.abs(dy) > .001) rise = dy;
        walked += moved;
        if (!ground && !bounced) {
            top = grounded ? at.y() : Math.max(top, at.y());
            grounded = false;
            return null;
        }
        boolean landing = !grounded;
        if (landing) {
            double fall = top - (bounced ? from.y() : at.y());
            top = at.y();
            grounded = !bounced;
            if (fall >= RULE.fall) {
                walked = 0;
                return Kind.LAND;
            }
        }
        if (walked < RULE.stride) return null;
        walked = landing ? 0 : walked % RULE.stride;
        return sprint ? Kind.RUN : Kind.WALK;
    }

    private static boolean tagged(Block block, String tag) {
        var group = Block.staticRegistry().getTag(Key.key(tag));
        return group != null && group.contains(block.defaultState());
    }

    static String surface(Block block) {
        String name = block.key().value();
        if (tagged(block, "wool") || tagged(block, "wool_carpets")) return "cloth";
        if (name.contains("snow")) return "snow";
        if (tagged(block, "sand")) return "sand";
        if (name.contains("gravel")) return "gravel";
        if (tagged(block, "dirt") || tagged(block, "leaves") || name.contains("grass") || name.contains("mud")
                || name.contains("moss") || name.contains("hay") || name.contains("farmland") || name.contains("path")) return "grass";
        if (tagged(block, "planks") || tagged(block, "logs") || tagged(block, "wooden_slabs")
                || tagged(block, "wooden_stairs") || tagged(block, "wooden_trapdoors") || tagged(block, "wooden_doors")
                || name.contains("barrel") || name.contains("chest") || name.contains("scaffold")
                || name.contains("bookshelf") || name.contains("crafting")) return "wood";
        if (name.contains("iron") || name.contains("copper") || name.contains("chain") || name.contains("anvil")
                || name.contains("hopper") || name.contains("cauldron") || name.contains("grate")
                || name.contains("netherite") || name.contains("gold_block") || name.contains("heavy_core")) return "metal";
        return "stone";
    }

    static double range(Kind kind, boolean sneak) {
        return range(RULE, kind, sneak);
    }

    static double range(MovementRules.Steps rule, Kind kind, boolean sneak) {
        if (!rule.enabled) return 0;
        return switch (kind) {
            case WALK -> sneak ? rule.sneak : rule.walk;
            case RUN -> sneak ? rule.sneak : rule.sprint;
            case LAND -> rule.land;
            case SLIDE -> rule.slide;
        };
    }

    /** Keep the emitted position and range for one four-tick guard update interval. */
    record Cue(Pos feet, Kind kind, double range, long tick) {
        double audibleGain(@Nullable RaidBlocks blocks, Pos ear) {
            double distance = feet.distance(ear);
            if (distance >= range) return 0;
            double gain = Footsteps.gain(kind, range, distance, occluded(blocks, ear, feet));
            return gain > .01 ? gain : 0;
        }
    }

    static boolean occluded(@Nullable RaidBlocks blocks, Pos ear, Pos feet) {
        var line = feet.sub(ear).asVec();
        double d = line.length();
        if (blocks == null || d < 1) return false;
        var hit = blocks.first(ear, line.mul((d - .5) / d));
        return hit != null && blocks.getBlock(hit).registry().occludes();
    }

    static double gain(Kind kind, double range, double distance, boolean wall) {
        double reach = wall ? range * RULE.wall : range;
        if (distance >= reach) return 0;
        double volume = switch (kind) {
            case WALK -> .55;
            case RUN -> .75;
            case LAND -> .9;
            case SLIDE -> .85;
        };
        return volume * Math.pow(1 - distance / reach, 1.4);
    }

    static @Nullable Cue play(RaidAccess access, Player player, Pos at, Kind kind, long tick) {
        double range = range(kind, player.isSneaking());
        boolean slide = kind == Kind.SLIDE;
        if (!RULE.enabled || range <= 0) return null;
        Pos feet = at.add(0, .1, 0);
        float pitch = (float) ((slide || kind == Kind.WALK ? 1 : .92)
                + (ThreadLocalRandom.current().nextDouble() - .5) * (slide ? .1 : .12));
        Key key;
        if (slide) {
            key = Key.key("craftov:move.slide");
            player.playSound(Sound.sound(key, Sound.Source.PLAYER, .6f, pitch), feet.x(), feet.y(), feet.z());
        } else {
            var blocks = access.blocks();
            if (blocks == null) return null;
            Block floor = blocks.getBlock(at);
            if (!floor.compare(Block.SNOW) && !tagged(floor, "wool_carpets")) floor = blocks.getBlock(at.sub(0, .2, 0));
            key = Key.key("craftov:step." + surface(floor) + "." + kind.name().toLowerCase(java.util.Locale.ROOT));
        }
        var cue = new Cue(feet, kind, range, tick);
        for (Player listener : access.players()) {
            if (listener == player || listener.getInstance() != access.world() || !access.active(listener)) continue;
            Pos ear = listener.getPosition().add(0, listener.getEyeHeight(), 0);
            double gain = cue.audibleGain(access.blocks(), ear);
            if (gain == 0) continue;
            double distance = feet.distance(ear);
            // Preserve direction but keep the source inside vanilla's attenuation radius.
            Pos source = distance <= 4 ? feet : ear.add(feet.sub(ear).asVec().mul(4 / distance));
            float volume = (float) Math.min(1, gain / (1 - Math.min(distance, 4) / 16));
            listener.playSound(Sound.sound(key, Sound.Source.PLAYER, volume, pitch), source.x(), source.y(), source.z());
        }
        return cue;
    }
}
