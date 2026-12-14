package net.infnetwork.snowball.craftov.minestom.hud;

import net.infnetwork.snowball.craftov.core.hud.HudFrame;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextColor;
import net.minestom.server.network.packet.server.ServerPacket;
import net.minestom.server.network.packet.server.play.DisplayScoreboardPacket;
import net.minestom.server.network.packet.server.play.ResetScorePacket;
import net.minestom.server.network.packet.server.play.ScoreboardObjectivePacket;
import net.minestom.server.network.packet.server.play.UpdateScorePacket;
import net.minestom.server.scoreboard.Sidebar;

import java.util.List;
import java.util.function.Consumer;

/** The client owns one private sidebar. No shared teams, score holders or periodic unchanged packets. */
final class StatusPanel {
    static final String ID = "craftov_status";
    private static final TextColor GOLD = TextColor.color(0xF2C94C);
    private static final TextColor PALE = TextColor.color(0xE9E5DA);
    private static final TextColor MINT = TextColor.color(0x7FD1AE);
    private static final TextColor DANGER = TextColor.color(0xFF6565);
    private static final TextColor MUTED = TextColor.color(0xABB3BC);
    private static final Key FONT = Key.key("craftov:text");
    private final Component[] rows = new Component[6];
    private boolean shown;
    private boolean loaded;
    private RaidHud.Status previous;
    private List<RaidHud.Mate> previousTeam = List.of();

    void update(Consumer<ServerPacket> send, RaidHud.Status status, List<RaidHud.Mate> mates, boolean pack) {
        if (shown && loaded == pack && status.equals(previous) && sameTeam(mates)) return;
        if (!shown || loaded != pack) {
            loaded = pack;
            send.accept(new ScoreboardObjectivePacket(ID, (byte) (shown ? 2 : 0), label("行动状态", GOLD),
                    ScoreboardObjectivePacket.Type.INTEGER, Sidebar.NumberFormat.blank()));
        }
        int hp = status.health(), energy = status.stamina();
        line(send, 0, "生命", hp + " / 100", hp <= 30 ? DANGER : MINT);
        boolean tired = (status.flags() & HudFrame.TIRED) != 0;
        line(send, 1, "体力", tired ? "力竭" : energy + "%", tired || energy <= 20 ? DANGER : PALE);
        boolean heavy = (status.flags() & HudFrame.HEAVY) != 0;
        line(send, 2, "负重", heavy ? "超载" : "正常", heavy ? DANGER : PALE);
        if (status.skill().isEmpty()) remove(send, 3);
        else line(send, 3, status.skill(), status.cooldown() > 0 ? status.cooldown() + " 秒" : "就绪",
                status.cooldown() > 0 ? GOLD : MINT);
        for (int i = 0; i < 2; i++) {
            if (i >= mates.size()) {
                remove(send, i + 4);
                continue;
            }
            var mate = mates.get(i);
            String name = RaidHud.shorten(mate.name(), 8);
            if (mate.position() == null) line(send, i + 4, name, "断线", MUTED);
            else if (mate.down()) line(send, i + 4, name, "倒地", DANGER);
            else line(send, i + 4, name, mate.health() + "%", mate.health() <= 30 ? DANGER : MINT);
        }
        if (!shown) send.accept(new DisplayScoreboardPacket((byte) 1, ID));
        shown = true;
        previous = status;
        previousTeam = mates;
    }

    // Movement only changes the action bar distance, not a teammate's status here.
    private boolean sameTeam(List<RaidHud.Mate> mates) {
        if (mates.size() != previousTeam.size()) return false;
        for (int i = 0; i < mates.size(); i++) {
            var a = mates.get(i);
            var b = previousTeam.get(i);
            if (!a.name().equals(b.name()) || a.health() != b.health() || a.down() != b.down()
                    || (a.position() == null) != (b.position() == null)) return false;
        }
        return true;
    }

    private Component label(String text, TextColor color) {
        var value = Component.text(text, color);
        return loaded ? value.font(FONT) : value;
    }

    private void line(Consumer<ServerPacket> send, int index, String name, String text, TextColor color) {
        Component value = label(name + "   ", MUTED).append(label(text, color));
        if (value.equals(rows[index])) return;
        rows[index] = value;
        send.accept(new UpdateScorePacket("craftov:row_" + index, ID, rows.length - index, value, Sidebar.NumberFormat.blank()));
    }

    private void remove(Consumer<ServerPacket> send, int index) {
        if (rows[index] != null) {
            rows[index] = null;
            send.accept(new ResetScorePacket("craftov:row_" + index, ID));
        }
    }

    void close(Consumer<ServerPacket> send) {
        if (shown) send.accept(new ScoreboardObjectivePacket(ID, (byte) 1, null, null, null));
    }
}
