package net.infnetwork.snowball.craftov.client;

import net.infnetwork.snowball.craftov.core.hud.NoticeFrame;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** Private, short-lived lines. Only messages that never reached the HUD may go to local chat. */
final class HudNotices {
    private static final int MAX = 3;
    private static final long CHAT_DELAY = 300_000_000L;
    private final List<Row> rows = new ArrayList<>(MAX);

    static final class Row {
        private final NoticeFrame notice;
        private final long arrived;
        private boolean shown;

        Row(NoticeFrame notice, long arrived) {
            this.notice = notice;
            this.arrived = arrived;
        }

        NoticeFrame notice() { return notice; }
        void shown() { shown = true; }
        boolean expired(long now) { return now - arrived >= notice.ticks() * 50_000_000L; }
    }

    void clear() { rows.clear(); }

    void add(NoticeFrame notice, long now, Consumer<NoticeFrame> chat) {
        if (rows.size() == MAX) {
            Row oldest = rows.removeLast();
            if (!oldest.shown && !oldest.expired(now)) chat.accept(oldest.notice);
        }
        rows.addFirst(new Row(notice, now));
    }

    // A same-raid transition can hide the panel before its first render. Never replay
    // a visible row, and never use this path when the connection or raid has changed.
    void fallback(long now, Consumer<NoticeFrame> chat) {
        while (!rows.isEmpty()) {
            Row row = rows.removeLast();
            if (!row.shown && !row.expired(now)) chat.accept(row.notice);
        }
    }

    void flush(long now, Consumer<NoticeFrame> chat) {
        for (int i = rows.size() - 1; i >= 0; i--) {
            Row row = rows.get(i);
            if (row.expired(now)) rows.remove(i);
            else if (!row.shown && now - row.arrived >= CHAT_DELAY) {
                rows.remove(i);
                chat.accept(row.notice);
            }
        }
    }

    List<Row> visible(long now) {
        for (int i = rows.size() - 1; i >= 0; i--) if (rows.get(i).expired(now)) rows.remove(i);
        return rows;
    }
}
