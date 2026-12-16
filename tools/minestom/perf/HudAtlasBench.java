package net.infnetwork.snowball.craftov.minestom.hud;

import com.sun.management.ThreadMXBean;
import net.infnetwork.snowball.craftov.core.hud.HudFrame;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.minestom.server.network.NetworkBuffer;
import net.minestom.server.network.packet.server.play.BossBarPacket;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Locale;
import java.util.UUID;

/** One offline JVM per distribution. All measured frames start at the same immutable render inputs. */
public final class HudAtlasBench {
    private static final UUID BAR = UUID.fromString("00000000-0000-4000-8000-000000000734");
    private static final String LONG = "边界测试 🌿 超长中文名称与间隔 ABC 0123456789 ".repeat(4);
    private static final int FRAMES = 96;
    private static final ThreadMXBean BEAN = ManagementFactory.getPlatformMXBean(ThreadMXBean.class);
    private static volatile Object sink;

    private enum Scene { FULL, LEGACY_HAND, NATIVE_LAYERS }
    private enum Stage { RENDER, RENDER_ADD, RENDER_UPDATE }

    private record Frame(RaidOverlay state, OverlayBoard board, HitMarker marker, int directions,
                         DefeatBadge badge, boolean nativeHand) {
        Component render() { return state.render(board, marker, directions, badge, nativeHand); }
    }

    private static Frame[] corpus(Scene scene) {
        var frames = new Frame[FRAMES];
        for (int i = 0; i < frames.length; i++) {
            // The board quantizes yaw to five degrees. Exercise a full turn and the signed wrap.
            int heading = i * 5 - 180;
            boolean full = scene == Scene.FULL;
            boolean longText = i % 7 == 0;
            int mates = i / 4 % 3;
            var board = full ? new OverlayBoard(longText ? LONG : "试验场 · 常规", 120 - i,
                    i % 2 == 0 ? 9876 : 123456789, i % 4 == 0 ? "撤离中 3秒" : "↗ 126m 北门",
                    longText ? LONG : "", longText, "白鸮 · 急救脉冲 就绪", mates > 0 ? "甲 76% 9m" : "",
                    mates > 1 ? "乙 断线" : "", i % 5 == 0 ? "" : "126m", "小队 2  -123  64  987", heading) : null;
            var condition = full ? new HudFrame.Condition(i % 5 == 0 ? -1 : 100 - i, i, 2, 3,
                    i % 5 == 1 ? 127 : 0, i % 5 == 2 || i % 5 == 4 ? 127 : 0,
                    i % 5 >= 3 ? 127 : 0, i % 2 == 0) : null;
            // Every progress step appears once for each animation and once at rest.
            var progress = switch (i % 3) {
                case 0 -> HandProgress.draw(0, 32, i / 3);
                case 1 -> HandProgress.restore(0, 32, i / 3);
                default -> HandProgress.IDLE;
            };
            var reticle = switch (i % 10) {
                case 0 -> Reticle.FOCUSED;
                case 1 -> Reticle.DOT;
                default -> Reticle.nearest(3 + i % 38);
            };
            var clock = i % 4 == 0 ? new ActionClock(ActionClock.Kind.EXIT, "撤离中", 101 - i, i % 32 + 1) : null;
            var state = new RaidOverlay(full ? 100 - i : -1, full ? i : 100, full && i % 7 == 0, condition,
                    longText ? LONG : "测试物品", i % 31, i % 2 == 0 ? 0 : 60, "测试储备", "单发", 30,
                    false, reticle, progress, longText ? LONG : "", clock);
            var marker = i % 4 == 1 ? HitMarker.values()[i / 4 % 3] : null;
            var badge = i % 8 == 2 ? new DefeatBadge(1 + i / 8, 0) : null;
            int directions = i % 9 == 8 ? 255 : 1 << (i % 9);
            frames[i] = new Frame(state, board, marker, directions, badge, scene == Scene.NATIVE_LAYERS);
        }
        return frames;
    }

    private static byte[] packet(Component title, Stage stage) {
        BossBarPacket.Action action = switch (stage) {
            case RENDER_ADD -> new BossBarPacket.AddAction(title, .625f, BossBar.Color.YELLOW,
                    BossBar.Overlay.PROGRESS, (byte) 0);
            case RENDER_UPDATE -> new BossBarPacket.UpdateTitleAction(title);
            case RENDER -> throw new IllegalArgumentException("No packet in render-only mode");
        };
        return NetworkBuffer.makeArray(BossBarPacket.SERIALIZER, new BossBarPacket(BAR, action));
    }

    // A single length-prefixed stream preserves packet boundaries, including the UUID and action.
    private static final class Wire implements AutoCloseable {
        private final DataOutputStream out;
        private final DataInputStream in;
        private int packets;
        private long bytes;

        Wire(Path path, boolean baseline) throws IOException {
            out = baseline ? new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(path))) : null;
            in = baseline ? null : new DataInputStream(new BufferedInputStream(Files.newInputStream(path)));
        }

        void check(String name, Component title) throws IOException {
            for (var stage : new Stage[]{Stage.RENDER_ADD, Stage.RENDER_UPDATE}) {
                byte[] actual = packet(title, stage);
                if (out != null) {
                    out.writeInt(actual.length);
                    out.write(actual);
                } else {
                    int length = in.readInt();
                    if (length != actual.length) throw new IOException(name + " " + stage + " length "
                            + length + " -> " + actual.length);
                    byte[] expected = new byte[length];
                    in.readFully(expected);
                    int offset = Arrays.mismatch(expected, actual);
                    if (offset >= 0) throw new IOException(name + " " + stage + " byte " + offset + " changed from "
                            + Byte.toUnsignedInt(expected[offset]) + " to " + Byte.toUnsignedInt(actual[offset]));
                }
                packets++;
                bytes += actual.length;
            }
        }

        @Override public void close() throws IOException {
            if (out != null) out.close();
            if (in != null) in.close();
        }
    }

    private static void verify(Frame[][] corpus, Path path, boolean baseline) throws IOException {
        try (var wire = new Wire(path, baseline)) {
            for (var scene : Scene.values()) {
                var frames = corpus[scene.ordinal()];
                for (int i = 0; i < frames.length; i++) wire.check(scene + "/" + i, frames[i].render());
            }
            // Boundary probes and countdown-only titles do not affect the measured scene mix.
            for (int delta : new int[]{-257, -256, -1, 0, 1, 256, 257}) {
                var atlas = new OverlayAtlas();
                atlas.glyph(delta, Component.text("·"), 0);
                wire.check("space/" + delta, atlas.build());
            }
            for (var kind : ActionClock.Kind.values()) {
                for (int step = 1; step <= 32; step++) {
                    var clock = new ActionClock(kind, "进度", 33 - step, step);
                    wire.check(kind + "/" + step, RaidOverlay.countdown(clock).render(null));
                }
            }
            if (!baseline && wire.in.read() != -1) throw new IOException("Unmatched trailing baseline data");
            System.err.printf("%s %d packets, %d payload bytes%n", baseline ? "Recorded" : "PASS byte equality for",
                    wire.packets, wire.bytes);
        }
    }

    private static void run(Frame[] frames, Stage stage, int passes) {
        for (int pass = 0; pass < passes; pass++) {
            for (Frame frame : frames) {
                Component title = frame.render();
                // Make each result escape without traversing the component or retaining a frame history.
                sink = stage == Stage.RENDER ? title : packet(title, stage);
            }
        }
    }

    public static void main(String[] args) throws IOException {
        boolean baseline = args[0].equals("before");
        var corpus = new Frame[Scene.values().length][];
        for (var scene : Scene.values()) corpus[scene.ordinal()] = corpus(scene);
        verify(corpus, Path.of(args[1]), baseline);
        if (args[2].equals("--verify")) return;
        boolean smoke = args[2].equals("--smoke");
        // A short run can finish a stage while the optimizing compiler is still active.
        int warmup = smoke ? 1 : args[2].equals("--steady") ? 1024 : 128;
        int passes = smoke ? 1 : 32, samples = smoke ? 1 : 7;
        if (BEAN == null || !BEAN.isThreadAllocatedMemorySupported() || !BEAN.isCurrentThreadCpuTimeSupported()) {
            throw new IllegalStateException("Requires thread allocation and CPU counters");
        }
        if (!BEAN.isThreadAllocatedMemoryEnabled()) BEAN.setThreadAllocatedMemoryEnabled(true);
        if (!BEAN.isThreadCpuTimeEnabled()) BEAN.setThreadCpuTimeEnabled(true);
        System.err.printf("%s %s warmup=%d frames, samples=%d x %d frames per scene/stage%n",
                args[0], args[2], warmup * FRAMES, samples, passes * FRAMES);
        for (var stage : Stage.values()) {
            for (var frames : corpus) run(frames, stage, warmup);
            for (int sample = 1; sample <= samples; sample++) {
                for (var scene : Scene.values()) {
                    var frames = corpus[scene.ordinal()];
                    int n = passes * frames.length;
                    long allocated = BEAN.getCurrentThreadAllocatedBytes();
                    long cpu = BEAN.getCurrentThreadCpuTime();
                    long start = System.nanoTime();
                    run(frames, stage, passes);
                    long elapsed = System.nanoTime() - start;
                    cpu = BEAN.getCurrentThreadCpuTime() - cpu;
                    allocated = BEAN.getCurrentThreadAllocatedBytes() - allocated;
                    System.out.printf(Locale.ROOT, "%s,%s,%s,%d,%d,%.2f,%.2f,%.2f%n", args[0], scene, stage,
                            sample, n, (double) allocated / n, (double) elapsed / n, (double) cpu / n);
                }
            }
        }
    }
}
