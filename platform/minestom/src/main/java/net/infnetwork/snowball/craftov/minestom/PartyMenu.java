package net.infnetwork.snowball.craftov.minestom;

import net.minestom.server.entity.Player;

import java.util.ArrayList;
import java.util.HashMap;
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
        var snapshot = parties.snapshot(self);
        var roster = snapshot.members();
        boolean leader = self.equals(roster.getFirst());
        boolean locked = parties.locked(roster);
        var page = new TerminalDialog(null, "我的小队 · " + roster.size() + "/" + Parties.LIMIT);
        var lines = new ArrayList<String>();
        if (!feedback.isEmpty()) lines.add(feedback);
        var numbers = new HashMap<Integer, Parties.OfflineAction>();
        boolean offlineChoice = false;
        for (int i = 0; i < roster.size(); i++) {
            UUID id = roster.get(i);
            String name = parties.name(id);
            lines.add((i == 0 ? "队长" : "队员 " + i) + " · " + name + (self.equals(id) ? "（你）" : ""));
            Player mate = parties.member(id);
            if (mate == null && (leader || i == 0)) {
                var offline = parties.offlineAction(viewer, id);
                if (offline != null) {
                    offlineChoice = true;
                    if (!offline.succession()) numbers.put(i, offline);
                    String label = offline.succession() ? "接任队长" : "移出离线 " + i;
                    String hint = offline.succession() ? "保留原队长为队员 · /party lead" : "原局仍可重连 · /party kick #" + i;
                    page.button(label, hint, () -> edit(snapshot, 0, () -> parties.applyOffline(viewer, offline)));
                }
            } else if (!locked && leader && i > 0 && mate != null) {
                page.button("移除队员 " + i, "移除 " + name, () -> edit(snapshot, 0,
                        () -> parties.manage(viewer, mate, "kick", clock.getAsLong())));
            }
        }
        boolean canLeave = roster.size() > 1 && parties.canLeave(viewer);
        if (canLeave) {
            page.button("离开小队", leader ? "离开后由下一位队员接任队长" : "返回单人状态",
                    () -> edit(snapshot, 0, () -> parties.command(viewer, new String[]{"leave"}, clock.getAsLong())));
        }
        boolean waiting = locked && parties.waitingSolo(viewer);
        long now = clock.getAsLong();
        var invite = roster.size() == 1 && (!locked || waiting) ? parties.pending(self, now) : null;
        if (invite != null) {
            String name = parties.name(invite.leader());
            lines.add(name + " 邀请你加入小队 · 剩余 " + Math.ceilDiv(invite.expiry() - now, 20) + " 秒");
            if (waiting) lines.add("接受后取消自己的单人匹配，失败仍保留原排队。");
            page.button("接受邀请", "加入 " + name + " 的小队", () -> edit(snapshot, 0,
                    () -> parties.command(viewer, new String[]{"accept", invite.token().toString()}, clock.getAsLong())));
        }
        if (locked) {
            if (offlineChoice) lines.add(leader ? "仅移出大厅小队，原行动仍可重连。" : "队长已断线，可接任后再移出离线队员。");
            else if (invite == null) lines.add(canLeave ? "队友忙碌中，可自行离队。已开始的行动名单不变。" : "有队员忙碌中，暂时不能改动小队。");
        } else {
            if (!leader) lines.add("由队长邀请队员和发起匹配。");
            else if (roster.size() >= Parties.LIMIT) lines.add("小队已满。");
            else candidates(page, lines, snapshot, requested);
        }
        // Separate vanilla body widgets add enough padding to hide the first action
        // on a 180 px screen. One wrapping block keeps the roster and buttons together.
        page.rows("party", List.of(String.join("\n", lines)));
        page.button("刷新", "重新查看队员和邀请", () -> open(requested));
        show.accept(page);
        // A redraw following an edit (including a stale click) must not silently
        // rearm #1 for the next member. Only an explicit view or refresh does so.
        if (feedback.isEmpty()) parties.rememberNumbers(viewer, numbers);
    }

    private void candidates(TerminalDialog page, List<String> lines, Parties.Roster snapshot, int requested) {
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
            page.button("邀请 " + (i + 1), "邀请 " + name, () -> edit(snapshot, index,
                    () -> parties.manage(viewer, target, "invite", clock.getAsLong())));
        }
        if (index > 0) page.button("上一页", "", () -> open(index - 1));
        if (index + 1 < pages) page.button("下一页", "", () -> open(index + 1));
    }

    private void edit(Parties.Roster snapshot, int index, Supplier<String> action) {
        String result = snapshot.equals(parties.snapshot(viewer.getUuid())) ? action.get() : "小队已变化，请重新确认。";
        viewer.sendMessage(result);
        open(index, result);
    }
}
