package net.infnetwork.snowball.craftov.minestom;

import net.minestom.server.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/** A lobby view of the live party. Only the current dialog owns the numbered actions. */
final class PartyMenu {
    private static final int PAGE = 6;
    private final Player viewer;
    private final Parties parties;
    private final LongSupplier clock;
    private final Consumer<TerminalDialog> show;

    PartyMenu(Player viewer, Parties parties, LongSupplier clock, Consumer<TerminalDialog> show) {
        this.viewer = viewer;
        this.parties = parties;
        this.clock = clock;
        this.show = show;
    }

    void open(int requested) {
        open(requested, "");
    }

    private void open(int requested, String feedback) {
        UUID self = viewer.getUuid();
        var roster = parties.group(self);
        boolean leader = self.equals(roster.getFirst());
        boolean locked = parties.locked(roster);
        var page = new TerminalDialog(null, "我的小队 · " + roster.size() + "/" + Parties.LIMIT);
        var lines = new ArrayList<String>();
        if (!feedback.isEmpty()) lines.add(feedback);
        for (int i = 0; i < roster.size(); i++) {
            UUID id = roster.get(i);
            String name = parties.name(id);
            lines.add((i == 0 ? "队长" : "队员 " + i) + " · " + name + (self.equals(id) ? "（你）" : ""));
            Player mate = parties.member(id);
            if (!locked && leader && i > 0 && mate != null) {
                page.button("移除队员 " + i, "移除 " + name, () -> edit(roster, 0,
                        () -> parties.manage(viewer, mate, "kick", clock.getAsLong())));
            }
        }
        if (locked) {
            lines.add("有队员忙碌中，暂时不能改动小队。");
        } else {
            long now = clock.getAsLong();
            var invite = parties.pending(self, now);
            if (invite != null && roster.size() == 1) {
                String name = parties.name(invite.leader());
                lines.add(name + " 邀请你加入小队 · 剩余 " + Math.ceilDiv(invite.expiry() - now, 20) + " 秒");
                page.button("接受邀请", "加入 " + name + " 的小队", () -> edit(roster, 0,
                        () -> parties.command(viewer, new String[]{"accept", invite.token().toString()}, clock.getAsLong())));
            }
            if (roster.size() > 1) {
                page.button("离开小队", leader ? "离开后由下一位队员接任队长" : "返回单人状态",
                        () -> edit(roster, 0, () -> parties.command(viewer, new String[]{"leave"}, clock.getAsLong())));
            }
            if (!leader) lines.add("由队长邀请队员和发起匹配。");
            else if (roster.size() >= Parties.LIMIT) lines.add("小队已满。");
            else candidates(page, lines, roster, requested);
        }
        page.rows("party", lines);
        page.button("刷新", "重新查看队员和邀请", () -> open(requested));
        show.accept(page);
    }

    private void candidates(TerminalDialog page, List<String> lines, List<UUID> roster, int requested) {
        var available = parties.candidates(viewer);
        if (available.isEmpty()) {
            lines.add("暂无可邀请的大厅玩家。");
            return;
        }
        int pages = Math.ceilDiv(available.size(), PAGE);
        int index = Math.clamp(requested, 0, pages - 1);
        lines.add("可邀请玩家 · 第 " + (index + 1) + "/" + pages + " 页");
        // Keep full names in wrapping body rows, not the fixed 92 px vanilla buttons.
        for (int i = 0; i < PAGE && index * PAGE + i < available.size(); i++) {
            Player target = available.get(index * PAGE + i);
            String name = parties.name(target.getUuid());
            lines.add((i + 1) + " · " + name);
            page.button("邀请 " + (i + 1), "邀请 " + name, () -> edit(roster, index,
                    () -> parties.manage(viewer, target, "invite", clock.getAsLong())));
        }
        if (index > 0) page.button("上一页", "", () -> open(index - 1));
        if (index + 1 < pages) page.button("下一页", "", () -> open(index + 1));
    }

    private void edit(List<UUID> roster, int index, Supplier<String> action) {
        var current = parties.group(viewer.getUuid());
        // A reconstructed group can have the same names but a different membership history.
        boolean same = roster.size() == 1 ? current.equals(roster) : current == roster;
        String result = same ? action.get() : "小队已变化，请重新确认。";
        viewer.sendMessage(result);
        open(index, result);
    }
}
