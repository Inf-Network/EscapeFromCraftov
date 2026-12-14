package net.infnetwork.snowball.craftov.minestom.replay;

import net.infnetwork.snowball.craftov.minestom.encounter.RaidAccess;
import net.minestom.server.entity.GameMode;
import net.minestom.server.entity.Player;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.UUID;
import java.util.function.Function;

/** Identify only the seat being followed. Projected actors and the camera stay anonymous. */
final class SpectatorLabels {
    private final UUID owner;
    private final List<UUID> roster;
    private final Function<Player, @Nullable String> seatName;

    SpectatorLabels(UUID owner, List<UUID> roster, Function<Player, @Nullable String> seatName) {
        this.owner = owner;
        this.roster = List.copyOf(roster);
        this.seatName = seatName;
    }

    record Target(Player player, int number, String name) {
        String label() {
            String seat = number + " 号";
            return "正在观战队友 " + (name.isEmpty() ? seat : name + "（" + seat + "）");
        }

        String hint() { return label() + " · 按 Shift 返回大厅"; }
    }

    /** A command can arrive between a disconnect and the next camera tick. Recheck before naming. */
    @Nullable Target current(RaidAccess access, @Nullable Player player) {
        if (player == null || owner.equals(player.getUuid()) || player.getInstance() != access.world()
                || !access.world().isRegistered() || !player.isOnline() || player.isRemoved()
                || player.isInvisible() || player.getGameMode() == GameMode.SPECTATOR) return null;
        int index = roster.indexOf(player.getUuid());
        if (index < 0 || !access.active(player)) return null;
        String name = seatName.apply(player);
        if (name == null) return null;
        // A missing or unsafe public label may only fall back to the original squad number.
        if (name.isBlank() || name.length() > 16 || name.codePoints().anyMatch(c -> Character.isISOControl(c)
                || Character.isWhitespace(c) || c == '§' || Character.getType(c) == Character.FORMAT)) name = "";
        return new Target(player, index + 1, name);
    }

    @Nullable Target next(RaidAccess access) {
        for (Player candidate : access.players()) {
            var next = current(access, candidate);
            if (next != null) return next;
        }
        return null;
    }
}
