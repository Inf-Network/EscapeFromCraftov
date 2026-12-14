package craftovsdl;

import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.MethodModel;
import java.lang.classfile.MethodTransform;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.ReturnInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.nio.file.Path;
import java.security.ProtectionDomain;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;

/** Refuse to start if the expected SDL call sites or the background-only app policy are missing. */
public final class Agent {
    static Path dir;
    private static native boolean prepare();
    private static final ClassDesc HOOKS = ClassDesc.of("craftovsdl.Hooks");
    private static final String MC = "net/minecraft/client/Minecraft";
    private static final String WINDOW = "com/mojang/blaze3d/platform/Window";
    private static final Set<String> SDL = Set.of("SDL_CreateWindow", "SDL_ShowWindow", "SDL_RestoreWindow",
            "SDL_SetWindowMouseGrab", "SDL_SetWindowRelativeMouseMode", "SDL_WarpMouseInWindow",
            "SDL_SetCursor", "SDL_SetTextInputArea", "SDL_StartTextInput", "SDL_StopTextInput", "SDL_ClearComposition",
            "SDL_HideCursor", "SDL_ShowCursor", "SDL_SetWindowFullscreen", "SDL_GetGlobalMouseState",
            "SDL_GetMouseState", "SDL_GetKeyboardState", "SDL_GetModState");

    public static void premain(String args, Instrumentation inst) throws Exception {
        dir = Path.of(args);
        System.load(dir.resolve("background.dylib").toString());
        if (!prepare()) throw new IllegalStateException("Could not establish prohibited activation policy");
        System.err.println("[craftov-sdl] background policy verified");
        var classes = new HashMap<String, byte[]>();
        var loader = Agent.class.getClassLoader();
        var files = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(ClassHierarchyResolver.defaultResolver()
                .orElse(ClassHierarchyResolver.ofResourceParsing(loader))));
        for (String name : Set.of(MC, WINDOW, "com/mojang/blaze3d/platform/InputConstants",
                "com/mojang/blaze3d/platform/cursor/CursorType", "com/mojang/blaze3d/platform/TextInputManager",
                "net/minecraft/client/MouseHandler", "com/mojang/blaze3d/platform/SDLEventHandler",
                "com/mojang/renderpearl/backend/opengl/GlBackend", "com/mojang/renderpearl/backend/vulkan/VulkanBackend")) {
            var changed = new HashSet<String>();
            try (var input = loader.getResourceAsStream(name + ".class")) {
                if (input == null) throw new IOException(name);
                var model = files.parse(input.readAllBytes());
                ClassTransform rewrite = (builder, element) -> {
                    if (!(element instanceof MethodModel method)) { builder.with(element); return; }
                    String key = method.methodName().stringValue();
                    CodeTransform code = (b, e) -> {
                        // SDL background mode does not install the Window menu.
                        if (e instanceof InvokeInstruction mac && mac.opcode() == Opcode.INVOKESTATIC
                                && mac.owner().asInternalName().equals("com/mojang/blaze3d/platform/MacosUtil")
                                && mac.name().equalsString("disableCloseWindowMenuItem")) return;
                        if (e instanceof InvokeInstruction call && call.opcode() == Opcode.INVOKESTATIC
                                && call.owner().asInternalName().startsWith("org/lwjgl/sdl/")
                                && SDL.contains(call.name().stringValue())) {
                            changed.add(call.name().stringValue());
                            b.invokestatic(HOOKS, call.name().stringValue(), call.typeSymbol());
                        } else {
                            if (e instanceof ReturnInstruction && name.equals(MC) && key.equals("runTick")) {
                                b.invokestatic(HOOKS, "pump", MethodTypeDesc.ofDescriptor("()V"));
                                changed.add(key);
                            } else if (e instanceof ReturnInstruction && name.equals(WINDOW)
                                    && (key.equals("isFocused") || key.equals("isIconified"))) {
                                b.pop().loadConstant(key.equals("isFocused") ? 1 : 0);
                                changed.add(key);
                            }
                            b.with(e);
                        }
                    };
                    builder.transformMethod(method, MethodTransform.transformingCode(code));
                };
                classes.put(name, files.transformClass(model, rewrite));
            }
            if (name.endsWith("Backend") && !changed.contains("SDL_CreateWindow")
                    || name.equals(MC) && !changed.contains("runTick")
                    || name.endsWith("InputConstants") && !changed.containsAll(Set.of("SDL_WarpMouseInWindow", "SDL_SetWindowRelativeMouseMode"))
                    || name.endsWith("CursorType") && !changed.contains("SDL_SetCursor")
                    || name.endsWith("TextInputManager") && !changed.contains("SDL_StartTextInput")
                    || name.equals(WINDOW) && !changed.containsAll(Set.of("isFocused", "SDL_SetWindowMouseGrab"))) {
                throw new IllegalStateException("Unsupported SDL call sites in " + name + ": " + changed);
            }
        }
        inst.addTransformer(new ClassFileTransformer() {
            @Override public byte[] transform(ClassLoader loader, String name, Class<?> type,
                                               ProtectionDomain domain, byte[] bytes) {
                return classes.get(name);
            }
        });
    }
}
