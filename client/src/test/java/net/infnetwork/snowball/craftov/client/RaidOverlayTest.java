package net.infnetwork.snowball.craftov.client;

import com.google.gson.JsonParser;
import net.infnetwork.snowball.craftov.core.hud.HandFrame;
import net.infnetwork.snowball.craftov.core.hud.HudFrame;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GlyphSource;
import net.minecraft.client.gui.font.glyphs.BakedGlyph;
import net.minecraft.client.gui.font.glyphs.EffectGlyph;
import net.minecraft.client.gui.font.glyphs.EmptyGlyph;
import net.minecraft.network.chat.FontDescription;
import net.minecraft.util.RandomSource;
import org.joml.Matrix3x2fStack;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class RaidOverlayTest {
    // Minecraft measures and truncates these glyphs using Font and StringSplitter. Supplying
    // advances from the repository's 1.21.11 table avoids loading a texture atlas or a window.
    private static Font font(float factor) throws IOException {
        var table = JsonParser.parseString(Files.readString(Path.of("../src/main/resources/ui/fontwidth.json"))).getAsJsonObject();
        var fallback = new EmptyGlyph(table.get("default").getAsFloat() * factor).bake(null);
        var glyphs = new HashMap<Integer, BakedGlyph>();
        table.getAsJsonObject("widths").entrySet().forEach(entry -> glyphs.put(entry.getKey().codePointAt(0),
                new EmptyGlyph(entry.getValue().getAsFloat() * factor).bake(null)));
        var source = new GlyphSource() {
            @Override public BakedGlyph getGlyph(int code) { return glyphs.getOrDefault(code, fallback); }
            @Override public BakedGlyph getRandomGlyph(RandomSource random, int code) { throw new AssertionError(); }
        };
        return new Font(new Font.Provider() {
            @Override public GlyphSource glyphs(FontDescription description) { return source; }
            @Override public EffectGlyph effect() { throw new AssertionError(); }
        });
    }

    // All bounds are half open, as in GuiGraphics.fill. Keep the fractional last GUI pixel
    // out of the physical framebuffer checks, even when Window rounds the dimensions up.
    private record Viewport(int pixelsX, int pixelsY, int scale) {
        int width() { return Math.ceilDiv(pixelsX, scale); }
        int height() { return Math.ceilDiv(pixelsY, scale); }
    }

    private record Box(int left, int top, int right, int bottom) {
        boolean intersects(Box b) {
            return left < b.right && b.left < right && top < b.bottom && b.top < bottom;
        }
        boolean contains(Box b) {
            return left <= b.left && top <= b.top && right >= b.right && bottom >= b.bottom;
        }
    }

    private record Label(String value, Box box) {}

    private static final class Probe implements RaidOverlay.Canvas {
        int chatWidth = Integer.MAX_VALUE;
        @Override public int chatWidth() { return chatWidth; }
        final Matrix3x2fStack pose = new Matrix3x2fStack(4);
        float scale = 1;
        final Font font;
        final Viewport view;
        final List<Box> panels = new ArrayList<>();
        final List<Integer> panelColors = new ArrayList<>();
        final List<Box> marks = new ArrayList<>();
        final List<Label> labels = new ArrayList<>();

        Probe(Font font, Viewport view) {
            this.font = font;
            this.view = view;
        }

        @Override public int guiWidth() { return view.width(); }
        @Override public int guiHeight() { return view.height(); }
        @Override public Font font() { return font; }
        @Override public Matrix3x2fStack pose() { return pose; }
        @Override public void fill(int left, int top, int right, int bottom, int color) {
            if (panels.isEmpty() || chatWidth < guiWidth()) scale = pose.m00();
            assertEquals(scale, pose.m00());
            assertEquals(scale, pose.m11());
            var box = new Box(left, top, right, bottom);
            if ((color & 0xFFFFFF) == 0x111921 || color == 0xD3101923) {
                panels.add(box);
                panelColors.add(color);
            } else marks.add(box);
        }
        @Override public void large(String value, int x, int y, int color) {
            labels.add(new Label(value, new Box(x, y, x + font.width(value) * 2, y + font.lineHeight * 2)));
        }
        @Override public void text(String value, int x, int y, int color) {
            assertEquals(scale, pose.m00());
            assertEquals(scale, pose.m11());
            labels.add(new Label(value, new Box(x, y, x + font.width(value), y + font.lineHeight)));
        }

        void check(int effects) {
            assertEquals(1f, pose.m00());
            assertEquals(1f, pose.m11());
            int mid = guiWidth() / 2, h = guiHeight();
            var excluded = new ArrayList<>(List.of(
                    new Box(mid - 120, h - 23, mid + 120, h), // hotbar, selection and offhand
                    new Box(mid - 91, h - 49, mid + 91, h), // armor, health and experience
                    new Box(mid - 120, h - 74, mid + 120, h - 49), // centered action and item labels
                    new Box(mid - 8, h / 2 - 8, mid + 8, h / 2 + 8)));
            if (effects != 0) excluded.add(new Box(guiWidth() - 25 * effects, 1, guiWidth(), 51));
            checkCanvas(excluded);
        }

        void checkCanvas(List<Box> excluded) {
            for (var panel : panels) {
                checkBounds(panel, excluded);
                for (var other : panels) if (other != panel) assertFalse(panel.intersects(other),
                        () -> view + " overlapping panels " + panel + " and " + other);
            }
            for (var mark : marks) checkBounds(mark, excluded);
            for (var label : labels) {
                assertFalse(label.value.isEmpty(), () -> view + " empty label in " + labels);
                assertTrue(label.value.codePoints().noneMatch(cp -> cp >= 0xd800 && cp <= 0xdfff));
                assertTrue(panels.stream().anyMatch(panel -> panel.contains(label.box)),
                        () -> view + " clipped " + label + " in " + panels);
                for (var other : labels) if (other != label) assertFalse(label.box.intersects(other.box),
                        () -> view + " overlapping labels " + label + " and " + other);
                for (var mark : marks) assertFalse(label.box.intersects(mark),
                        () -> view + " text on meter or divider " + label + " and " + mark);
            }
        }

        private void checkBounds(Box raw, List<Box> excluded) {
            // Project the HUD back to native GUI pixels, rounding its occupied bounds outwards.
            var box = scale == 1 ? raw : new Box((int) (raw.left * scale), (int) (raw.top * scale),
                    (int) Math.ceil(raw.right * scale), (int) Math.ceil(raw.bottom * scale));
            assertTrue(box.left >= 0 && box.top >= 0 && box.right > box.left && box.bottom > box.top
                    && box.right * view.scale <= view.pixelsX && box.bottom * view.scale <= view.pixelsY,
                    () -> view + " outside viewport " + box);
            for (var reserved : excluded) assertFalse(box.intersects(reserved),
                    () -> view + " covers vanilla " + reserved + " with " + box);
        }

        Box label(String value) {
            return labels.stream().filter(l -> value.equals(l.value)).findFirst().orElseThrow(
                    () -> new AssertionError(view + " missing " + value + " in " + labels)).box;
        }
    }

    private static Probe render(Font font, Viewport view, HudFrame frame, long now, int effects) {
        var motion = new HudMotion();
        var phase = frame.holdLeft() > 0 ? InfSession.Phase.EXTRACTING : InfSession.Phase.RAID;
        motion.phase(phase, 0);
        assertTrue(motion.offer(HudFrame.VERSION, 0));
        assertEquals(-1, motion.receive(frame.encode(), 0));
        var probe = new Probe(font, view);
        RaidOverlay.draw(probe, phase, motion, now, effects, HudSettings.DEFAULT);
        probe.check(effects);
        return probe;
    }

    private static final HudFrame LONG = new HudFrame(Integer.MAX_VALUE, 100, 100, 0, 0, 0, -1234, 65, -1234, 1,
            "来自很长的地图名字和很长的地名", "常驻撤离点", "方向和距离".repeat(6), "还有额外条件", "",
            List.of("明月照山海 第三小队 1234m", "一个很长很长很长的中文名字 断线"),
            new HudFrame.Detail("干员名称超长", "技能名称超长", 65535, 65535, List.of(100, HudFrame.DISCONNECTED)));
    private static final HudFrame HOLD = new HudFrame(999, 1, 0, HudFrame.TIRED, 73, 140,
            Integer.MIN_VALUE, Integer.MAX_VALUE, -29999999, 25, "试验场", "撤离区域".repeat(8), "", "", "方向".repeat(16),
            List.of("中文队友 🐾 名字很长 2147483647m", "队友二号 36m"),
            new HudFrame.Detail("白鸮", "急救脉冲", 0, 10, List.of(HudFrame.DOWNED, 30)));
    private static final HudFrame LEGACY = new HudFrame(1501, 75, 87, HudFrame.BLOCKED, 0, 0,
            -1024, 70, 222, 3, "锈港", "北门", "↗ 右前 12345米", "未开启", "",
            List.of("带 空格 的长中文队友名字 5000m", "另一个长中文队友名字 断线"));
    private static final HudFrame PAIR = new HudFrame(1199, 34, 10, 0, 0, 0,
            -29999999, -64, 29999999, 2, "赤渊", "常驻撤离点", "↗ 右前 12345米", "", "",
            List.of("远山 二号小队队员 857m"),
            new HudFrame.Detail("白鸮", "急救脉冲", 8, 60, List.of(100)));
    private static final HudFrame SOLO = new HudFrame(0, 1, 0, HudFrame.DOWN | HudFrame.HEAVY, 0, 0,
            0, 65, 0, 1, "试验场", "", "", "", "", List.of(),
            new HudFrame.Detail("白鸮", "急救脉冲", 1, 10, List.of()));

    private static HudFrame exitFrame(int flags, int left, String hint) {
        return new HudFrame(1199, 34, 10, flags, left, left == 0 ? 0 : 140, 0, 65, 0, 1,
                "试验场", "北门撤离点".repeat(5), "", hint, "", List.of(),
                new HudFrame.Detail("白鸮", "急救脉冲", 8, 60, List.of()));
    }

    private static final HandFrame ITEM = new HandFrame("试用物品", 29, 60, "全自动", "换弹中 1.2秒", HandFrame.GOLD, 12);

    private static HudFrame withCondition(HudFrame sample) {
        var d = sample.detail();
        return sample.withDetail(new HudFrame.Detail(d.operator(), d.skill(), d.cooldown(), d.duration(), d.health(),
                new HudFrame.Condition(41, 88, 3, 4, 2, 0, 4, false)));
    }

    @Test void noticesStayBetweenRosterAndHandOrFallBackOnce() throws IOException {
        for (var screen : List.of(new Viewport(1280, 720, 4), new Viewport(1600, 900, 3),
                new Viewport(448, 608, 2), new Viewport(488, 240, 1))) {
            for (int effects : new int[]{0, 1, 8}) for (int rows : new int[]{0, 4, 10}) {
                for (boolean compact : List.of(true, false)) {
                    var probe = new Probe(font(1), screen);
                    var motion = new HudMotion();
                    var phase = InfSession.Phase.RAID;
                    motion.phase(phase, 0);
                    motion.offer(1, 0);
                    motion.receive(withCondition(PAIR).encode(), 0);
                    motion.receiveHand(ITEM.encode());
                    var chat = new ArrayList<String>();
                    for (var label : List.of("已重连", "已断线", "找到机密主控芯片等2种")) {
                        var notice = new net.infnetwork.snowball.craftov.core.hud.NoticeFrame("宽昵称示例", label, 0xF2C94C, 100);
                        assertTrue(motion.receiveNotice(notice.encode(), 0, msg -> fail()));
                    }
                    int top = ChatSpace.top(screen.height(), rows, 9, 1);
                    RaidOverlay.draw(probe, phase, motion, 180_000_000L, effects, new HudSettings(compact, 84, true), top);
                    probe.check(effects);
                    probe.checkCanvas(List.of(new Box(0, top, screen.width(), screen.height())));
                    motion.flushNotices(350_000_000L, msg -> chat.add(msg.message()));
                    for (var label : List.of("已重连", "已断线", "找到机密主控芯片等2种")) {
                        assertEquals(1L, probe.labels.stream().filter(l -> label.equals(l.value())).count()
                                + chat.stream().filter(label::equals).count(), screen + " " + label);
                    }
                }
            }
        }
    }

    @Test void rightPanelAvoidsChatAndMovesCountsIntoTheShortSummary() throws IOException {
        for (var screen : List.of(new Viewport(1280, 720, 4), new Viewport(1366, 768, 4), new Viewport(1600, 900, 3),
                new Viewport(640, 480, 2), new Viewport(448, 608, 2), new Viewport(480, 600, 2),
                new Viewport(1920, 1080, 2), new Viewport(488, 240, 1))) {
            for (var font : List.of(font(1), font(1.25f))) {
                for (boolean compact : List.of(true, false)) {
                    for (int effects : new int[]{0, 1, 8}) {
                        for (var old : List.of(HOLD, LONG, PAIR)) {
                            var motion = new HudMotion();
                            var phase = old.holdLeft() > 0 ? InfSession.Phase.EXTRACTING : InfSession.Phase.RAID;
                            motion.phase(phase, 0);
                            assertTrue(motion.offer(HudFrame.VERSION, 0));
                            assertEquals(-1, motion.receive(withCondition(old).encode(), 0));
                            assertTrue(motion.receiveHand(ITEM.encode()));
                            for (int rows : new int[]{0, 1, 5, 10, 0}) {
                                var probe = new Probe(font, screen);
                                int top = ChatSpace.top(screen.height(), rows, 9, 1);
                                RaidOverlay.draw(probe, phase, motion, 180_000_000, effects,
                                        new HudSettings(compact, 84, true), top);
                                probe.check(effects);
                                probe.checkCanvas(List.of(new Box(0, top, screen.width(), screen.height())));
                                if (rows == 0 || effects == 0 && rows == 10) {
                                    if (probe.labels.stream().anyMatch(l -> l.value().equals("29"))) {
                                        probe.label(" / 60");
                                    } else probe.label("29 / 60");
                                    if (rows == 0) probe.label("换弹中 1.2秒");
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    @Test void shortWideChatLeavesTheUnobstructedRightPanelAtItsNormalPosition() throws IOException {
        for (int height : new int[]{225, 240}) {
            var motion = new HudMotion();
            motion.phase(InfSession.Phase.RAID, 0);
            motion.offer(HudFrame.VERSION, 0);
            motion.receive(withCondition(PAIR).encode(), 1);
            motion.receiveHand(ITEM.encode());
            var view = new Viewport(480, height, 1);
            for (int effects : new int[]{0, 1, 8}) for (int rows : new int[]{0, 10, 0}) {
                var probe = new Probe(font(1), view);
                probe.chatWidth = 332;
                int top = ChatSpace.top(view.height(), rows, 9, 1);
                RaidOverlay.draw(probe, InfSession.Phase.RAID, motion, 180_000_000, effects, HudSettings.DEFAULT, top);
                var expected = new Box(352, height - 122, 472, height - 78);
                assertTrue(probe.panels.contains(expected), probe.panels.toString());
                assertTrue(expected.contains(probe.label("29")));
                assertTrue(expected.contains(probe.label("换弹中 1.2秒")));
                assertFalse(expected.intersects(new Box(0, top, 332, height)));
            }
        }
    }

    @Test void handRequiresAnActiveHudAndExpiresOrClearsWithIt() {
        var motion = new HudMotion();
        motion.phase(InfSession.Phase.RAID, 0);
        motion.receiveHand(ITEM.encode());
        motion.offer(HudFrame.VERSION, 0);
        motion.receive(withCondition(PAIR).encode(), 1);
        assertEquals(HandFrame.EMPTY, motion.hand(2));
        motion.receiveHand(ITEM.encode());
        assertEquals(ITEM, motion.hand(3));
        motion.phase(InfSession.Phase.EXTRACTING, 4);
        assertEquals(HandFrame.EMPTY, motion.hand(5));
        motion.receive(withCondition(HOLD).encode(), 6);
        assertEquals(ITEM, motion.hand(7));
        assertEquals(HandFrame.EMPTY, motion.hand(2_000_000_006L));
        motion.phase(InfSession.Phase.LOBBY, 8);
        motion.receiveHand(ITEM.encode());
        motion.phase(InfSession.Phase.RAID, 9);
        motion.receive(withCondition(PAIR).encode(), 10);
        assertEquals(HandFrame.EMPTY, motion.hand(11));
        motion.receiveHand(ITEM.encode());
        motion.receiveHand(HandFrame.EMPTY.encode());
        assertEquals(HandFrame.EMPTY, motion.hand(12));
        motion.receiveHand(ITEM.encode());
        motion.receive(withCondition(SOLO).encode(), 13);
        assertEquals(HandFrame.EMPTY, motion.hand(14));
        motion.receive(withCondition(PAIR).encode(), 15);
        assertEquals(HandFrame.EMPTY, motion.hand(16));
        motion.receiveHand(ITEM.encode());
        assertFalse(motion.receiveHand(new byte[]{99}));
        assertTrue(motion.receiveHand(new byte[]{99}));
        motion.receiveHand(ITEM.encode());
        assertEquals(HandFrame.EMPTY, motion.hand(17));
        assertTrue(motion.enabled());
        motion.reset();
        assertEquals(HandFrame.EMPTY, motion.hand(18));
    }

    @Test void conditionPanelFitsStandardCompactPortraitAndChatWithoutAlteringLegacyFrames() throws IOException {
        var condition = new HudFrame.Condition(0, 100, 2, 3, 0x7f, 0x2b, 0x7f, true);
        for (var screen : List.of(new Viewport(1280, 720, 4), new Viewport(1600, 900, 3),
                new Viewport(640, 480, 2), new Viewport(448, 608, 2), new Viewport(1920, 1080, 2))) {
            for (var font : List.of(font(1), font(1.25f))) {
                for (boolean compact : List.of(true, false)) {
                    for (int effects : new int[]{0, 1, 8}) {
                        for (var old : List.of(HOLD, LONG, PAIR, SOLO)) {
                            var detail = old.detail();
                            var frame = old.withDetail(new HudFrame.Detail(detail.operator(), detail.skill(),
                                    detail.cooldown(), detail.duration(), detail.health(), condition));
                            var motion = new HudMotion();
                            var phase = old.holdLeft() > 0 ? InfSession.Phase.EXTRACTING : InfSession.Phase.RAID;
                            motion.phase(phase, 0);
                            assertTrue(motion.offer(HudFrame.VERSION, 0));
                            assertEquals(-1, motion.receive(frame.encode(), 0));
                            for (int rows : new int[]{0, 1, 8, 10}) {
                                var probe = new Probe(font, screen);
                                int top = ChatSpace.top(screen.height(), rows, 9, 1);
                                RaidOverlay.draw(probe, phase, motion, 180_000_000, effects,
                                        new HudSettings(compact, 84, true), top);
                                probe.check(effects);
                                probe.checkCanvas(List.of(new Box(0, top, screen.width(), screen.height())));
                                if (!frame.has(HudFrame.DOWN) && probe.panels.size() > 1) {
                                    probe.label("盔2");
                                    probe.label("甲3");
                                } else assertTrue(probe.labels.stream().noneMatch(l -> l.value.startsWith("盔")));
                            }
                            assertEquals(-1, motion.receive(old.encode(), 190_000_000));
                            assertNull(motion.current(191_000_000).detail().condition());
                            motion.reset();
                            assertNull(motion.current(192_000_000));
                        }
                    }
                }
            }
        }
    }

    @Test void portraitRestoresAllPanelsWhenChatClears() throws IOException {
        var sample = PAIR.withDetail(new HudFrame.Detail("掠影", "掠步", 0, 8, List.of(95),
                new HudFrame.Condition(65, 92, 3, 4, 1, 0, 0, false)));
        for (var screen : List.of(new Viewport(448, 608, 2), new Viewport(480, 600, 2))) {
            var motion = new HudMotion();
            motion.phase(InfSession.Phase.RAID, 0);
            assertTrue(motion.offer(HudFrame.VERSION, 0));
            motion.receive(sample.encode(), 0);
            for (int rows : new int[]{0, 1, 10, 0}) {
                var shown = withChat(font(1), screen, motion, rows, 0);
                if (rows == 10) {
                    assertEquals(1, shown.panels.size());
                    continue;
                }
                assertEquals(4, shown.panels.size(), screen.toString());
                shown.label("盔3");
                shown.label("甲4");
                assertTrue(shown.labels.stream().anyMatch(l -> l.value.contains("小队 2")));
                assertTrue(shown.labels.stream().anyMatch(l -> l.value.startsWith("X ")));
            }
        }
    }

    @Test void emptyProtectionIsDistinctFromEquippedButBroken() throws IOException {
        var sample = PAIR.withDetail(new HudFrame.Detail("掠影", "掠步", 0, 8, List.of(95),
                new HudFrame.Condition(-1, 0, 0, 4, 0, 0, 0, false)));
        var shown = render(font(1), new Viewport(1600, 900, 3), sample, 180_000_000, 0);
        shown.label("盔–");
        shown.label("甲4");
    }

    private static HudFrame restricted(String reason) {
        return new HudFrame(1199, 100, 100, HudFrame.BLOCKED, 0, 0, 0, 65, 0, 1,
                "试验场", "北门撤离点", "", reason, "", List.of());
    }

    private static Probe withChat(Font font, Viewport view, HudMotion motion, int rows, int effects) {
        var probe = new Probe(font, view);
        int top = ChatSpace.top(view.height(), rows, 9, 1);
        long now = 180_000_000L;
        var phase = motion.current(now).holdLeft() > 0 ? InfSession.Phase.EXTRACTING : InfSession.Phase.RAID;
        RaidOverlay.draw(probe, phase, motion, now, effects, HudSettings.DEFAULT, top);
        probe.check(effects);
        probe.checkCanvas(List.of(new Box(0, top, view.width(), view.height())));
        return probe;
    }

    @Test void downNavigationDoesNotAssumeARescuerOrShowAnExit() throws IOException {
        var font = font(1);
        var view = new Viewport(1280, 720, 4);
        var motion = new HudMotion();
        motion.phase(InfSession.Phase.RAID, 0);
        assertTrue(motion.offer(HudFrame.VERSION, 0));
        for (var sample : List.of(SOLO, exitFrame(HudFrame.DOWN, 0, ""))) {
            motion.receive(sample.encode(), 0);
            for (int rows : new int[]{0, 10}) {
                var screen = withChat(font, view, motion, rows, 0);
                assertTrue(screen.labels.stream().anyMatch(l -> l.value.contains("无法撤离")));
                assertFalse(screen.labels.stream().anyMatch(l -> l.value.contains("等待救援")
                        || l.value.contains("/cv revive") || l.value.contains("北门")));
            }
        }
        motion.receive(PAIR.encode(), 100_000_000L);
        var restored = withChat(font, view, motion, 0, 0);
        restored.label("常驻撤离点");
        assertFalse(restored.labels.stream().anyMatch(l -> l.value.contains("无法撤离")));
    }

    @Test void summaryTracksTheLatestRestrictionAndRestoresNavigationWhenChatFades() throws IOException {
        var font = font(1);
        var view = new Viewport(1280, 720, 4);
        var motion = new HudMotion();
        motion.phase(InfSession.Phase.RAID, 0);
        assertTrue(motion.offer(HudFrame.VERSION, 0));
        String fee = "余额不足，撤离需要支付 ◈5000";
        String pack = "此撤离点无法携带背包通过";
        motion.receive(exitFrame(HudFrame.BLOCKED, 0, fee).encode(), 0);
        var first = withChat(font, view, motion, 10, 0);
        assertEquals(2, first.labels.size());
        assertTrue(first.labels.getLast().value.contains(fee));
        assertTrue(first.labels.getLast().value.contains("01:00"));
        var narrow = new Viewport(448, 360, 2);
        withChat(font, narrow, motion, 10, 2).label(fee);
        var line = withChat(font, narrow, motion, 12, 2).labels.getFirst().value;
        assertTrue(line.startsWith("生命 34  余额不足") && line.endsWith("◈5000"), line);

        motion.receive(exitFrame(HudFrame.BLOCKED, 0, pack).encode(), 50_000_000L);
        var changed = withChat(font, view, motion, 10, 0);
        assertTrue(changed.labels.getLast().value.contains(pack));
        assertFalse(changed.labels.getLast().value.contains(fee));
        assertEquals(first.panels, changed.panels);
        var restored = withChat(font, view, motion, 0, 0);
        restored.label(pack);
        restored.label("生命");
        assertEquals(4, restored.panels.size());

        motion.receive(PAIR.encode(), 100_000_000L);
        var available = withChat(font, view, motion, 10, 0);
        available.label("01:00  常驻撤离点  ↗ 右前 12345米");
    }

    @Test void narrowSummaryKeepsReasonsAndPrioritizesActiveCountdownEvenWithOneLine() throws IOException {
        var font = font(1);
        var view = new Viewport(448, 360, 2);
        var motion = new HudMotion();
        motion.phase(InfSession.Phase.RAID, 0);
        assertTrue(motion.offer(HudFrame.VERSION, 0));
        String reason = "此撤离点无法携带背包通过";
        motion.receive(exitFrame(HudFrame.BLOCKED, 0, reason).encode(), 0);
        assertTrue(withChat(font, view, motion, 10, 2).labels.getLast().value.contains(reason));
        motion.receive(exitFrame(HudFrame.BLOCKED, 0, "名额已满").encode(), 1);
        var single = withChat(font, view, motion, 12, 2);
        assertEquals(1, single.labels.size());
        assertTrue(single.labels.getFirst().value.contains("名额已满"));
        assertTrue(single.labels.getFirst().value.contains("生命 34"));

        motion.phase(InfSession.Phase.EXTRACTING, 2);
        long now = 50_000_000L;
        for (int left : new int[]{73, 1}) {
            motion.receive(exitFrame(HudFrame.BLOCKED, left, reason).encode(), now);
            now += 50_000_000L;
            for (int rows : new int[]{10, 12}) {
                var line = withChat(font, view, motion, rows, 2).labels.getLast().value;
                assertTrue(line.contains(left == 73 ? "撤离中 4 秒" : "撤离中 1 秒"), line);
                assertFalse(line.contains("背包"));
            }
        }
        assertTrue(withChat(font, view, motion, 10, 5).panels.isEmpty());
    }

    @Test void singleLineAtFullHealthNeverSplitsTheRecoveryTime() throws IOException {
        var view = new Viewport(1280, 720, 4);
        var motion = new HudMotion();
        motion.phase(InfSession.Phase.RAID, 0);
        assertTrue(motion.offer(HudFrame.VERSION, 0));
        for (float factor : new float[]{1, 1.25f}) {
            var font = font(factor);
            for (int seconds : new int[]{120, 119, 100}) {
                String time = seconds + " 秒";
                motion.receive(restricted("电网故障 · " + time + "后恢复").encode(), 0);
                var probe = withChat(font, view, motion, 12, 6);
                assertEquals(1, probe.labels.size());
                String line = probe.labels.getFirst().value;
                assertTrue(line.startsWith("生命 100  停电 ") && line.contains(time), line);
                if (factor == 1) assertTrue(line.endsWith(time + "后恢复"), line);
            }
            motion.receive(restricted("此撤离点无法携带背包通过").encode(), 0);
            withChat(font, view, motion, 12, 6).label("生命 100  禁止背包");
        }
    }

    @Test void standardPortraitNavigationKeepsTheFeeAndRestrictionAtWiderGlyphWidths() throws IOException {
        var view = new Viewport(448, 608, 2);
        for (var font : List.of(font(1), font(1.25f))) {
            var paid = render(font, view, restricted("余额不足，撤离需要支付 ◈30000"), 180_000_000L, 0);
            paid.label("行动中");
            assertTrue(paid.labels.stream().anyMatch(l -> l.value.contains("余额不足") && l.value.endsWith("◈30000")),
                    () -> paid.labels.toString());
            render(font, view, restricted("此撤离点无法携带背包通过"), 180_000_000L, 0).label("禁止背包");
            var outage = render(font, view, restricted("电网故障 · 120 秒后恢复"), 180_000_000L, 0);
            assertTrue(outage.labels.stream().anyMatch(l -> l.value.contains("120 秒")), () -> outage.labels.toString());
        }
    }

    @Test void temporaryChatReservesOnlyTheVisibleRowsAndReleasesThemOnFade() throws IOException {
        var view = new Viewport(1600, 900, 3);
        var font = font(1);
        var motion = new HudMotion();
        motion.phase(InfSession.Phase.RAID, 0);
        assertTrue(motion.offer(HudFrame.VERSION, 0));
        motion.receive(PAIR.encode(), 0);
        var idle = render(font, view, PAIR, 180_000_000L, 0);
        for (int rows : new int[]{1, 3, 10, 1, 0}) {
            var probe = new Probe(font, view);
            int chatTop = ChatSpace.top(view.height(), rows, 9, 1);
            RaidOverlay.draw(probe, InfSession.Phase.RAID, motion, 180_000_000L, 0, HudSettings.DEFAULT, chatTop);
            probe.check(0);
            assertEquals(rows == 0 ? 292 : chatTop - 3, probe.panels.getLast().bottom);
            assertEquals(idle.panels.subList(0, 2), probe.panels.subList(0, 2));
            if (rows == 0) assertEquals(idle.labels, probe.labels);
            assertSame(motion.current(0), motion.current(180_000_000L));
        }
    }

    @Test void portraitChatFallsBackOnlyWhenTheProjectedStackReachesTheReticle() throws IOException {
        var font = font(1);
        var motion = new HudMotion();
        motion.phase(InfSession.Phase.RAID, 0);
        assertTrue(motion.offer(HudFrame.VERSION, 0));
        assertEquals(-1, motion.receive(PAIR.encode(), 0));
        for (var view : List.of(new Viewport(448, 608, 2), new Viewport(480, 600, 2))) {
            for (int rows : new int[]{0, 1, 10, 0}) {
                int top = ChatSpace.top(view.height(), rows, 9, 1);
                var probe = new Probe(font, view);
                RaidOverlay.draw(probe, InfSession.Phase.RAID, motion, 180_000_000L, 0, HudSettings.DEFAULT, top);
                probe.check(0);
                probe.checkCanvas(List.of(new Box(0, top, view.width(), view.height())));
                if (rows == 10) {
                    assertEquals(1, probe.panels.size());
                    assertTrue(probe.labels.getFirst().value.startsWith("生命 34  体力 10"));
                } else {
                    probe.label("生命");
                    probe.label("体力");
                }
            }
        }
        // At 240 wide, compact mode ends at x=108 and the reticle starts at x=112.
        var compact = new Probe(font, new Viewport(480, 600, 2));
        RaidOverlay.draw(compact, InfSession.Phase.RAID, motion, 180_000_000L, 0,
                HudSettings.DEFAULT.toggleDensity(), ChatSpace.top(300, 10, 9, 1));
        compact.check(0);
        compact.label("生命");

        // Three effect icons reduce the available width. At this scale the raw x=120
        // would collide, but the projected edge is left of the reserved x=104.
        var scaled = new Probe(font, new Viewport(448, 532, 2));
        RaidOverlay.draw(scaled, InfSession.Phase.RAID, motion, 180_000_000L, 3,
                HudSettings.DEFAULT, ChatSpace.top(266, 10, 9, 1));
        scaled.check(3);
        scaled.label("生命");
        assertTrue(scaled.scale < 1 && scaled.panels.getLast().right * scaled.scale <= 104);
    }

    @Test void chatNeverCoversLiveTextOrMetersAcrossGuiAndChatScales() throws IOException {
        var font = font(1);
        for (var view : List.of(new Viewport(1280, 720, 4), new Viewport(1280, 960, 4),
                new Viewport(1281, 721, 3), new Viewport(1600, 900, 2), new Viewport(1600, 900, 3),
                new Viewport(1920, 1080, 4), new Viewport(3440, 1440, 4),
                new Viewport(448, 608, 2), new Viewport(480, 600, 2))) {
            for (var sample : List.of(PAIR, LONG, LEGACY, HOLD, SOLO)) {
                var motion = new HudMotion();
                var phase = sample.holdLeft() > 0 ? InfSession.Phase.EXTRACTING : InfSession.Phase.RAID;
                motion.phase(phase, 0);
                assertTrue(motion.offer(HudFrame.VERSION, 0));
                assertEquals(-1, motion.receive(sample.encode(), 0));
                for (var style : List.of(HudSettings.DEFAULT, new HudSettings(true, 45, false))) {
                    for (int effects : new int[]{0, 1, 9}) {
                        for (float chatScale : new float[]{.5f, .75f, 1f}) {
                            for (int rows : new int[]{1, 4, 5, 8, 10, 20}) {
                                int top = ChatSpace.top(view.height(), rows, rows == 5 ? 18 : 9, chatScale);
                                var probe = new Probe(font, view);
                                RaidOverlay.draw(probe, phase, motion, 180_000_000L, effects, style, top);
                                probe.check(effects);
                                probe.checkCanvas(List.of(new Box(0, top, view.width(), view.height())));
                                if (rows <= 10 && effects == 0) {
                                    assertTrue(probe.labels.stream().anyMatch(label -> label.value.startsWith("生命")));
                                    if (sample == HOLD) assertTrue(probe.labels.stream().anyMatch(label -> label.value.contains("4 秒")));
                                }
                                assertTrue(probe.panelColors.stream().allMatch(color -> color == style.panel()));
                            }
                        }
                    }
                }
            }
        }
    }

    @Test void shortPreviewsKeepSkillsClearOfNavigationAndExtraction() throws IOException {
        var fonts = List.of(font(1), font(1.25f));
        // Forced Unicode rounds automatic GUI scale 3 up to 4 on a 1280x720 display.
        for (var screen : List.of(new Viewport(1280, 720, 4), new Viewport(1281, 721, 4),
                new Viewport(320, 239, 1), new Viewport(519, 180, 1), new Viewport(520, 180, 1),
                new Viewport(860, 199, 1), new Viewport(860, 200, 1))) {
            var layout = HudEditor.Layout.fit(screen.width(), screen.height());
            var p = layout.preview();
            var canvas = new Viewport(layout.canvasWidth(), layout.canvasHeight(), 1);
            float scale = layout.previewScale();
            assertTrue(canvas.width() * scale <= p.w() + 0.001f);
            assertEquals(p.h(), canvas.height() * scale, 0.001f);
            for (var font : fonts) {
                for (var sample : List.of(HudEditor.EXAMPLE, HOLD, LONG, PAIR, SOLO, LEGACY)) {
                    for (boolean compact : List.of(false, true)) {
                        for (boolean coordinates : List.of(false, true)) {
                            var probe = new Probe(font, canvas);
                            RaidOverlay.preview(probe, sample, new HudSettings(compact, 84, coordinates));
                            probe.checkCanvas(List.of());
                            probe.label("生命");
                            if (sample == HudEditor.EXAMPLE) probe.label("12 秒");
                            if (sample == HOLD) {
                                probe.label("撤离中");
                                probe.label("就绪");
                                var navigation = probe.panels.getFirst();
                                int meterBottom = probe.marks.stream().filter(m -> m.top == navigation.bottom)
                                        .mapToInt(Box::bottom).max().orElseThrow();
                                var skill = probe.panels.get(2);
                                assertTrue((skill.top - meterBottom) * scale >= 2,
                                        "skill covers extraction meter");
                            }
                        }
                    }
                }
            }
        }
    }

    @Test void everyStyleFitsBothThePreviewAndTheLiveRaid() throws IOException {
        int cases = 0;
        for (var font : List.of(font(1), font(1.25f))) {
            for (var screen : List.of(new Viewport(320, 240, 1), new Viewport(641, 481, 2),
                    new Viewport(519, 240, 1), new Viewport(520, 240, 1), new Viewport(3440, 1440, 4),
                    new Viewport(5120, 1440, 1))) {
                var layout = HudEditor.Layout.fit(screen.width(), screen.height());
                var preview = new Viewport(layout.preview().w(), layout.preview().h(), 1);
                var editor = new HudEditor(HudSettings.DEFAULT);
                for (var control : HudEditor.Control.values()) {
                    var button = layout.button(control);
                    assertTrue(font.width(control.label) + 16 <= button.w());
                }
                editor.edit(HudEditor.Control.DENSITY);
                assertTrue(font.width(HudEditor.TITLE) + font.width(editor.status(LONG)) + 40 < layout.frame().w());
                for (var sample : List.of(HudEditor.EXAMPLE, LEGACY, LONG, HOLD, PAIR, SOLO)) {
                    var phase = sample.holdLeft() == 0 ? InfSession.Phase.RAID : InfSession.Phase.EXTRACTING;
                    var hud = new HudMotion();
                    hud.phase(phase, 0);
                    assertTrue(hud.offer(HudFrame.VERSION, 0));
                    hud.receive(sample.encode(), 0);
                    for (boolean compact : List.of(false, true)) {
                        for (boolean coordinates : List.of(false, true)) {
                            for (int opacity : new int[]{45, 65, 84, 100}) {
                                var style = new HudSettings(compact, opacity, coordinates);
                                var miniature = new Probe(font, preview);
                                RaidOverlay.preview(miniature, sample, style);
                                miniature.checkCanvas(List.of());
                                var real = new Probe(font, screen);
                                RaidOverlay.draw(real, phase, hud, 180_000_000, 8, style);
                                real.check(8);
                                for (var rendered : List.of(miniature, real)) {
                                    assertEquals(coordinates, rendered.labels.stream().anyMatch(l -> l.value.startsWith("X ")));
                                    assertEquals(style.panel(), (int) rendered.panelColors.getFirst());
                                    assertTrue(rendered.panelColors.stream().allMatch(c -> c == style.panel()));
                                    assertEquals(compact ? 100 : 112, rendered.panels.getLast().right - rendered.panels.getLast().left);
                                    rendered.label("生命");
                                    if (sample == HOLD) rendered.label("倒地");
                                    if (sample == LONG) rendered.label("断线");
                                }
                                cases++;
                            }
                        }
                    }
                }
            }
        }
        assertEquals(1152, cases);
    }

    @Test void scaledFramebuffersKeepAllPanelsAndMetersInsideTheSafeArea() throws IOException {
        int[][] sizes = {{320, 240}, {321, 241}, {640, 480}, {641, 481}, {854, 480}, {960, 720},
                {1279, 959}, {1280, 960}, {1365, 767}, {1600, 900}, {1919, 1079}, {1920, 1080},
                {2560, 1440}, {3440, 1440}, {3841, 2161}, {5120, 1440}};
        int cases = 0;
        for (var font : List.of(font(1), font(1.25f))) {
            for (int[] size : sizes) {
                int max = Math.min(size[0] / 320, size[1] / 240);
                for (int scale = 1; scale <= max; scale++) {
                    var view = new Viewport(size[0], size[1], scale);
                    for (var frame : List.of(LONG, HOLD, LEGACY, PAIR, SOLO)) {
                        for (int effects : new int[]{0, 1, 8}) {
                            for (long now : new long[]{0, 90_000_000, 180_000_000}) {
                                var probe = render(font, view, frame, now, effects);
                                assertEquals(frame.detail() != null && !frame.has(HudFrame.DOWN) ? 4 : 3, probe.panels.size());
                                probe.label("生命");
                                probe.label(frame.has(HudFrame.HEAVY) ? "超载" : frame.has(HudFrame.TIRED) ? "力竭" : "体力");
                                cases++;
                            }
                        }
                    }
                }
            }
        }
        System.out.println("Verified " + cases + " scaled raid layouts");
    }

    @Test void shortLiveRaidsSeparateTheExtractionMeterAndSkillThroughoutEntrance() throws IOException {
        var fonts = List.of(font(1), font(1.25f));
        var phase = InfSession.Phase.EXTRACTING;
        var motion = new HudMotion();
        motion.phase(phase, 0);
        assertTrue(motion.offer(HudFrame.VERSION, 0));
        assertEquals(-1, motion.receive(HOLD.encode(), 0));
        for (var view : List.of(new Viewport(1280, 720, 4), new Viewport(1281, 721, 4),
                new Viewport(1366, 768, 4), new Viewport(320, 239, 1), new Viewport(488, 180, 1))) {
            for (var font : fonts) {
                for (var style : List.of(HudSettings.DEFAULT, HudSettings.DEFAULT.toggleDensity())) {
                    for (int effects : new int[]{0, 1, 6, 8, 12}) {
                        for (long now : new long[]{0, 90_000_000, 180_000_000}) {
                            var probe = new Probe(font, view);
                            RaidOverlay.draw(probe, phase, motion, now, effects, style);
                            probe.label("撤离中");
                            probe.label("4 秒");
                            probe.label("就绪");
                            probe.label("生命");
                            probe.label("力竭");
                            probe.label("倒地");
                            var navigation = probe.panels.getFirst();
                            var skill = probe.panels.get(2);
                            var meter = probe.marks.stream().filter(m -> m.top == navigation.bottom).findFirst().orElseThrow();
                            assertTrue((skill.top - meter.bottom) * probe.scale >= 2,
                                    () -> view + " extraction " + meter + " skill " + skill);
                            probe.check(effects);
                        }
                    }
                }
            }
        }
    }

    @Test void hotbarClearanceIsStableDuringEntranceIncludingOddWidths() throws IOException {
        var font = font(1);
        for (int width = 320; width <= 520; width++) {
            var view = new Viewport(width, 240, 1);
            int bottom = width < 488 ? 162 : 232;
            for (long now : new long[]{0, 90_000_000, 180_000_000}) {
                var panel = render(font, view, LONG, now, 0).panels.getLast();
                assertEquals(bottom, panel.bottom);
                if (bottom == 232) assertTrue(width / 2 - 120 - panel.right >= 4);
            }
        }
    }

    @Test void narrowRowsKeepFullTimersSuffixesAndCoordinates() throws IOException {
        var narrow = new Viewport(320, 240, 1);
        var font = font(1);
        var normal = render(font, narrow, LONG, 180_000_000, 1);
        normal.label("1789569:43");
        normal.label("65535 秒");
        normal.label("100%");
        normal.label("断线");
        normal.label("X -1234  Y 65  Z -1234");
        assertTrue(normal.labels.stream().anyMatch(l -> l.value.startsWith("明月") && l.value.endsWith(" 1234m")));
        var holding = render(font, narrow, HOLD, 180_000_000, 1);
        for (var label : List.of("撤离中", "4 秒", "倒地", "30%", "就绪", "X -2147483648", "Y 2147483647", "Z -29999999")) {
            holding.label(label);
        }
        assertTrue(holding.labels.stream().anyMatch(l -> l.value.endsWith(" 2147483647m")));
        var old = render(font, narrow, LEGACY, 180_000_000, 0);
        assertTrue(old.labels.stream().anyMatch(l -> l.value.endsWith(" 5000m")));
        assertTrue(old.labels.stream().anyMatch(l -> l.value.endsWith(" 断线")));
        assertTrue(old.labels.stream().noneMatch(l -> l.value.contains("%")));
        var wide = render(font, new Viewport(3440, 1440, 4), LONG, 180_000_000, 1);
        wide.label(LONG.mates().getFirst());
        System.out.println("320x240 " + normal.labels + ", panels " + normal.panels);
        System.out.println("3440x1440 at 4x " + wide.panels + " " + wide.label(LONG.mates().getFirst()));
    }

    @Test void fractionalLastPixelDoesNotEatCoordinatesOrMoveTheHotbar() throws IOException {
        var view = new Viewport(641, 481, 2);
        assertEquals(321, view.width());
        assertEquals(241, view.height());
        var probe = render(font(1), view, PAIR, 180_000_000, 0);
        probe.label("01:00");
        probe.label("↗ 右前 12345米");
        probe.label("白鸮 · 急救脉冲");
        probe.label("8 秒");
        int y = probe.label("X -29999999  Y -64").top;
        assertEquals(y + 12, probe.label("Z 29999999").top);
        assertEquals(163, probe.panels.getLast().bottom);
        System.out.println("641x481 at 2x " + probe.panels);
    }

    @Test void privateWorldBadgesReplaceOnlyTheLobbyTextAndAvoidEffects() throws IOException {
        var session = new InfSession();
        session.hello(1);
        session.state(0);
        var hud = new HudMotion();
        hud.phase(session.phase(), 0);
        var font = font(1);
        for (int mode : new int[]{1, 0, 2, 0}) {
            session.practice(mode);
            for (int effects : new int[]{0, 2}) {
                var probe = new Probe(font, new Viewport(1280, 720, 4));
                RaidOverlay.draw(probe, session.phase(), hud, 180_000_000, effects, HudSettings.DEFAULT,
                        probe.guiHeight(), session.badgeLabel());
                probe.check(effects);
                assertEquals(List.of("INF", mode == 1 ? "靶场" : mode == 2 ? "训练" : "大厅"),
                        probe.labels.stream().map(Label::value).toList());
                assertEquals(1, probe.panels.size());
            }
        }
    }

    @Test void fallbackBadgeKeepsEachOriginalPhaseBelowTheEffects() throws IOException {
        var font = font(1);
        for (var phase : InfSession.Phase.values()) {
            for (int effects : new int[]{0, 2}) {
                for (long now : new long[]{0, 90_000_000, 180_000_000}) {
                    var motion = new HudMotion();
                    motion.phase(phase, 0);
                    var probe = new Probe(font, new Viewport(961, 721, 3));
                    RaidOverlay.draw(probe, phase, motion, now, effects, HudSettings.DEFAULT);
                    probe.check(effects);
                    probe.label("INF");
                    probe.label(phase.label);
                    assertEquals(1, probe.panels.size());
                }
            }
        }
    }

    @Test void onlyTheBadgeRemainsAfterTimeoutOrOptOut() throws IOException {
        var font = font(1);
        var phase = InfSession.Phase.RAID;
        var motion = new HudMotion();
        motion.phase(phase, 0);
        var view = new Viewport(1365, 767, 3);
        assertEquals(455, view.width());
        assertEquals(256, view.height());
        for (boolean optOut : List.of(false, true)) {
            assertTrue(motion.offer(HudFrame.VERSION, 0));
            motion.receive(LONG.encode(), 0);
            var live = new Probe(font, view);
            RaidOverlay.draw(live, phase, motion, 1_999_999_999L, 1, HudSettings.DEFAULT);
            live.check(1);
            assertEquals(4, live.panels.size());
            if (optOut) assertFalse(motion.offer(0, 1_999_999_999L));
            var fallback = new Probe(font, view);
            RaidOverlay.draw(fallback, phase, motion, optOut ? 1_999_999_999L : 2_000_000_000L, 1, HudSettings.DEFAULT);
            fallback.check(1);
            assertEquals(List.of("INF", "局内"), fallback.labels.stream().map(Label::value).toList());
            assertEquals(1, fallback.panels.size());
        }
    }
}
