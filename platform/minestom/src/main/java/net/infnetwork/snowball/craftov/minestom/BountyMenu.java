package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.minestom.bounty.Bounties;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import net.minestom.server.entity.Player;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.Map;
import java.util.UUID;

import static net.infnetwork.snowball.craftov.minestom.trader.Trader.money;

/** Lobby leaderboard. The button remembers a connection, not a mutable name or leaderboard position. */
final class BountyMenu {
    private static final int PAGE = 27;
    private final Game game;
    private final TerminalMenu terminal;
    private final Accounts accounts;
    private final Map<UUID, Player> online;
    private record Row(Player player, String name, Bounties.Mark mark) {}

    BountyMenu(Game game, TerminalMenu terminal, Accounts accounts, Map<UUID, Player> online) {
        this.game = game;
        this.terminal = terminal;
        this.accounts = accounts;
        this.online = online;
    }

    void open(Player viewer, int offset) {
        var owner = game.lobbyEditor(viewer);
        if (owner == null) {
            viewer.sendMessage("请在大厅未排队时查看悬赏榜。");
            return;
        }
        var rows = new ArrayList<Row>();
        for (var entry : online.entrySet()) {
            var mark = accounts.mark(entry.getKey(), true, false, 0);
            if (mark != null && entry.getValue().isOnline()) rows.add(new Row(entry.getValue(), game.terminalName(entry.getKey()), mark));
        }
        rows.sort(Comparator.<Row>comparingLong(row -> row.mark.total()).reversed().thenComparing(Row::name)
                .thenComparing(row -> row.mark.id()));
        var page = new TerminalDialog(null, "悬赏榜 · 余额 " + money(owner.money));
        var lines = new ArrayList<String>();
        lines.add("点击玩家追加 " + money(Bounties.STEP) + " 悬赏，行动中击败敌方目标可领取。");
        lines.add("♛ 排位第一自带 " + money(Bounties.HOUSE) + "，仅目标本人排位出发且战备达到 "
                + money(Bounties.MINIMUM) + " 时有效。每人每天一次，04:00 刷新。");
        int start = offset < rows.size() ? offset : 0;
        for (int i = start; i < Math.min(start + PAGE, rows.size()); i++) {
            var row = rows.get(i);
            String name = (row.mark.champion() ? "♛ " : "") + row.name;
            lines.add((i + 1) + " · " + name + " · " + money(row.mark.total()) + (row.player == viewer ? "（你）" : ""));
            if (row.player != viewer) page.button(row.name, "追加 " + money(Bounties.STEP), () -> place(viewer, row));
        }
        if (start > 0) page.button("上一页", "", () -> open(viewer, start - PAGE));
        if (start + PAGE < rows.size()) page.button("下一页", "", () -> open(viewer, start + PAGE));
        page.rows("board", lines);
        terminal.show(viewer, page, "返回终端", () -> terminal.main(viewer), () -> game.lobbyEditor(viewer) == owner);
    }

    private void place(Player payer, Row row) {
        UUID target = row.mark.id();
        if (online.get(target) != row.player || !row.player.isOnline()) {
            payer.sendMessage("目标已经离线，请刷新悬赏榜。");
            return;
        }
        if (!game.placeBounty(payer.getUuid(), target, reason -> {
            if (reason == null) {
                var mark = accounts.mark(target, true, false, 0);
                Player recipient = online.get(target);
                if (mark != null && recipient != null) {
                    recipient.sendMessage("有人追加了悬赏，当前共计 " + money(mark.total()) + "。");
                }
            }
            if (online.get(payer.getUuid()) != payer || !payer.isOnline()) return;
            if (reason == null) payer.playSound(Sound.sound(Key.key("craftov:ui.buy"), Sound.Source.MASTER, .8f, 1f));
            payer.sendMessage(reason == null ? "已追加悬赏 · " + row.name + " · " + money(Bounties.STEP) : reason);
            if (game.lobbyEditor(payer) != null) open(payer, 0);
        })) payer.sendMessage("双方正在处理其他操作，请稍后重试。");
    }
}
