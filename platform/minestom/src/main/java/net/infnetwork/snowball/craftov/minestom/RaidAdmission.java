package net.infnetwork.snowball.craftov.minestom;

import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.title.Title;

import java.time.Duration;

/** One landing announcement per seat. Reconnecting players go straight back to their existing HUD. */
final class RaidAdmission {
    private static final System.Logger LOG = System.getLogger(RaidAdmission.class.getName());
    private static final TextColor GOLD = TextColor.color(0xF2C94C);
    private static final TextColor GREY = TextColor.color(0xCDD4DB);
    private static final Title.Times LANDING = Title.Times.times(Duration.ofMillis(100),
            Duration.ofMillis(1100), Duration.ofMillis(300));
    private static final int DISPLAY_TICKS = 30;
    private boolean announced;
    private long clearBefore;

    boolean landed(Audience player, boolean packed, String map, String tier, int squad, int members,
                   long tick, long end, RaidExits exits) {
        return landed(player, packed, map, tier, squad, members, tick, end, exits, false);
    }

    /** Only the first landing may extend the player's navigation line with guide instructions. */
    boolean landed(Audience player, boolean packed, String map, String tier, int squad, int members,
                   long tick, long end, RaidExits exits, boolean compact) {
        if (announced || tick >= end) return false;
        announced = true;
        clearBefore = tick + DISPLAY_TICKS;
        // A lost client connection must not abort the seat lifecycle or leave a second ticket.
        try {
            announce(player, packed, map, tier, squad, members, tick, end, exits, compact);
        } catch (RuntimeException error) {
            LOG.log(System.Logger.Level.WARNING, "Could not show the raid briefing", error);
        }
        return true;
    }

    // Extend the existing location message. Lever departures have a shared clock, unlike
    // the personal countdown at the permanent exit named just before this hint.
    static String directions(boolean guide) {
        return guide ? "新手指引 · /cv exits 查看撤离点，导航箭头指向最近可用点。进入常驻撤离区等待读秒，离开该区会重置读秒。"
                : "/cv exits 查看全部撤离点";
    }

    private static void announce(Audience player, boolean packed, String map, String tier, int squad,
                                 int members, long tick, long end, RaidExits exits, boolean compact) {
        String difficulty = TerminalMenu.Tier.valueOf(tier).label;
        String location = map + " · " + difficulty;
        // Vanilla scales subtitles by two. Preserve the squad even on a 320-wide display.
        String shortMap = map.codePointCount(0, map.length()) > 5
                ? map.substring(0, map.offsetByCodePoints(0, 4)) + "…" : map;
        // The enhanced left-hand vitals panel reaches the subtitle on short screens.
        String subtitle = compact ? "小队 " + squad : shortMap + " · " + difficulty + " · 小队 " + squad;
        player.showTitle(Title.title(Component.text("行动开始", GOLD), Component.text(subtitle, GREY), LANDING));
        player.playSound(Sound.sound(Key.key(packed ? "craftov:ui.deploy" : "minecraft:block.note_block.chime"),
                Sound.Source.MASTER, packed ? 1f : .6f, 1f));
        long selected = exits.gates.stream().filter(gate -> gate.available).count();
        long seconds = Math.ceilDiv(end - tick, 20);
        String remaining = seconds / 60 + "分" + seconds % 60 + "秒";
        player.sendMessage(Component.text("行动简报", GOLD, TextDecoration.BOLD)
                .append(Component.text(" · " + location + " · " + members + "人小队 · 剩余 " + remaining
                        + " · 本局抽中 " + selected + " 个撤离点", GREY).decoration(TextDecoration.BOLD, false)));
    }

    void clear(Audience player, long tick) {
        if (tick >= clearBefore) return;
        clearBefore = 0;
        try {
            player.clearTitle();
        } catch (RuntimeException error) {
            LOG.log(System.Logger.Level.WARNING, "Could not clear the raid briefing", error);
        }
    }
}
