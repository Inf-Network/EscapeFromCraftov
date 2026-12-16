package camera.record;

/** Only layer zero is the range item's body. Accessory layers must never replace a missing body. */
public final class FocusFrame {
    public static boolean main, base;
    private static int layers;

    private FocusFrame() {}

    public static void enterLayer() {
        base = main && layers++ == 0;
    }

    public static void translation(float x) {
        if (base) Samples.write('X', x);
    }

    public static void end() {
        Samples.write('E', layers);
        main = base = false;
        layers = 0;
    }
}
