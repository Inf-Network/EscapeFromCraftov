package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.encounter.Actions;
import net.infnetwork.snowball.craftov.minestom.encounter.vitals.Vitals;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.kyori.adventure.text.Component;
import net.minestom.server.MinecraftServer;
import net.minestom.server.dialog.Dialog;
import net.minestom.server.dialog.DialogBody;
import net.minestom.server.dialog.DialogMetadata;
import net.minestom.server.entity.Player;
import net.minestom.server.timer.TaskSchedule;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.Supplier;

import static net.kyori.adventure.text.format.NamedTextColor.*;

/** The raid character's live condition and carried supplies. Selecting a stack never activates it. */
final class ConditionMenu {
    private static final int FIRST = Cargo.KNIFE + 1;
    private static final int PAGE_SIZE = 9;
    private static final TaskSchedule INTERVAL = TaskSchedule.tick(20);

    private ConditionMenu() {}

    // Keep both the identity and the displayed values. A replacement with the same name is a new choice.
    record Supply(int slot, ItemRecord item, String id, int count, @Nullable Double remaining,
                  int target, @Nullable ItemRecord displaced) {
        boolean select(Cargo bag) {
            if (!bag.inRaid() || !bag.unlocked(slot) || bag.at(slot) != item || !id.equals(item.id)
                    || item.amount != count || !Objects.equals(item.dura, remaining) || target < FIRST
                    || target >= Cargo.TERMINAL || bag.at(target) != displaced) return false;
            return slot == target || (displaced == null || !id.equals(displaced.id)) && bag.move(slot, target);
        }

        String label(LootCatalog catalog) {
            String location = slot < 9 ? "快捷" + (slot + 1) : slot < 18 ? "胸挂" + (slot - 8) : "背包" + (slot - 17);
            return location + " " + catalog.name(id);
        }

        String hint(LootCatalog catalog) {
            String amount = (item.isTest() ? "试用 · " : "") + catalog.name(id) + " ×" + count;
            if (remaining != null) amount += " · 余量 " + (int) Math.ceil(remaining);
            if (target < 0) return amount + "\n请先腾出口袋格位";
            String to = "快捷栏第 " + (target + 1) + " 格";
            return amount + "\n" + (target == slot ? "选中" + to : displaced == null ? "移至" + to
                    : "与" + to + "的「" + catalog.name(displaced.id) + "」交换");
        }
    }

    static List<Supply> supplies(Cargo bag, int held) {
        if (!bag.inRaid()) return List.of();
        var result = new ArrayList<Supply>();
        var definitions = (Map<?, ?>) ContentTables.ITEMS.get("items");
        for (int slot = FIRST; slot < Cargo.PACK; slot++) {
            var item = bag.at(slot);
            if (item == null || item.amount <= 0 || !bag.unlocked(slot) || item.hasContents()
                    || !(definitions.get(item.id) instanceof Map<?, ?> def) || !(def.get("med") instanceof Map<?, ?>)) continue;
            int to = slot < Cargo.TERMINAL ? slot : pocket(bag, held, item);
            result.add(new Supply(slot, item, item.id, item.amount, item.dura, to, bag.at(to)));
        }
        return List.copyOf(result);
    }

    // The first three and last hotbar slots are reserved. Cargo.move can merge matching stacks,
    // so only offer a whole-stack swap with a different item when every pocket is occupied.
    private static int pocket(Cargo bag, int held, ItemRecord item) {
        if (held >= FIRST && held < Cargo.TERMINAL && bag.at(held) == null) return held;
        int swap = -1;
        for (int slot = FIRST; slot < Cargo.TERMINAL; slot++) {
            var other = bag.at(slot);
            if (other == null) return slot;
            if ((swap < 0 || slot == held) && !item.id.equals(other.id)) swap = slot;
        }
        return swap;
    }

    record Status(Vitals.Condition state, int stamina, boolean exhausted, boolean overloaded) {
        boolean down() { return state.downSeconds() > 0; }

        String note(boolean empty) {
            if (empty) return "未携带恢复用品";
            return down() ? "倒地中 · 暂不可切换用品" : "恢复用品 · 仅选中，不会自动使用";
        }

        static Status read(Actions match, Player player) {
            var id = player.getUuid();
            return new Status(match.condition(id), match.stamina(id), match.exhausted(id), match.overloaded(id));
        }
    }

    private record Session(TerminalMenu terminal, Player player, LootCatalog catalog, Cargo bag, Actions match,
                           Runnable back, BooleanSupplier valid, Consumer<Supply> select) {
        void show(int first) {
            var status = Status.read(match, player);
            var choices = supplies(bag, player.getHeldSlot());
            int start = first < choices.size() ? first : 0;
            var page = page(status, choices, start, catalog, () -> show(start), this::show, select);
            var dialog = (Dialog.MultiAction) page.build("‹ 返回行动终端", back);
            terminal.showLive(player, page, dialog, valid);
            MinecraftServer.getSchedulerManager().scheduleTask(new Supplier<>() {
                private Status previous = status;

                @Override public TaskSchedule get() {
                    if (!terminal.showing(player, page)) return TaskSchedule.stop();
                    var current = Status.read(match, player);
                    if (current.down() != previous.down()
                            || !choices.equals(supplies(bag, player.getHeldSlot()))) {
                        show(start);
                        return TaskSchedule.stop();
                    }
                    // Keep the same controls across a clock update. A concurrent Escape or selection
                    // must still reach the page. Explicit navigation always consumes its token.
                    if (!current.equals(previous)) {
                        player.showDialog(redraw(dialog, current, choices.isEmpty()));
                        previous = current;
                    }
                    return INTERVAL;
                }
            }, INTERVAL);
        }
    }

    static void open(TerminalMenu terminal, Player player, LootCatalog catalog, Cargo bag, Actions match,
                     Runnable back, BooleanSupplier valid, Consumer<Supply> select) {
        new Session(terminal, player, catalog, bag, match, back, valid, select).show(0);
    }

    static TerminalDialog page(Status status, List<Supply> choices, int start, LootCatalog catalog,
                               Runnable refresh, IntConsumer navigate, Consumer<Supply> select) {
        var page = page(status.state, status.stamina, status.exhausted, status.overloaded, refresh);
        int end = Math.min(start + PAGE_SIZE, choices.size());
        page.rows("supplies", List.of(status.note(choices.isEmpty())));
        if (!status.down()) {
            for (Supply choice : choices.subList(start, end)) {
                page.button(choice.label(catalog), choice.hint(catalog), () -> select.accept(choice));
            }
            if (start > 0) page.button("上一页", "", () -> navigate.accept(start - PAGE_SIZE));
            if (end < choices.size()) page.button("下一页", "", () -> navigate.accept(end));
        }
        return page;
    }

    static Dialog.MultiAction redraw(Dialog.MultiAction dialog, Status status, boolean empty) {
        var base = dialog.metadata();
        var body = new ArrayList<DialogBody>();
        for (var line : lines(status.state, status.stamina, status.exhausted, status.overloaded)) {
            body.add(new DialogBody.PlainMessage(line, 288));
        }
        body.add(new DialogBody.PlainMessage(Component.text(status.note(empty)), 288));
        var metadata = new DialogMetadata(base.title(), base.externalTitle(), base.canCloseWithEscape(), base.pause(),
                base.afterAction(), body, base.inputs());
        return new Dialog.MultiAction(metadata, dialog.actions(), dialog.exitAction(), dialog.columns());
    }

    static TerminalDialog page(Vitals.Condition state, int stamina, boolean exhausted, boolean overloaded, Runnable refresh) {
        var page = new TerminalDialog(null, "伤势详情");
        page.card("condition", "normal", "", lines(state, stamina, exhausted, overloaded).toArray(Component[]::new));
        page.button("刷新状态", "重新读取当前伤势与剩余时间", refresh);
        return page;
    }

    private static List<Component> lines(Vitals.Condition state, int stamina, boolean exhausted, boolean overloaded) {
        var lines = new ArrayList<Component>();
        boolean down = state.downSeconds() > 0;
        lines.add(Component.text("生命 " + state.health() + "/100", down ? RED : WHITE)
                .append(Component.text("  ·  体力 " + stamina + "%", exhausted ? GOLD : AQUA)));
        lines.add(Component.text(down ? "倒地 · 剩余 " + state.downSeconds() + " 秒" : "未倒地", down ? RED : GREEN)
                .append(Component.text("  ·  本局倒地 " + state.downs() + " 次", GRAY)));
        if (state.rescueSeconds() > 0) lines.add(Component.text("队友救援中 · 剩余 " + state.rescueSeconds() + " 秒", AQUA));

        lines.add(Component.text("部位伤势", GOLD));
        if (state.injuries().isEmpty()) lines.add(Component.text("暂无伤势", GRAY));
        for (var injury : state.injuries()) {
            var row = Component.text(injury.part(), WHITE);
            if (injury.heavyBleed()) row = row.append(Component.text("  大出血", RED));
            if (injury.lightBleed()) row = row.append(Component.text("  出血", RED));
            if (injury.fracture()) row = row.append(Component.text("  骨折", GOLD));
            lines.add(row);
        }

        lines.add(Component.text("当前效果", GOLD));
        if (exhausted) lines.add(Component.text("力竭", RED));
        if (overloaded) lines.add(Component.text("严重超重", RED));
        if (state.painkillerSeconds() > 0) lines.add(Component.text("止痛 · 剩余 " + state.painkillerSeconds() + " 秒", AQUA));
        if (state.adrenalineSeconds() > 0) lines.add(Component.text("肾上腺素 · 剩余 " + state.adrenalineSeconds() + " 秒", AQUA));
        if (!exhausted && !overloaded && state.painkillerSeconds() == 0 && state.adrenalineSeconds() == 0) {
            lines.add(Component.text("暂无效果", GRAY));
        }
        return lines;
    }
}
