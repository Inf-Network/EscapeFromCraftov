package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.encounter.Actions;
import net.infnetwork.snowball.craftov.minestom.encounter.vitals.Vitals;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.operator.Operator;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.JoinConfiguration;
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
import java.util.StringJoiner;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.Supplier;

import static net.kyori.adventure.text.format.NamedTextColor.*;

/** The raid character's live condition and carried supplies. Selecting a stack never activates it. */
final class ConditionMenu {
    private static final int FIRST = Cargo.KNIFE + 1;
    // Six text lines and two button rows fill the 114 px scroll pane at 320 x 180.
    private static final int PAGE_SIZE = 3;
    private static final TaskSchedule INTERVAL = TaskSchedule.tick(20);

    private ConditionMenu() {}

    // Use the same grouping for the terminal snapshot and the live detail page. A fractured
    // part can also bleed, so count it in both rows even while a painkiller is active.
    private static final class Injuries {
        private final List<String> heavy = new ArrayList<>();
        private final List<String> light = new ArrayList<>();
        private final List<String> fractures = new ArrayList<>();

        Injuries(Vitals.Condition state) {
            for (var injury : state.injuries()) {
                if (injury.heavyBleed()) heavy.add(injury.part());
                if (injury.lightBleed()) light.add(injury.part());
                if (injury.fracture()) fractures.add(injury.part());
            }
        }

        String describe(boolean compact) {
            var lines = new StringJoiner(compact ? "  " : "\n").setEmptyValue("无出血 · 无骨折");
            if (!heavy.isEmpty()) lines.add("大出血 " + (compact ? heavy.size() : String.join("、", heavy)));
            if (!light.isEmpty()) lines.add("轻出血 " + (compact ? light.size() : String.join("、", light)));
            if (!fractures.isEmpty()) lines.add("骨折 " + (compact ? fractures.size() : String.join("、", fractures)));
            return lines.toString();
        }
    }

    static void card(TerminalDialog page, Vitals.Condition state, @Nullable Operator op, String skillState, Runnable open) {
        var injuries = new Injuries(state);
        String status = state.downSeconds() > 0 ? "倒地" : state.health() < 100 || !state.injuries().isEmpty() ? "受伤" : "正常";
        String health = "生命 " + state.health() + "/100 · " + status;
        String skill = op == null ? "暂无可用干员" : op.label + "·" + op.skill + " " + skillState;
        page.linkedCard("wounds", List.of(health, injuries.describe(true), skill), "health", "生命状态",
                health + "\n" + injuries.describe(false) + "\n点击查看伤势详情", open);
    }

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

        String note(int start, int count) {
            if (count == 0) return "未携带恢复用品";
            if (down()) return "倒地中 · 暂不可切换用品";
            return "恢复用品 " + (start / PAGE_SIZE + 1) + "/" + Math.ceilDiv(count, PAGE_SIZE) + " · 仅选中，不会自动使用";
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
                        player.showDialog(redraw(dialog, current, start, choices.size()));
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
        var page = new TerminalDialog(null, "伤势详情");
        page.card("condition", "normal", "", body(status, start, choices.size()));
        int end = Math.min(start + PAGE_SIZE, choices.size());
        if (!status.down()) {
            for (Supply choice : choices.subList(start, end)) {
                page.button(choice.label(catalog), choice.hint(catalog), () -> select.accept(choice));
            }
            if (start > 0) page.button("上一页", "", () -> navigate.accept(start - PAGE_SIZE));
        }
        page.button("刷新状态", "重新读取当前伤势与剩余时间", refresh);
        if (!status.down() && end < choices.size()) page.button("下一页", "", () -> navigate.accept(end));
        return page;
    }

    static Dialog.MultiAction redraw(Dialog.MultiAction dialog, Status status, int start, int count) {
        var base = dialog.metadata();
        var message = new DialogBody.PlainMessage(body(status, start, count), 288);
        var metadata = new DialogMetadata(base.title(), base.externalTitle(), base.canCloseWithEscape(), base.pause(),
                base.afterAction(), List.of(message), base.inputs());
        return new Dialog.MultiAction(metadata, dialog.actions(), dialog.exitAction(), dialog.columns());
    }

    // Vanilla adds padding and spacing to each PlainMessage and resets scrolling on a clock update.
    // Keep a single block, with the same number of lines even when an effect expires.
    private static Component body(Status status, int start, int count) {
        var state = status.state;
        var health = Component.text("生命 " + state.health() + "/100", status.down() ? RED : WHITE)
                .append(Component.text("  ·  体力 " + status.stamina + "%", status.exhausted ? GOLD : AQUA));
        if (status.exhausted) health = health.append(Component.text("  力竭", RED));
        if (status.overloaded) health = health.append(Component.text("  严重超重", RED));
        var down = Component.text(status.down() ? "倒地 · 剩余 " + state.downSeconds() + " 秒" : "未倒地", status.down() ? RED : GREEN)
                .append(Component.text("  ·  本局倒地 " + state.downs() + " 次", GRAY));
        if (state.rescueSeconds() > 0) down = down.append(Component.text("  队友救援中 · 剩余 " + state.rescueSeconds() + " 秒", AQUA));

        var injuries = new Injuries(state);
        var wounds = Component.text("部位伤势", GOLD);
        if (!injuries.heavy.isEmpty()) wounds = wounds.append(Component.text("  大出血 " + String.join("、", injuries.heavy), RED));
        if (!injuries.light.isEmpty()) wounds = wounds.append(Component.text("  出血 " + String.join("、", injuries.light), RED));
        if (injuries.heavy.isEmpty() && injuries.light.isEmpty()) wounds = wounds.append(Component.text("  无出血", GRAY));
        var bones = injuries.fractures.isEmpty() ? Component.text("无骨折", GRAY)
                : Component.text("骨折  " + String.join("、", injuries.fractures), GOLD);
        var effects = Component.text("当前效果", GOLD);
        if (state.painkillerSeconds() > 0) effects = effects.append(Component.text("  止痛 · 剩余 " + state.painkillerSeconds() + " 秒", AQUA));
        if (state.adrenalineSeconds() > 0) effects = effects.append(Component.text("  肾上腺素 · 剩余 " + state.adrenalineSeconds() + " 秒", AQUA));
        if (state.painkillerSeconds() == 0 && state.adrenalineSeconds() == 0) effects = effects.append(Component.text("  无计时效果", GRAY));
        return Component.join(JoinConfiguration.newlines(), health, down, wounds, bones, effects,
                Component.text(status.note(start, count), WHITE));
    }
}
