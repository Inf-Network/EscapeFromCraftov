import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeTransform;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.security.ProtectionDomain;
import java.util.concurrent.ConcurrentLinkedQueue;

/** Test JVM only. Observe the common lookup before the cache hit check, including warm chunks. */
public final class Requests implements ClassFileTransformer {
    static volatile Object lobby, holding;
    static volatile boolean installed;
    static final ConcurrentLinkedQueue<String> lookups = new ConcurrentLinkedQueue<>();

    public static void premain(String args, Instrumentation instrumentation) {
        instrumentation.addTransformer(new Requests());
    }

    public static void record(Object instance, int x, int z) {
        if (instance == lobby || instance == holding) lookups.add(x + "," + z);
    }

    @Override public byte[] transform(ClassLoader loader, String name, Class<?> type, ProtectionDomain domain, byte[] bytes) {
        if (!"net/minestom/server/instance/InstanceContainer".equals(name)) return null;
        var file = ClassFile.of();
        var model = file.parse(bytes);
        var descriptor = "(IILjava/util/function/Supplier;)Ljava/util/concurrent/CompletableFuture;";
        var lookup = model.methods().stream().filter(method -> method.methodName().equalsString("loadOrRetrieve")
                && method.methodType().equalsString(descriptor)).findFirst().orElseThrow();
        var observed = file.transformClass(model, ClassTransform.transformingMethodBodies(m -> m == lookup,
                new CodeTransform() {
                    @Override public void atStart(CodeBuilder code) {
                        code.aload(0).iload(1).iload(2).invokestatic(ClassDesc.of("Requests"), "record",
                                MethodTypeDesc.ofDescriptor("(Ljava/lang/Object;II)V"));
                    }
                    @Override public void accept(CodeBuilder code, CodeElement element) { code.with(element); }
                }));
        installed = true;
        return observed;
    }
}
