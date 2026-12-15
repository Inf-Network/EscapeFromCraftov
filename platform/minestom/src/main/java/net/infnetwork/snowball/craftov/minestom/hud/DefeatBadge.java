package net.infnetwork.snowball.craftov.minestom.hud;

import net.infnetwork.snowball.craftov.minestom.ContentTables;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.format.TextColor;
import org.jspecify.annotations.Nullable;

import java.util.Map;

/** Only committed scores advance the personal streak. The badge can fade before the streak expires. */
record DefeatBadge(int count, long at) {
    private static final long WINDOW = ticks("streak-seconds", 6);
    private static final long LIFETIME = ticks("badge-seconds", 2.5);

    private static long ticks(String key, double fallback) {
        var hud = ContentTables.CONFIG.get("hud");
        Object feed = hud instanceof Map<?, ?> map ? map.get("feed") : null;
        Object value = feed instanceof Map<?, ?> map ? map.get(key) : null;
        return Math.max(0, Math.round((value instanceof Number n ? n.doubleValue() : fallback) * 20));
    }

    static DefeatBadge next(@Nullable DefeatBadge last, long now) {
        return new DefeatBadge(last == null || now - last.at > WINDOW ? 1 : last.count + 1, now);
    }

    boolean expired(long now) { return now - at > Math.max(WINDOW, LIFETIME); }
    boolean visible(long now) { return now - at <= LIFETIME; }
    boolean faded(long previous, long now) { return visible(previous) && !visible(now); }

    Sound sound(boolean packed) {
        int tier = Math.min(count, 6);
        return packed ? Sound.sound(Key.key("craftov:kill." + tier), Sound.Source.PLAYER, 1f, 1f)
                : Sound.sound(Key.key("minecraft:block.note_block.bell"), Sound.Source.PLAYER, .65f, .8f + tier * .15f);
    }

    void draw(OverlayAtlas layer) {
        String text = switch (count) {
            case 1 -> "击败";
            case 2 -> "双杀";
            case 3 -> "三杀";
            case 4 -> "四杀";
            case 5 -> "五杀";
            default -> count + " 连杀 · 无人能挡";
        };
        float intensity = Math.clamp((count - 2) / 4f, 0f, 1f);
        int color = TextColor.lerp(intensity, TextColor.color(0xF2B544), TextColor.color(0xE5484D)).value();
        layer.center("1_67", 190, color, text);
    }
}
