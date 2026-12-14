package craftovshots;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Reader;
import java.io.Writer;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.MethodModel;
import java.lang.classfile.MethodTransform;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.ReturnInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

/**
 * Drives the vanilla client from inside its own JVM, for screenshots on macOS (tools/shots/shots.py).
 *
 * <p>On Linux shots.py gives the client a virtual X display of its own and types into it with
 * xdotool. macOS has no such display: synthetic events would go through the window server, need the
 * Accessibility and Screen Recording permissions, and only reach the key window, so they would take
 * the keyboard, the pointer and the focus away from whoever is using the Mac. Instead this agent
 * patches LWJGL's GLFW class as it loads and stands in for the operating system at the GLFW layer:
 *
 * <ul>
 *   <li>The client is an accessory app: no Dock icon, not in the app switcher, and never activated,
 *       not even when it starts (a bare JVM that GLFW makes a regular app comes to the front).</li>
 *   <li>It remembers the callbacks the client registers (keys, characters, mouse buttons, cursor,
 *       scroll) and calls them itself, on the render thread right after {@code glfwPollEvents},
 *       which is where GLFW would call them. {@code glfwGetKey} answers for the keys it holds down,
 *       so key combinations the client checks by polling (F3 + D) work too.</li>
 *   <li>The window is created unfocused and never asks for focus. The client is told it has focus
 *       (so it captures the mouse in game, which holding the attack button needs), while the real
 *       focus events are dropped and the calls that would capture, hide or warp the real pointer
 *       ({@code glfwSetInputMode(GLFW_CURSOR)}, {@code glfwSetCursorPos}) do nothing.</li>
 *   <li>Screenshots are read back from the finished frame right before {@code glfwSwapBuffers}, so
 *       they show the client's own pixels whatever covers its window.</li>
 * </ul>
 *
 * <p>shots.py talks to it over a loopback socket, one command a line, each answered with {@code ok}
 * or {@code err <reason>} once it has taken effect: {@code ping}, {@code ev <event> ...} (one batch,
 * delivered within the same frame), {@code shot <0|1> <path>} (1: wait until the PNG is written)
 * and {@code flush} (wait for every PNG). Hooks holds the half that touches LWJGL; this class must
 * not, because it runs before LWJGL is loaded and transforms it.
 */
public final class Agent {
    /** An input event in framebuffer pixels: k key, c character, b mouse button, m cursor, s scroll. */
    record Ev(char kind, int code, int action, double x, double y) {}

    record Batch(List<Ev> events, CompletableFuture<Void> done) {}

    record Shot(Path path, CompletableFuture<Void> captured, CompletableFuture<Void> written) {}

    static final ConcurrentLinkedQueue<Batch> BATCHES = new ConcurrentLinkedQueue<>();
    static final ConcurrentLinkedQueue<Shot> SHOTS = new ConcurrentLinkedQueue<>();
    static final ExecutorService ENCODER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "craftov-shots-png");
        t.setDaemon(true);
        return t;
    });

    /** The framebuffer size shots.py asked for; the window is resized until it has it. */
    static int targetWidth;
    static int targetHeight;
    /** Set by Hooks on the render thread: what ping reports. */
    static volatile String status = "starting";

    private static String token;

    private Agent() {
    }

    public static void premain(String arg, Instrumentation inst) throws IOException {
        Properties config = new Properties();
        try (Reader reader = Files.newBufferedReader(Path.of(arg))) {
            config.load(reader);
        }
        token = config.getProperty("token", "");
        String[] size = config.getProperty("size", "0x0").split("x");
        targetWidth = Integer.parseInt(size[0]);
        targetHeight = Integer.parseInt(size[1]);
        inst.addTransformer(new Patcher());

        // A sandboxed local regression can reserve one loopback port instead of an ephemeral port.
        int port = Integer.parseInt(config.getProperty("listenPort", "0"));
        ServerSocket server = new ServerSocket(port, 4, InetAddress.getLoopbackAddress());
        Path portFile = Path.of(config.getProperty("portfile"));
        Path tmp = portFile.resolveSibling(portFile.getFileName() + ".tmp");
        Files.writeString(tmp, Integer.toString(server.getLocalPort()));
        Files.move(tmp, portFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        Thread accept = new Thread(() -> serve(server), "craftov-shots");
        accept.setDaemon(true);
        accept.start();
    }

    // ------------------------------------------------------------------------------------ socket

    private static void serve(ServerSocket server) {
        while (true) {
            try {
                Socket socket = server.accept();
                Thread t = new Thread(() -> session(socket), "craftov-shots-client");
                t.setDaemon(true);
                t.start();
            } catch (IOException e) {
                return;
            }
        }
    }

    private static void session(Socket socket) {
        try (socket;
             BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
             Writer out = new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8)) {
            // Anything on this machine can open a loopback port; only shots.py knows the token.
            if (!token.equals(in.readLine())) {
                return;
            }
            String line;
            while ((line = in.readLine()) != null) {
                String reply;
                try {
                    reply = handle(line);
                } catch (TimeoutException e) {
                    reply = "err the client did not get to it in time (is it frozen or still loading?)";
                } catch (Exception e) {
                    reply = "err " + e;
                }
                out.write(reply.replace('\n', ' ') + "\n");
                out.flush();
            }
        } catch (IOException ignored) {
            // shots.py went away; the next run connects again
        }
    }

    private static String handle(String line) throws Exception {
        String[] parts = line.split(" ", 2);
        switch (parts[0]) {
            case "ping":
                return "ok " + status;
            case "ev": {
                Batch batch = new Batch(parseEvents(parts.length > 1 ? parts[1] : ""), new CompletableFuture<>());
                BATCHES.add(batch);
                batch.done().get(20, TimeUnit.SECONDS);
                return "ok";
            }
            case "shot": {
                String[] args = parts[1].split(" ", 2);
                Shot shot = new Shot(Path.of(args[1]), new CompletableFuture<>(), new CompletableFuture<>());
                SHOTS.add(shot);
                shot.captured().get(20, TimeUnit.SECONDS);
                if (args[0].equals("1")) {
                    shot.written().get(30, TimeUnit.SECONDS);
                }
                return "ok";
            }
            case "frames": {
                // frames start: forget earlier swaps and time every frame from now; frames stop: stop and
                // answer "ok <count> <mean ms> <p50> <p95> <p99> <max> <frames over 33 ms> <frames over 50 ms>".
                if (parts.length > 1 && parts[1].equals("start")) {
                    synchronized (Hooks.SWAPS) {
                        Hooks.SWAPS.clear();
                    }
                    Hooks.recording = true;
                    return "ok";
                }
                Hooks.recording = false;
                long[] at;
                synchronized (Hooks.SWAPS) {
                    at = Hooks.SWAPS.stream().mapToLong(Long::longValue).toArray();
                }
                if (at.length < 2) {
                    return "ok 0 0 0 0 0 0 0 0";
                }
                double[] ms = new double[at.length - 1];
                double sum = 0;
                int over33 = 0;
                int over50 = 0;
                for (int i = 1; i < at.length; i++) {
                    ms[i - 1] = (at[i] - at[i - 1]) / 1e6;
                    sum += ms[i - 1];
                    over33 += ms[i - 1] > 33.4 ? 1 : 0;
                    over50 += ms[i - 1] > 50 ? 1 : 0;
                }
                double[] sorted = ms.clone();
                java.util.Arrays.sort(sorted);
                java.util.function.IntFunction<Double> pct = p -> sorted[Math.min(sorted.length - 1, (int) Math.floor(sorted.length * p / 100.0))];
                return String.format(java.util.Locale.ROOT, "ok %d %.2f %.2f %.2f %.2f %.2f %d %d", ms.length, sum / ms.length,
                        pct.apply(50), pct.apply(95), pct.apply(99), sorted[sorted.length - 1], over33, over50);
            }
            case "strip": {
                // strip start: grab a grey band across the middle of every frame from now; strip stop
                // <path>: stop and write them as "<w> <h> <n>\n" then per frame 8 bytes of nanoTime and w*h bytes.
                String[] args = parts[1].split(" ", 2);
                if (args[0].equals("start")) {
                    synchronized (Hooks.STRIPS) {
                        Hooks.STRIPS.clear();
                        Hooks.STRIP_TIMES.clear();
                    }
                    Hooks.stripping = true;
                    return "ok";
                }
                Hooks.stripping = false;
                Thread.sleep(50);
                synchronized (Hooks.STRIPS) {
                    try (var out = new java.io.DataOutputStream(new java.io.BufferedOutputStream(Files.newOutputStream(Path.of(args[1]))))) {
                        out.write((Hooks.stripW + " " + Hooks.stripH + " " + Hooks.STRIPS.size() + "\n").getBytes(StandardCharsets.US_ASCII));
                        for (int i = 0; i < Hooks.STRIPS.size(); i++) {
                            out.writeLong(Hooks.STRIP_TIMES.get(i));
                            out.write(Hooks.STRIPS.get(i));
                        }
                    }
                    return "ok " + Hooks.STRIPS.size();
                }
            }
            case "flush":
                ENCODER.submit(() -> { }).get(60, TimeUnit.SECONDS);
                return "ok";
            default:
                return "err unknown command " + parts[0];
        }
    }

    /** {@code k<key>:<action> c<codepoint> b<button>:<action> m<x>:<y> s<dx>:<dy>}, space separated. */
    private static List<Ev> parseEvents(String text) {
        List<Ev> events = new ArrayList<>();
        for (String token : text.trim().split("\\s+")) {
            if (token.isEmpty()) {
                continue;
            }
            char kind = token.charAt(0);
            String[] v = token.substring(1).split(":");
            events.add(switch (kind) {
                case 'k', 'b' -> new Ev(kind, Integer.parseInt(v[0]), Integer.parseInt(v[1]), 0, 0);
                case 'c' -> new Ev(kind, Integer.parseInt(v[0]), 0, 0, 0);
                case 'm', 's' -> new Ev(kind, 0, 0, Double.parseDouble(v[0]), Double.parseDouble(v[1]));
                default -> throw new IllegalArgumentException("bad event " + token);
            });
        }
        return events;
    }

    // ------------------------------------------------------------------------------------ patching

    /** Adds calls into {@link Hooks} to org.lwjgl.glfw.GLFW as it loads. */
    static final class Patcher implements ClassFileTransformer {
        private static final ClassDesc HOOKS = ClassDesc.of("craftovshots.Hooks");
        private static final ClassDesc OBJECT = ClassDesc.of("java.lang.Object");
        private static final ClassDesc STRING = ClassDesc.of("java.lang.String");
        private static final ClassDesc FOCUS_FN = ClassDesc.of("org.lwjgl.glfw.GLFWWindowFocusCallbackI");
        private static final int GLFW_CURSOR = 0x00033001;

        private static final Map<String, CodeTransform> HOOKED = Map.ofEntries(
                // Remember the client's input callbacks, to call them with made-up input.
                callback("glfwSetKeyCallback", "GLFWKeyCallback", "key"),
                callback("glfwSetCharCallback", "GLFWCharCallback", "char"),
                callback("glfwSetCharModsCallback", "GLFWCharModsCallback", "charmods"),
                callback("glfwSetMouseButtonCallback", "GLFWMouseButtonCallback", "button"),
                callback("glfwSetCursorPosCallback", "GLFWCursorPosCallback", "cursor"),
                callback("glfwSetCursorEnterCallback", "GLFWCursorEnterCallback", "enter"),
                callback("glfwSetScrollCallback", "GLFWScrollCallback", "scroll"),
                // Keep the client's focus callback for ourselves and give GLFW none: the window's
                // real focus never reaches the client.
                Map.entry("glfwSetWindowFocusCallback(JLorg/lwjgl/glfw/GLFWWindowFocusCallbackI;)Lorg/lwjgl/glfw/GLFWWindowFocusCallback;",
                        before(b -> b.lload(0).aload(2)
                                .invokestatic(HOOKS, "focusCallback", MethodTypeDesc.of(FOCUS_FN, ClassDescs.LONG, FOCUS_FN))
                                .astore(2))),
                // Keys and buttons held by the agent read as pressed.
                Map.entry("glfwGetKey(JI)I", before(b -> b.lload(0).iload(2)
                        .invokestatic(HOOKS, "keyDown", MethodTypeDesc.of(ClassDescs.BOOLEAN, ClassDescs.LONG, ClassDescs.INT))
                        .ifThen(Opcode.IFNE, t -> t.iconst_1().ireturn()))),
                Map.entry("glfwGetMouseButton(JI)I", before(b -> b.lload(0).iload(2)
                        .invokestatic(HOOKS, "buttonDown", MethodTypeDesc.of(ClassDescs.BOOLEAN, ClassDescs.LONG, ClassDescs.INT))
                        .ifThen(Opcode.IFNE, t -> t.iconst_1().ireturn()))),
                // Never capture, hide or move the real pointer: it belongs to whoever uses the Mac.
                Map.entry("glfwSetCursorPos(JDD)V", before(b -> b
                        .invokestatic(HOOKS, "ownsPointer", MethodTypeDesc.of(ClassDescs.BOOLEAN))
                        .ifThen(Opcode.IFNE, CodeBuilder::return_))),
                Map.entry("glfwSetInputMode(JII)V", before(b -> b.iload(2).loadConstant(GLFW_CURSOR)
                        .ifThen(Opcode.IF_ICMPEQ, CodeBuilder::return_))),
                // Deliver queued input where GLFW delivers real input.
                Map.entry("glfwPollEvents()V", beforeReturn(Patcher::pump)),
                Map.entry("glfwWaitEvents()V", beforeReturn(Patcher::pump)),
                Map.entry("glfwWaitEventsTimeout(D)V", beforeReturn(Patcher::pump)),
                // The frame is finished and not shown yet: the moment for a screenshot.
                Map.entry("glfwSwapBuffers(J)V", before(b -> b.lload(0)
                        .invokestatic(HOOKS, "beforeSwap", MethodTypeDesc.of(ClassDescs.VOID, ClassDescs.LONG)))),
                // An app that is never activated, and a window without focus.
                Map.entry("glfwInit()Z", around(b -> b.invokestatic(HOOKS, "beforeInit", MethodTypeDesc.of(ClassDescs.VOID)),
                        b -> b.invokestatic(HOOKS, "afterInit", MethodTypeDesc.of(ClassDescs.VOID)))),
                Map.entry("glfwCreateWindow(IILjava/lang/CharSequence;JJ)J", before(Patcher::beforeCreate)),
                Map.entry("glfwCreateWindow(IILjava/nio/ByteBuffer;JJ)J", before(Patcher::beforeCreate)));

        private static Map.Entry<String, CodeTransform> callback(String method, String type, String kind) {
            String desc = "(JLorg/lwjgl/glfw/" + type + "I;)Lorg/lwjgl/glfw/" + type + ";";
            return Map.entry(method + desc, before(b -> b.lload(0).aload(2).loadConstant(kind)
                    .invokestatic(HOOKS, "callback", MethodTypeDesc.of(ClassDescs.VOID, ClassDescs.LONG, OBJECT, STRING))));
        }

        private static void pump(CodeBuilder b) {
            b.invokestatic(HOOKS, "pump", MethodTypeDesc.of(ClassDescs.VOID));
        }

        private static void beforeCreate(CodeBuilder b) {
            b.invokestatic(HOOKS, "beforeCreateWindow", MethodTypeDesc.of(ClassDescs.VOID));
        }

        private static CodeTransform before(Consumer<CodeBuilder> code) {
            return new CodeTransform() {
                @Override
                public void accept(CodeBuilder builder, CodeElement element) {
                    builder.with(element);
                }

                @Override
                public void atStart(CodeBuilder builder) {
                    code.accept(builder);
                }
            };
        }

        private static CodeTransform around(Consumer<CodeBuilder> first, Consumer<CodeBuilder> last) {
            return new CodeTransform() {
                @Override
                public void accept(CodeBuilder builder, CodeElement element) {
                    if (element instanceof ReturnInstruction) {
                        last.accept(builder);
                    }
                    builder.with(element);
                }

                @Override
                public void atStart(CodeBuilder builder) {
                    first.accept(builder);
                }
            };
        }

        private static CodeTransform beforeReturn(Consumer<CodeBuilder> code) {
            return (builder, element) -> {
                if (element instanceof ReturnInstruction) {
                    code.accept(builder);
                }
                builder.with(element);
            };
        }

        @Override
        public byte[] transform(ClassLoader loader, String name, Class<?> redefined, ProtectionDomain domain, byte[] bytes) {
            if (!"org/lwjgl/glfw/GLFW".equals(name)) {
                return null;
            }
            try {
                // Stack maps need the class hierarchy; read it from class files rather than load
                // classes in the middle of loading GLFW.
                ClassFile files = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(
                        ClassHierarchyResolver.defaultResolver().orElse(ClassHierarchyResolver.ofResourceParsing(loader))));
                List<String> patched = new ArrayList<>();
                ClassTransform hook = (builder, element) -> {
                    if (element instanceof MethodModel method && HOOKED.containsKey(key(method))) {
                        patched.add(method.methodName().stringValue());
                        builder.transformMethod(method, MethodTransform.transformingCode(HOOKED.get(key(method))));
                    } else {
                        builder.with(element);
                    }
                };
                byte[] out = files.transformClass(files.parse(bytes), hook);
                if (patched.size() != HOOKED.size()) {
                    System.err.println("[craftov-shots] patched " + patched.size() + " of " + HOOKED.size() + " GLFW methods: " + patched);
                }
                return out;
            } catch (Throwable t) {
                System.err.println("[craftov-shots] could not patch GLFW, the client gets no input from shots.py");
                t.printStackTrace();
                return null;
            }
        }

        private static String key(MethodModel method) {
            return method.methodName().stringValue() + method.methodType().stringValue();
        }
    }

    /** Primitive class descriptors (java.lang.constant.ConstantDescs, under shorter names). */
    static final class ClassDescs {
        static final ClassDesc VOID = java.lang.constant.ConstantDescs.CD_void;
        static final ClassDesc BOOLEAN = java.lang.constant.ConstantDescs.CD_boolean;
        static final ClassDesc INT = java.lang.constant.ConstantDescs.CD_int;
        static final ClassDesc LONG = java.lang.constant.ConstantDescs.CD_long;

        private ClassDescs() {
        }
    }
}
