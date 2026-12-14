package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.minestom.escort.Contracts;
import net.infnetwork.snowball.craftov.storage.EscortPayment;
import net.minestom.server.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/** The terminal owns the single-use buttons. Commands and clicks share every lobby check. */
final class EscortMenu {
    private static final int PAGE = 9;
    private final Game game;
    private final Accounts accounts;
    private final Contracts contracts;
    private final TerminalMenu terminal;
    private final Parties parties;
    private final Map<UUID, Player> online;

    EscortMenu(Game game, TerminalMenu terminal, Accounts accounts, Parties parties, Map<UUID, Player> online) {
        this.game = game;
        this.accounts = accounts;
        this.contracts = accounts.contracts();
        this.terminal = terminal;
        this.parties = parties;
        this.online = online;
    }

    void command(Player p, String[] args) {
        if (game.lobbyEditor(p) == null) {
            p.sendMessage("请先回到大厅并取消匹配，等待当前操作结束。");
            return;
        }
        var id = p.getUuid();
        if (args.length == 1) show(p, 0);
        else if (args.length == 3 && args[1].equalsIgnoreCase("create") && args[2].matches("[0-9]{1,6}")) {
            edit(p, new Contracts.Edit(id, game.terminalName(id), Long.parseLong(args[2]), null));
        } else if (args.length == 3 && args[1].equalsIgnoreCase("accept")) accept(p, args[2]);
        else if (args.length == 2 && args[1].equalsIgnoreCase("cancel")) {
            var job = contracts.current(id);
            if (job == null || !job.client().equals(id)) p.sendMessage("你没有护航委托。");
            else edit(p, new Contracts.Edit(id, job.name(), job.reward(), job.id()));
        } else p.sendMessage("/cv escort · create <20000|50000|100000|250000> · accept <编号> · cancel");
    }

    private void show(Player p, int pageIndex) {
        var profile = game.lobbyEditor(p);
        if (profile == null) return;
        var guardRoster = parties.snapshot(p.getUuid());
        var jobs = contracts.listings();
        int index = Math.min(pageIndex, Math.max(0, jobs.size() - 1) / PAGE);
        var page = new TerminalDialog(null, "护航大厅 · 第 " + (index + 1) + " 页");
        var lines = new ArrayList<String>();
        lines.add("余额 ◈" + profile.money + " · 托管 ◈" + profile.escortEscrow);
        lines.add("最多两名护航者。仅同队出发者平分赏金，委托人未撤离时平分 " + Math.round(100 * Contracts.FAILURE) + "%，余款退回。");
        lines.add("出发前离队即放弃，出发后名单固定。每人同时限一份委托。");
        if (jobs.isEmpty()) lines.add("暂时没有护航委托。");
        for (var job : jobs.subList(index * PAGE, Math.min(jobs.size(), (index + 1) * PAGE))) {
            var guards = job.guards().stream().map(game::terminalName).collect(Collectors.joining("、"));
            String state = job.locked() ? "行动中" : job.guards().isEmpty() ? "等待护航" : "已接取";
            lines.add("#" + job.id() + " · " + job.name() + " · ◈" + job.reward() + " · " + state + " · " + job.guards().size() + "/2 " + guards);
            if (job.locked()) continue;
            if (job.client().equals(p.getUuid())) {
                page.button("取消 #" + job.id(), "退回全部赏金", () -> edit(p,
                        new Contracts.Edit(p.getUuid(), job.name(), job.reward(), job.id())));
            } else if (job.guards().size() < 2 && parties.member(job.client()) != null) {
                var clientRoster = parties.snapshot(job.client());
                boolean sameParty = clientRoster.members().contains(p.getUuid());
                if (!sameParty && !clientRoster.members().getFirst().equals(job.client())) continue;
                page.button("接取 #" + job.id(), "加入 " + job.name() + " 的小队", () -> {
                    // Joining can also remove the guard from a previous squad. Check both before either changes.
                    if (!guardRoster.equals(parties.snapshot(p.getUuid())) || parties.member(job.client()) == null
                            || !clientRoster.equals(parties.snapshot(job.client()))) {
                        p.sendMessage("小队已变化，请重新确认护航委托。");
                        show(p, index);
                        return;
                    }
                    accept(p, job.id());
                });
            }
        }
        page.rows("jobs", lines);
        for (long amount : Contracts.REWARDS) page.button("发布 ◈" + amount, "立即托管赏金",
                () -> edit(p, new Contracts.Edit(p.getUuid(), game.terminalName(p.getUuid()), amount, null)));
        if (index > 0) page.button("上一页", "", () -> show(p, index - 1));
        if ((index + 1) * PAGE < jobs.size()) page.button("下一页", "", () -> show(p, index + 1));
        page.button("刷新委托", "", () -> show(p, index));
        terminal.show(p, page, "返回终端", () -> terminal.main(p), () -> game.lobbyEditor(p) == profile);
    }

    private void edit(Player p, Contracts.Edit edit) {
        var profile = game.lobbyEditor(p);
        if (profile == null) return;
        var error = contracts.refusal(profile, edit);
        if (error != null) { p.sendMessage(error); return; }
        game.submitLobbyEdit(p, () -> accounts.escrow(edit), () -> {
            if (edit.cancel() != null) p.sendMessage("委托已取消，赏金已退回。");
            else {
                p.sendMessage("护航委托已发布，赏金 ◈" + edit.reward() + " 已托管。");
                for (var other : online.values()) if (p != other && game.canUseTerminal(other)) {
                    other.sendMessage(edit.name() + " 发布了护航委托，赏金 ◈" + edit.reward() + " · /cv escort");
                }
            }
            show(p, 0);
        });
    }

    private void accept(Player p, String id) {
        var error = contracts.accept(p.getUuid(), id, parties::escort);
        if (error != null) { p.sendMessage(error); return; }
        var job = contracts.current(p.getUuid());
        p.sendMessage("已接取 " + job.name() + " 的护航委托，赏金 ◈" + job.reward() + "。");
        online.get(job.client()).sendMessage(game.terminalName(p.getUuid()) + " 接取了你的护航委托！");
        show(p, 0);
    }

    void withdraw(List<UUID> signup) {
        for (var order : contracts.withdrawn(signup)) {
            var client = online.get(order.client());
            if (client == null) continue;
            var profile = game.lobbyEditor(client);
            if (profile == null || contracts.refusal(profile, order) != null) continue;
            game.submitLobbyEdit(client, () -> accounts.escrow(order),
                    () -> client.sendMessage("未能出发，护航委托已取消，赏金已退回。"));
        }
    }

    void paid(EscortPayment pay, boolean extracted) {
        var client = online.get(pay.client());
        if (client != null) client.sendMessage("护航委托已结算，退回 ◈" + pay.refund() + "。");
        pay.payouts().forEach((id, amount) -> {
            var guard = online.get(id);
            if (guard != null) guard.sendMessage((extracted ? "护航成功！" : "委托人未撤离，护航失败。") + "获得 ◈" + amount);
        });
    }
}
