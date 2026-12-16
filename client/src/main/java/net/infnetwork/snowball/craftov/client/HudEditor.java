package net.infnetwork.snowball.craftov.client;

import net.infnetwork.snowball.craftov.core.hud.HudFrame;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/** One local editing session. Resizing the screen changes the layout, never the draft. */
final class HudEditor {
    static final String TITLE = "INF · 行动 HUD";
    static final HudFrame EXAMPLE = new HudFrame(16840, 86, 62, 0, 0, 0, 126, 64, -38, 2,
            "锈港", "北门检查站", "↗ 右前 128米", "", "← 西侧铁道   ↑ 码头快艇",
            List.of("雨燕 18m", "海风 42m"), new HudFrame.Detail("白鸮", "急救脉冲", 12, 30, List.of(95, 68),
                    new HudFrame.Condition(86, 62, 2, 3, 0b0001000, 0, 0b1000000, false)));

    enum Control {
        DENSITY("信息密度"), OPACITY("底板不透明度"), COORDINATES("坐标显示"),
        RESET("恢复默认"), CANCEL("取消"), SAVE("保存");
        final String label;
        Control(String label) { this.label = label; }
    }

    record Box(int x, int y, int w, int h) {
        int right() { return x + w; }
        int bottom() { return y + h; }
    }

    record Layout(Box frame, Box preview, List<Box> buttons) {
        Box button(Control control) { return buttons.get(control.ordinal()); }

        // Leave five pixels between the tallest extraction meter and the skill panel.
        // Scale only the preview so the button hitboxes stay in native GUI coordinates.
        int canvasHeight() { return Math.max(122, preview.h); }
        int canvasWidth() { return preview.w * canvasHeight() / Math.max(1, preview.h); }
        float previewScale() { return (float) preview.h / canvasHeight(); }

        static Layout fit(int width, int height) {
            // The side column needs room for three two-line buttons and two action rows.
            boolean wide = width >= 520 && height >= 200;
            int w = Math.min(624, width - 12), h = Math.min(wide ? 296 : 284, height - 12);
            var frame = new Box((width - w) / 2, (height - h) / 2, w, h);
            int left = frame.x + 8, top = frame.y + 26;
            if (height < 146) {
                // Prioritize editing and saving over the illustration when the frame collapses.
                int cell = (w - 28) / 3, step = cell + 6, last = w - 16 - step * 2;
                int footer = frame.bottom() - 30, row = footer - top - 6;
                return new Layout(frame, new Box(left, top, 0, 0), List.of(
                        new Box(left, top, cell, row), new Box(left + step, top, cell, row),
                        new Box(left + 2 * step, top, last, row), new Box(left, footer, cell, 22),
                        new Box(left + step, footer, cell, 22), new Box(left + 2 * step, footer, last, 22)));
            }
            var preview = new Box(left, top, w - (wide ? 176 : 16), h - (wide ? 34 : 106));
            if (wide) {
                int x = preview.right() + 10;
                int step = (preview.h - 58) / 3;
                int last = preview.bottom() - 26;
                return new Layout(frame, preview, List.of(
                        new Box(x, top, 150, step - 6), new Box(x, top + step, 150, step - 6),
                        new Box(x, top + 2 * step, 150, step - 6), new Box(x, last - 32, 150, 26),
                        new Box(x, last, 72, 26), new Box(x + 78, last, 72, 26)));
            }
            int y = preview.bottom() + 6, cell = (preview.w - 12) / 3, step = cell + 6;
            int last = preview.w - 2 * step;
            return new Layout(frame, preview, List.of(
                    new Box(left, y, cell, 34), new Box(left + step, y, cell, 34), new Box(left + 2 * step, y, last, 34),
                    new Box(left, y + 40, cell, 26), new Box(left + step, y + 40, cell, 26),
                    new Box(left + 2 * step, y + 40, last, 26)));
        }
    }

    private final HudSettings original;
    private HudSettings draft;
    private boolean failed;

    HudEditor(HudSettings original) { this.original = draft = original; }
    HudSettings draft() { return draft; }
    boolean failed() { return failed; }
    boolean changed() { return !original.equals(draft); }

    String value(Control control) {
        return switch (control) {
            case DENSITY -> draft.compact() ? "紧凑" : "标准";
            case OPACITY -> draft.opacity() + "%";
            case COORDINATES -> draft.coordinates() ? "显示" : "隐藏";
            default -> "";
        };
    }

    void edit(Control control) {
        failed = false;
        draft = switch (control) {
            case DENSITY -> draft.toggleDensity();
            case OPACITY -> draft.nextOpacity();
            case COORDINATES -> draft.toggleCoordinates();
            case RESET -> HudSettings.DEFAULT;
            default -> throw new IllegalArgumentException("Expected an edit");
        };
    }

    boolean save(Path file) {
        try {
            draft.save(file);
            failed = false;
            return true;
        } catch (IOException | SecurityException error) {
            failed = true;
            return false;
        }
    }

    String status(@Nullable HudFrame live) {
        if (failed) return "保存失败，请重试";
        return (changed() ? "未保存 · " : "") + (live == null ? "示例预览" : "实况 · 对局继续");
    }
}
