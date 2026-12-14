package net.infnetwork.snowball.craftov.minestom;

import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.jspecify.annotations.Nullable;

/** One raid clock consumes each warning once, regardless of player count, HUD or reconnects. */
final class RaidAlerts {
    private long lastSecond = Long.MAX_VALUE;

    record Cue(@Nullable Component message, Sound packed, Sound vanilla) {
        void send(Audience player, boolean loaded, boolean extracting) {
            // Chat leaves the HUD and action bar alone. Give the personal hold its whole sound channel.
            if (message != null) player.sendMessage(message);
            if (!extracting) player.playSound(loaded ? packed : vanilla);
        }
    }

    @Nullable Cue poll(long ticksLeft) {
        // Match the HUD's displayed seconds. Never replay a missed threshold or a skipped beat.
        long seconds = Math.ceilDiv(ticksLeft, 20L);
        if (seconds >= lastSecond) return null;
        lastSecond = seconds;
        if (seconds == 300) return warning(Component.text("行动剩余 5 分钟，请尽快撤离。", NamedTextColor.GOLD));
        if (seconds == 60) return warning(Component.text("行动剩余 60 秒 · 超时未撤离将视为失踪。", NamedTextColor.RED));
        if (seconds < 1 || seconds > 10) return null;
        float pitch = .9f + (10 - seconds) * .03f;
        return new Cue(null, sound("craftov:extract.final", .8f, pitch), sound("minecraft:block.note_block.pling", .8f, pitch));
    }

    private static Cue warning(Component message) {
        return new Cue(message, sound("craftov:raid.warning", .9f, 1f), sound("minecraft:block.note_block.bell", .9f, 1f));
    }

    private static Sound sound(String key, float volume, float pitch) {
        return Sound.sound(Key.key(key), Sound.Source.MASTER, volume, pitch);
    }
}
