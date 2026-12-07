package net.infnetwork.snowball.craftov.lobby;

import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import net.infnetwork.snowball.craftov.CraftovPlugin;
import net.infnetwork.snowball.craftov.gui.UiItems;
import net.infnetwork.snowball.craftov.util.Text;
import net.kyori.adventure.text.event.ClickEvent;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;

/**
 * The first-join briefing: three short pages in a vanilla dialog window (Paper's dialog API; every
 * 1.21.6+ client shows it without a mod): the goal of a raid, the rules that cost or keep gear, and
 * the controls, which name the keys the player has bound (keybind components) instead of the
 * defaults. Every page can start the guide (also what Esc does, so a reflexive Esc never turns the
 * guide off) or skip it; skipping only turns off the guide's pointers, the steps still count and
 * the bonus for all six is still paid. Either answer means the briefing no longer opens by itself; the terminal's
 * guide button opens it again.
 *
 * <p>Every button runs a {@code /cv guide} command rather than a custom click callback: behind a
 * Velocity proxy the custom click packet never reached the server, and the client sat on "waiting for
 * the server" for good. A command goes through any proxy, and it is the same path bots and players
 * without dialogs already use.
 */
final class Briefing {

    private static final String[] TITLES = {"目标", "规则", "操作"};
    private Briefing() {
    }

    static void open(CraftovPlugin plugin, Player player, int page) {
        player.showDialog(page(plugin, Math.max(0, Math.min(TITLES.length - 1, page))));
    }

    private static Dialog page(CraftovPlugin plugin, int page) {
        // One row per point: Craftov's own icon (the same as the terminal button it is about) and the
        // text beside it, wrapped by the client at the row's width (#210: the plain lines were a wall).
        List<DialogBody> body = new ArrayList<>();
        for (String[] row : rows(plugin, page)) {
            body.add(DialogBody.item(UiItems.button("craftov:ui/" + row[0], "", List.of(), "briefing"))
                    .description(DialogBody.plainMessage(Text.mm(row[1]), 300))
                    .showDecorations(false).showTooltip(false).width(24).height(24).build());
        }
        List<ActionButton> buttons = new ArrayList<>();
        if (page > 0) {
            buttons.add(button("<muted>‹ " + TITLES[page - 1], "上一页", 90, "/cv guide " + page));
        }
        if (page < TITLES.length - 1) {
            buttons.add(button("<accent>下一页：" + TITLES[page + 1] + " ›", "下一页", 130, "/cv guide " + (page + 2)));
        }
        buttons.add(button("<muted>跳过指引", "关掉目标栏和箭头，奖励照发", 90, "/cv guide skip"));
        ActionButton start = button("<ok><heavy>开始指引", "显示目标和指路箭头", 150,
                "/cv guide start");
        DialogBase base = DialogBase.builder(Text.mm("<accent>新手简报 <muted>" + (page + 1) + "/" + TITLES.length
                        + " · <text>" + TITLES[page]))
                .externalTitle(Text.mm("新手简报"))
                .canCloseWithEscape(true)
                .pause(false) // a dialog that stays open after a click must not pause the game
                .afterAction(DialogBase.DialogAfterAction.NONE)
                .body(body)
                .build();
        return Dialog.create(b -> b.empty().base(base).type(DialogType.multiAction(buttons).columns(buttons.size())
                .exitAction(start).build()));
    }

    /** The page's rows: {icon (a craftov:ui model), text}. */
    private static List<String[]> rows(CraftovPlugin plugin, int page) {
        return switch (page) {
            case 0 -> List.of(
                    new String[]{"icon_deploy", "<text>带装备进图，搜物资、打敌人，<accent>活着撤离</accent>。"},
                    new String[]{"icon_stash", "<text>撤离成功，带出来的才归你。"},
                    new String[]{"icon_map", "<muted>每局限时。撤离点是罗盘上的<ok>绿色菱形</ok><muted>。"},
                    new String[]{"icon_value", "<muted>新手指引六步，做完奖励 <accent>◈"
                            + Text.money(plugin.getConfig().getLong("tutorial.reward", 20_000)) + "<muted>。"});
            case 1 -> List.of(
                    new String[]{"icon_preset", "<text>身上穿的就是<accent>出发装备</accent>。"},
                    new String[]{"icon_secure", "<text>阵亡丢光身上的东西，只有<accent>安全箱</accent>和刀能保住。"},
                    new String[]{"icon_rank", "<muted>难度越高，物资越好、敌兵越强，门槛和入场费也越高。"},
                    new String[]{"icon_freekit", "<muted>没钱时，战术终端里能领免费补给。"});
            default -> List.of(
                    new String[]{"icon_target", "<white><key:key.attack></white> <muted>开火   <white><key:key.use></white> <muted>瞄准"},
                    new String[]{"icon_ammo", "<white><key:key.drop></white> <muted>换弹   <white><key:key.sneak></white>+<white><key:key.drop></white> <muted>换弹种"},
                    new String[]{"icon_mode", "<white><key:key.swapOffhand></white> <muted>射击模式 / 检视刀   <white><key:key.sneak></white>+<white><key:key.swapOffhand></white> <muted>技能"},
                    new String[]{"icon_inspect", "<white><key:key.sneak></white> <muted>静步   <white><key:key.pickItem></white> <muted>手电"},
                    new String[]{"icon_fill", "<white><key:key.use></white> <muted>搜箱子 · 按住救倒地队友"},
                    new String[]{"body_chest", "<muted>医疗品按住 <white><key:key.use></white> <muted>使用   <white><key:key.inventory></white> <muted>背包"},
                    new String[]{"icon_help", "<white><key:key.hotbar.9></white> <muted>战术终端"});
        };
    }

    private static ActionButton button(String label, String tooltip, int width, String command) {
        return ActionButton.builder(Text.mm(label)).tooltip(Text.mm("<muted>" + tooltip)).width(width)
                .action(DialogAction.staticAction(ClickEvent.runCommand(command))).build();
    }

    /** The answer to the briefing, from its buttons or /cv guide start|skip: the window closes either way. */
    static void answer(CraftovPlugin plugin, Player player, boolean skip) {
        player.closeDialog();
        if (!player.isOnline()) {
            return;
        }
        plugin.tutorial().mute(player, skip);
        if (skip) {
            Text.send(player, "<muted>已跳过新手指引（战术终端里可重新开启）。");
        } else {
            plugin.tutorial().show(player, plugin.profiles().get(player));
        }
    }
}
