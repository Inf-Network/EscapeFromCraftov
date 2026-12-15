package camera.record;

import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/** Render-thread only. Buffer the readings so sampling doesn't write to disk every frame. */
public final class Samples {
    private static final DataOutputStream OUT;
    private static int count;
    static {
        try {
            OUT = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(
                    Path.of("camera.bin"), StandardOpenOption.CREATE_NEW)));
        } catch (IOException e) { throw new UncheckedIOException(e); }
    }

    public static void write(char kind, float value) {
        if (!Thread.currentThread().getName().equals("Render thread")) throw new IllegalStateException("Unexpected thread");
        try {
            OUT.writeByte(kind);
            OUT.writeLong(System.nanoTime());
            OUT.writeFloat(value);
            if (++count % 32 == 0) OUT.flush();
        } catch (IOException e) { throw new UncheckedIOException(e); }
    }
}
