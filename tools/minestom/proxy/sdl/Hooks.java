package craftovsdl;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonInfo;
import org.lwjgl.sdl.SDLProperties;
import org.lwjgl.sdl.SDLVideo;

/** No OS input is generated. Synthetic events terminate at the vanilla client's own handlers. */
public final class Hooks {
    private static final ByteBuffer keys = ByteBuffer.allocateDirect(512);
    private static final Path request = Agent.dir.resolve("request");
    private static final Path reply = Agent.dir.resolve("reply");
    private static native boolean checkWindow(long address);
    private static volatile boolean capturing;
    private static double x, y;
    private static int buttons;

    public static long SDL_CreateWindow(CharSequence title, int width, int height, long flags) {
        flags &= ~(SDLVideo.SDL_WINDOW_FULLSCREEN | SDLVideo.SDL_WINDOW_MOUSE_GRABBED
                | SDLVideo.SDL_WINDOW_KEYBOARD_GRABBED | SDLVideo.SDL_WINDOW_HIGH_PIXEL_DENSITY);
        flags |= SDLVideo.SDL_WINDOW_HIDDEN | SDLVideo.SDL_WINDOW_NOT_FOCUSABLE;
        long w = SDLVideo.SDL_CreateWindow(title, width, height, flags);
        if (w == 0) return 0;
        long cocoa = SDLProperties.SDL_GetPointerProperty(SDLVideo.SDL_GetWindowProperties(w),
                SDLVideo.SDL_PROP_WINDOW_COCOA_WINDOW_POINTER, 0);
        if (!checkWindow(cocoa)) throw new IllegalStateException("SDL window is not private");
        System.err.println("[craftov-sdl] hidden, non-key window verified " + width + "x" + height);
        return w;
    }

    public static boolean SDL_ShowWindow(long w) { return true; }
    public static boolean SDL_RestoreWindow(long w) { return true; }
    public static boolean SDL_SetWindowFullscreen(long w, boolean value) { return !value; }
    public static boolean SDL_SetWindowMouseGrab(long w, boolean value) { return true; }
    public static boolean SDL_SetWindowRelativeMouseMode(long w, boolean value) { return true; }
    public static void SDL_WarpMouseInWindow(long w, float px, float py) { x = px; y = py; }
    public static boolean SDL_SetCursor(long cursor) { return true; }
    public static boolean SDL_StartTextInput(long w) { return true; }
    public static boolean SDL_StopTextInput(long w) { return true; }
    public static boolean SDL_ClearComposition(long w) { return true; }
    public static boolean SDL_SetTextInputArea(long w, org.lwjgl.sdl.SDL_Rect.Buffer area, int offset) { return true; }
    public static boolean SDL_ShowCursor() { return true; }
    public static boolean SDL_HideCursor() { return true; }
    public static int SDL_GetGlobalMouseState(FloatBuffer px, FloatBuffer py) { return SDL_GetMouseState(px, py); }
    public static int SDL_GetMouseState(FloatBuffer px, FloatBuffer py) {
        if (px != null) px.put(px.position(), (float) x);
        if (py != null) py.put(py.position(), (float) y);
        return buttons;
    }
    public static ByteBuffer SDL_GetKeyboardState() { return keys; }
    public static short SDL_GetModState() {
        return (short) ((keys.get(225) | keys.get(229)) | (keys.get(224) | keys.get(228)) << 6
                | (keys.get(226) | keys.get(230)) << 8 | (keys.get(227) | keys.get(231)) << 10);
    }

    private static void answer(String result) {
        try {
            var tmp = Agent.dir.resolve("reply.tmp");
            Files.writeString(tmp, result);
            Files.move(tmp, reply, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) { e.printStackTrace(); }
    }

    public static void pump() {
        if (capturing || !Files.exists(request)) return;
        try {
            String line = Files.readString(request);
            Files.delete(request);
            Minecraft mc = Minecraft.getInstance();
            var target = mc.gameRenderer.mainRenderTarget();
            String[] args = line.split(" ", 2);
            switch (args[0]) {
                case "ping" -> { answer("ok ready " + target.width + "x" + target.height); return; }
                case "terrain" -> {
                    if (mc.player == null || mc.level == null) {
                        answer("ok no-world");
                        return;
                    }
                    // The isolated default Limbo fixture is one stone platform at y=63.
                    var feet = mc.player.blockPosition();
                    var floor = new net.minecraft.core.BlockPos(0, 63, 0);
                    boolean loaded = mc.level.hasChunkAt(floor);
                    boolean stone = loaded && mc.level.getBlockState(floor).is(net.minecraft.world.level.block.Blocks.STONE);
                    answer("ok " + feet.getX() + " " + feet.getY() + " " + feet.getZ()
                            + " " + loaded + " " + stone + " " + mc.player.onGround() + " " + mc.level.getGameTime());
                    return;
                }
                case "screen" -> {
                    var screen = mc.gui.screen();
                    answer("ok " + (screen == null ? "none" : screen.getClass().getName() + " " + screen.getTitle().getString()));
                    return;
                }
                case "cmd" -> {
                    if (mc.getConnection() == null || mc.player == null) throw new IllegalStateException("not joined");
                    mc.getConnection().sendCommand(args[1]);
                }
                case "clear" -> mc.gui.hud.getChat().clearMessages(false);
                case "ev" -> { for (String ev : args[1].split(" ")) event(mc, ev); }
                case "shot" -> {
                    capturing = true;
                    Screenshot.takeScreenshot(target, image -> {
                        try (image) {
                            image.writeToFile(Agent.dir.resolve("frame.png"));
                            answer("ok");
                        } catch (Throwable t) { answer("err " + t); }
                        finally { capturing = false; }
                    });
                    return;
                }
                case "flush" -> { }
                default -> throw new IllegalArgumentException("unsupported command " + args[0]);
            }
            answer("ok");
        } catch (Throwable t) {
            capturing = false;
            t.printStackTrace();
            answer("err " + t);
        }
    }

    private static void event(Minecraft mc, String ev) throws Exception {
        var w = mc.getWindow();
        var values = ev.substring(1).split(":");
        switch (ev.charAt(0)) {
            case 'k' -> {
                int code = Integer.parseInt(values[0]), pressed = Integer.parseInt(values[1]);
                int scan = scanCode(code);
                keys.put(scan, (byte) pressed);
                int symbol = code >= 65 && code <= 90 ? code + 32 : code < 128 ? code : switch (code) {
                    case 256 -> 27; case 257 -> 13; case 258 -> 9; case 259 -> 8; case 261 -> 127;
                    default -> (1 << 30) | scan;
                };
                var ctor = KeyEvent.class.getConstructors()[0];
                var key = (KeyEvent) (ctor.getParameterCount() == 3 ? ctor.newInstance(scan, symbol, (int) SDL_GetModState())
                        : ctor.newInstance(scan, symbol, (int) SDL_GetModState(), false));
                mc.keyboardHandler.keyPress(w.handle(), pressed, key);
            }
            case 'c' -> mc.keyboardHandler.charTyped(w.handle(), new CharacterEvent(Integer.parseInt(values[0])));
            case 'm' -> {
                double prevX = x, prevY = y;
                x = Double.parseDouble(values[0]) * w.getScreenWidth() / w.getWidth();
                y = Double.parseDouble(values[1]) * w.getScreenHeight() / w.getHeight();
                mc.mouseHandler.onMove(w.handle(), x, y, x - prevX, y - prevY);
            }
            case 'b' -> {
                int button = switch (Integer.parseInt(values[0])) { case 0 -> 1; case 1 -> 3; case 2 -> 2; default -> Integer.parseInt(values[0]) + 1; };
                int pressed = Integer.parseInt(values[1]);
                if (pressed != 0) buttons |= 1 << (button - 1); else buttons &= ~(1 << (button - 1));
                mc.mouseHandler.onButton(w.handle(), new MouseButtonInfo(button, SDL_GetModState()), pressed);
            }
            case 's' -> mc.mouseHandler.onScroll(w.handle(), Double.parseDouble(values[0]), Double.parseDouble(values[1]));
            default -> throw new IllegalArgumentException(ev);
        }
    }

    private static int scanCode(int key) {
        if (key >= 65 && key <= 90) return key - 65 + 4;
        if (key >= 49 && key <= 57) return key - 49 + 30;
        if (key >= 290 && key <= 301) return key - 290 + 58;
        return switch (key) {
            case 48 -> 39; case 257 -> 40; case 256 -> 41; case 259 -> 42; case 258 -> 43; case 32 -> 44;
            case 45 -> 45; case 61 -> 46; case 91 -> 47; case 93 -> 48; case 92 -> 49; case 59 -> 51;
            case 39 -> 52; case 96 -> 53; case 44 -> 54; case 46 -> 55; case 47 -> 56; case 280 -> 57;
            case 260 -> 73; case 268 -> 74; case 266 -> 75; case 261 -> 76; case 269 -> 77; case 267 -> 78;
            case 262 -> 79; case 263 -> 80; case 264 -> 81; case 265 -> 82; case 335 -> 88;
            case 340 -> 225; case 341 -> 224; case 342 -> 226; case 343 -> 227;
            case 344 -> 229; case 345 -> 228; case 346 -> 230; case 347 -> 231;
            default -> throw new IllegalArgumentException("unknown key " + key);
        };
    }
}
