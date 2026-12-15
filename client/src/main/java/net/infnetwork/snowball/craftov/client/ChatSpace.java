package net.infnetwork.snowball.craftov.client;

import net.infnetwork.snowball.craftov.client.mixin.ChatComponentAccessor;
import net.minecraft.client.GuiMessage;
import net.minecraft.client.Minecraft;

import java.util.List;

/** The first occupied GUI pixel of unfocused chat. Never retain messages across frames. */
final class ChatSpace {
    private ChatSpace() {}

    static int top(Minecraft game, int height) {
        var chat = game.gui.getChat();
        var view = (ChatComponentAccessor) chat;
        if (view.infClient$hidden() || chat.isChatFocused()) return height;
        int rows = visibleRows(view.infClient$lines(), view.infClient$scroll(), chat.getLinesPerPage(), game.gui.getGuiTicks());
        return top(height, rows, view.infClient$lineHeight(), game.options.chatScale().get().floatValue());
    }

    static int visibleRows(List<GuiMessage.Line> lines, int scroll, int page, int tick) {
        // Match ChatComponent.forEachLine and its 200-tick fade. A wrapped message can
        // occupy several rows with the same timestamp. Gaps keep their original indices.
        for (int i = Math.min(page, lines.size() - scroll) - 1; i >= 0; i--) {
            if (tick - lines.get(scroll + i).addedTime() < 200) return i + 1;
        }
        return 0;
    }

    static int top(int height, int rows, int lineHeight, float scale) {
        if (rows == 0 || scale <= 0) return height;
        int baseline = (int) Math.floor((height - 40) / scale);
        return Math.max(0, (int) Math.floor((baseline - rows * lineHeight) * scale));
    }
}
