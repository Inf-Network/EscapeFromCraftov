package craftovshots;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_BOOLEAN;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashSet;
import java.util.Set;
import javax.imageio.ImageIO;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWCharCallbackI;
import org.lwjgl.glfw.GLFWCharModsCallbackI;
import org.lwjgl.glfw.GLFWCursorEnterCallbackI;
import org.lwjgl.glfw.GLFWCursorPosCallbackI;
import org.lwjgl.glfw.GLFWKeyCallbackI;
import org.lwjgl.glfw.GLFWMouseButtonCallbackI;
import org.lwjgl.glfw.GLFWScrollCallbackI;
import org.lwjgl.glfw.GLFWWindowFocusCallbackI;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL30;

/**
 * What the patched GLFW calls (see {@link Agent}). Everything but {@link #callback} and
 * {@link #focusCallback} runs on the render thread, the only one that touches this state.
 */
public final class Hooks {
    private static long window;
    private static GLFWKeyCallbackI keyFn;
    private static GLFWCharCallbackI charFn;
    private static GLFWCharModsCallbackI charModsFn;
    private static GLFWMouseButtonCallbackI buttonFn;
    private static GLFWCursorPosCallbackI cursorFn;
    private static GLFWCursorEnterCallbackI enterFn;
    private static GLFWScrollCallbackI scrollFn;
    private static GLFWWindowFocusCallbackI focusFn;

    private static final Set<Integer> KEYS = new HashSet<>();
    private static final Set<Integer> BUTTONS = new HashSet<>();
    private static boolean focusGiven;
    private static boolean placed;
    private static int resizes;
    /** Frames drawn so far (ping reports it, so a caller can tell the client's frame rate). */
    private static long frames;
    /**
     * Per-frame strips while {@link #stripping}: a band across the middle of the frame, scaled down by
     * {@link #STRIP_SCALE} to grey levels, with its swap time. The agent's strip command writes them out
     * for camera motion analysis (tools/shots/scenes/shake.py).
     */
    static final java.util.List<byte[]> STRIPS = new java.util.ArrayList<>();
    static final java.util.List<Long> STRIP_TIMES = new java.util.ArrayList<>();
    static volatile boolean stripping;
    static int stripW;
    static int stripH;
    static final int STRIP_SCALE = 4;

    private static void strip(long w) {
        int[] fw = new int[1];
        int[] fh = new int[1];
        GLFW.glfwGetFramebufferSize(w, fw, fh);
        int width = fw[0] / STRIP_SCALE * STRIP_SCALE;
        int band = fh[0] / 3 / STRIP_SCALE * STRIP_SCALE;   // the middle third, the crosshair's row in it
        int y0 = (fh[0] - band) / 2;
        ByteBuffer px = ByteBuffer.allocateDirect(width * band * 4);
        int readFramebuffer = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        int packBuffer = GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING);
        int alignment = GL11.glGetInteger(GL11.GL_PACK_ALIGNMENT);
        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, 0);
        int readBuffer = GL11.glGetInteger(GL11.GL_READ_BUFFER);
        GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, 0);
        GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1);
        GL11.glReadBuffer(GL11.GL_BACK);
        GL11.glReadPixels(0, y0, width, band, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, px);
        GL11.glReadBuffer(readBuffer);
        GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, alignment);
        GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, packBuffer);
        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, readFramebuffer);
        int sw = width / STRIP_SCALE;
        int sh = band / STRIP_SCALE;
        byte[] out = new byte[sw * sh];
        for (int y = 0; y < sh; y++) {
            for (int x = 0; x < sw; x++) {
                // One pixel per block (cheap enough to do every frame without costing frames).
                int i = ((y * STRIP_SCALE) * width + x * STRIP_SCALE) * 4;
                int sum = (px.get(i) & 0xFF) * 3 + (px.get(i + 1) & 0xFF) * 6 + (px.get(i + 2) & 0xFF);
                out[(sh - 1 - y) * sw + x] = (byte) (sum / 10);
            }
        }
        synchronized (STRIPS) {
            if (STRIPS.size() < 2000) {
                stripW = sw;
                stripH = sh;
                STRIPS.add(out);
                STRIP_TIMES.add(System.nanoTime());
            }
        }
    }

    /** Swap times (System.nanoTime) while {@link #recording}: the frame timer behind the agent's frames command. */
    static final java.util.List<Long> SWAPS = new java.util.ArrayList<>();
    static volatile boolean recording;

    private Hooks() {
    }

    // ------------------------------------------------------------------------------- from GLFW

    public static synchronized void callback(long w, Object fn, String kind) {
        window = w;
        switch (kind) {
            case "key" -> keyFn = (GLFWKeyCallbackI) fn;
            case "char" -> charFn = (GLFWCharCallbackI) fn;
            case "charmods" -> charModsFn = (GLFWCharModsCallbackI) fn;
            case "button" -> buttonFn = (GLFWMouseButtonCallbackI) fn;
            case "cursor" -> cursorFn = (GLFWCursorPosCallbackI) fn;
            case "enter" -> enterFn = (GLFWCursorEnterCallbackI) fn;
            case "scroll" -> scrollFn = (GLFWScrollCallbackI) fn;
            default -> { }
        }
    }

    /** Keeps the client's focus callback and hands GLFW none in its place. */
    public static synchronized GLFWWindowFocusCallbackI focusCallback(long w, GLFWWindowFocusCallbackI fn) {
        window = w;
        focusFn = fn;
        focusGiven = false;
        return null;
    }

    public static boolean keyDown(long w, int key) {
        return KEYS.contains(key);
    }

    public static boolean buttonDown(long w, int button) {
        return BUTTONS.contains(button);
    }

    public static boolean ownsPointer() {
        return true;
    }

    /**
     * GLFW makes a bare JVM a regular app (Dock icon, menu bar) as it starts, and macOS brings such an
     * app to the front: none of that.
     */
    public static void beforeInit() {
        GLFW.glfwInitHint(GLFW.GLFW_COCOA_MENUBAR, GLFW.GLFW_FALSE);
    }

    /** [NSApp setActivationPolicy:NSApplicationActivationPolicyAccessory], through the FFM API. */
    public static void afterInit() {
        try (Arena arena = Arena.ofConfined()) {
            Linker linker = Linker.nativeLinker();
            SymbolLookup objc = SymbolLookup.libraryLookup("/usr/lib/libobjc.A.dylib", arena);
            MethodHandle getClass = linker.downcallHandle(objc.find("objc_getClass").orElseThrow(),
                    FunctionDescriptor.of(ADDRESS, ADDRESS));
            MethodHandle selector = linker.downcallHandle(objc.find("sel_registerName").orElseThrow(),
                    FunctionDescriptor.of(ADDRESS, ADDRESS));
            MemorySegment send = objc.find("objc_msgSend").orElseThrow();
            MethodHandle sendId = linker.downcallHandle(send, FunctionDescriptor.of(ADDRESS, ADDRESS, ADDRESS));
            MethodHandle sendLong = linker.downcallHandle(send, FunctionDescriptor.of(JAVA_BOOLEAN, ADDRESS, ADDRESS, JAVA_LONG));
            MemorySegment app = (MemorySegment) sendId.invokeExact((MemorySegment) getClass.invokeExact(arena.allocateFrom("NSApplication")),
                    (MemorySegment) selector.invokeExact(arena.allocateFrom("sharedApplication")));
            boolean set = (boolean) sendLong.invokeExact(app, (MemorySegment) selector.invokeExact(arena.allocateFrom("setActivationPolicy:")), 1L);
            if (!set) {
                System.err.println("[craftov-shots] macOS refused the accessory activation policy");
            }
        } catch (Throwable t) {
            System.err.println("[craftov-shots] could not make the client an accessory app: " + t);
        }
    }

    /**
     * No focus when the window opens or shows, and clicks go through it to whatever is below: a
     * click on it would otherwise give it the real keyboard, and a stray Escape and click on
     * Disconnect has taken a client off the server in the middle of a run.
     */
    public static void beforeCreateWindow() {
        GLFW.glfwWindowHint(GLFW.GLFW_FOCUSED, GLFW.GLFW_FALSE);
        GLFW.glfwWindowHint(GLFW.GLFW_FOCUS_ON_SHOW, GLFW.GLFW_FALSE);
        GLFW.glfwWindowHint(GLFW.GLFW_MOUSE_PASSTHROUGH, GLFW.GLFW_TRUE);
    }

    /** Right after GLFW has delivered the real events of this frame. */
    public static void pump() {
        if (window == 0) {
            return;
        }
        try {
            setUp();
            Agent.Batch batch;
            while ((batch = Agent.BATCHES.poll()) != null) {
                try {
                    for (Agent.Ev ev : batch.events()) {
                        deliver(ev);
                    }
                    batch.done().complete(null);
                } catch (Throwable t) {
                    batch.done().completeExceptionally(t);
                }
            }
        } catch (Throwable t) {
            Agent.status = "error " + t;
        }
    }

    /** The finished frame is in the back buffer: read it for any screenshot asked for. */
    public static void beforeSwap(long w) {
        frames++;
        if (recording) {
            long now = System.nanoTime();
            synchronized (SWAPS) {
                if (SWAPS.size() < 100_000) {
                    SWAPS.add(now);
                }
            }
        }
        if (stripping) {
            strip(w);
        }
        if (Agent.SHOTS.isEmpty()) {
            return;
        }
        int[] fw = new int[1];
        int[] fh = new int[1];
        GLFW.glfwGetFramebufferSize(w, fw, fh);
        int width = fw[0];
        int height = fh[0];
        ByteBuffer pixels = ByteBuffer.allocateDirect(width * height * 4);
        // Leave the GL state as the client had it: it caches some of it.
        int readFramebuffer = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        int packBuffer = GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING);
        int alignment = GL11.glGetInteger(GL11.GL_PACK_ALIGNMENT);
        int rowLength = GL11.glGetInteger(GL11.GL_PACK_ROW_LENGTH);
        int skipRows = GL11.glGetInteger(GL11.GL_PACK_SKIP_ROWS);
        int skipPixels = GL11.glGetInteger(GL11.GL_PACK_SKIP_PIXELS);
        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, 0);
        int readBuffer = GL11.glGetInteger(GL11.GL_READ_BUFFER);
        GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, 0);
        GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1);
        GL11.glPixelStorei(GL11.GL_PACK_ROW_LENGTH, 0);
        GL11.glPixelStorei(GL11.GL_PACK_SKIP_ROWS, 0);
        GL11.glPixelStorei(GL11.GL_PACK_SKIP_PIXELS, 0);
        GL11.glReadBuffer(GL11.GL_BACK);
        GL11.glReadPixels(0, 0, width, height, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, pixels);
        GL11.glReadBuffer(readBuffer);
        GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, alignment);
        GL11.glPixelStorei(GL11.GL_PACK_ROW_LENGTH, rowLength);
        GL11.glPixelStorei(GL11.GL_PACK_SKIP_ROWS, skipRows);
        GL11.glPixelStorei(GL11.GL_PACK_SKIP_PIXELS, skipPixels);
        GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, packBuffer);
        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, readFramebuffer);

        Agent.Shot shot;
        while ((shot = Agent.SHOTS.poll()) != null) {
            Agent.Shot s = shot;
            s.captured().complete(null);
            Agent.ENCODER.execute(() -> {
                try {
                    writePng(pixels, width, height, s.path());
                    s.written().complete(null);
                } catch (Throwable t) {
                    s.written().completeExceptionally(t);
                }
            });
        }
    }

    // ------------------------------------------------------------------------------- input

    /**
     * Once the window exists: size it so the framebuffer has the size shots.py asked for (a Retina
     * screen doubles it), park it in the bottom right corner out of the way, and tell the client it
     * has focus.
     */
    private static void setUp() {
        int[] fw = new int[1];
        int[] fh = new int[1];
        int[] ww = new int[1];
        int[] wh = new int[1];
        GLFW.glfwGetFramebufferSize(window, fw, fh);
        GLFW.glfwGetWindowSize(window, ww, wh);
        if (fw[0] <= 0 || fh[0] <= 0) {
            return;
        }
        boolean sized = Agent.targetWidth <= 0 || (fw[0] == Agent.targetWidth && fh[0] == Agent.targetHeight);
        // The client sets its window size again while it starts, so this checks on every frame;
        // a few tries cover a size the screen's scale cannot hit exactly.
        if (!sized && resizes < 8) {
            resizes++;
            GLFW.glfwSetWindowSize(window, Math.round(Agent.targetWidth * (float) ww[0] / fw[0]),
                    Math.round(Agent.targetHeight * (float) wh[0] / fh[0]));
            return;
        }
        if (!placed) {
            placed = true;
            int[] x = new int[1];
            int[] y = new int[1];
            int[] w = new int[1];
            int[] h = new int[1];
            GLFW.glfwGetMonitorWorkarea(GLFW.glfwGetPrimaryMonitor(), x, y, w, h);
            GLFW.glfwSetWindowPos(window, Math.max(x[0], x[0] + w[0] - ww[0] - 16), Math.max(y[0] + 32, y[0] + h[0] - wh[0] - 16));
        }
        GLFWWindowFocusCallbackI focus;
        synchronized (Hooks.class) {
            focus = focusGiven ? null : focusFn;
            focusGiven = focusFn != null;
        }
        if (focus != null) {
            focus.invoke(window, true);
            if (enterFn != null) {
                enterFn.invoke(window, true);
            }
        }
        boolean ready = keyFn != null && buttonFn != null && cursorFn != null && focusGiven;
        Agent.status = (ready ? "ready" : "loading") + " " + fw[0] + "x" + fh[0] + " " + ww[0] + "x" + wh[0] + " frames=" + frames;
    }

    private static int mods() {
        int mods = 0;
        if (KEYS.contains(GLFW.GLFW_KEY_LEFT_SHIFT) || KEYS.contains(GLFW.GLFW_KEY_RIGHT_SHIFT)) {
            mods |= GLFW.GLFW_MOD_SHIFT;
        }
        if (KEYS.contains(GLFW.GLFW_KEY_LEFT_CONTROL) || KEYS.contains(GLFW.GLFW_KEY_RIGHT_CONTROL)) {
            mods |= GLFW.GLFW_MOD_CONTROL;
        }
        if (KEYS.contains(GLFW.GLFW_KEY_LEFT_ALT) || KEYS.contains(GLFW.GLFW_KEY_RIGHT_ALT)) {
            mods |= GLFW.GLFW_MOD_ALT;
        }
        if (KEYS.contains(GLFW.GLFW_KEY_LEFT_SUPER) || KEYS.contains(GLFW.GLFW_KEY_RIGHT_SUPER)) {
            mods |= GLFW.GLFW_MOD_SUPER;
        }
        return mods;
    }

    private static void deliver(Agent.Ev ev) {
        switch (ev.kind()) {
            case 'k' -> {
                if (ev.action() == GLFW.GLFW_RELEASE) {
                    KEYS.remove(ev.code());
                } else {
                    KEYS.add(ev.code());
                }
                if (keyFn != null) {
                    keyFn.invoke(window, ev.code(), 0, ev.action(), mods());
                }
            }
            case 'c' -> {
                if (charModsFn != null) {
                    charModsFn.invoke(window, ev.code(), mods());
                } else if (charFn != null) {
                    charFn.invoke(window, ev.code());
                }
            }
            case 'b' -> {
                if (ev.action() == GLFW.GLFW_RELEASE) {
                    BUTTONS.remove(ev.code());
                } else {
                    BUTTONS.add(ev.code());
                }
                if (buttonFn != null) {
                    buttonFn.invoke(window, ev.code(), ev.action(), mods());
                }
            }
            case 'm' -> {
                // shots.py counts in framebuffer pixels, as in its screenshots; GLFW reports the
                // cursor in window coordinates (points on a Retina screen).
                int[] fw = new int[1];
                int[] fh = new int[1];
                int[] ww = new int[1];
                int[] wh = new int[1];
                GLFW.glfwGetFramebufferSize(window, fw, fh);
                GLFW.glfwGetWindowSize(window, ww, wh);
                if (cursorFn != null && fw[0] > 0 && fh[0] > 0) {
                    cursorFn.invoke(window, ev.x() * ww[0] / fw[0], ev.y() * wh[0] / fh[0]);
                }
            }
            case 's' -> {
                if (scrollFn != null) {
                    scrollFn.invoke(window, ev.x(), ev.y());
                }
            }
            default -> throw new IllegalArgumentException("unknown event " + ev.kind());
        }
    }

    // ------------------------------------------------------------------------------- output

    private static void writePng(ByteBuffer pixels, int width, int height, Path path) throws Exception {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        int[] out = ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
        for (int y = 0; y < height; y++) {
            int src = (height - 1 - y) * width * 4;  // GL rows run bottom up
            int dst = y * width;
            for (int x = 0; x < width; x++, src += 4) {
                out[dst + x] = (pixels.get(src) & 0xFF) << 16 | (pixels.get(src + 1) & 0xFF) << 8 | (pixels.get(src + 2) & 0xFF);
            }
        }
        Files.createDirectories(path.toAbsolutePath().getParent());
        Path tmp = path.resolveSibling(path.getFileName() + ".part");
        if (!ImageIO.write(image, "png", tmp.toFile())) {
            throw new IllegalStateException("no PNG writer");
        }
        Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }
}
