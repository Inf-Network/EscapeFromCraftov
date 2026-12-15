import java.nio.file.Files;
import java.nio.file.Path;
import net.infnetwork.snowball.craftov.minestom.Server;
import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.Player;
import net.minestom.server.timer.TaskSchedule;

/** Private, single-viewer camera steps on an otherwise empty local lobby. */
public final class CameraHost implements Runnable {
    private final String username;
    private final int cycles;
    private Player viewer;
    private Pos origin;
    private float base;
    private int step, elapsed, stable;
    private boolean done;

    private CameraHost(String username, int cycles) {
        this.username = username;
        this.cycles = cycles;
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 2 || !args[0].matches("Cam[0-9a-f]{8}") || !args[1].matches("[1-9]|1[0-2]")
                || !"local".equals(System.getenv("CRAFTOV_AUTH")) || !"27191".equals(System.getenv("CRAFTOV_PORT"))
                || !Path.of("").toRealPath().getFileName().toString().startsWith("camera-")) {
            throw new IllegalArgumentException("Use the camera fixture");
        }
        Server.main(new String[0]);
        MinecraftServer.getSchedulerManager().buildTask(new CameraHost(args[0], Integer.parseInt(args[1])))
                .repeat(TaskSchedule.tick(1)).schedule();
    }

    @Override public void run() {
        if (done || viewer == null && !Files.exists(Path.of("ready"))) return;
        var players = MinecraftServer.getConnectionManager().getOnlinePlayers();
        if (players.size() != 1 || !players.iterator().next().getUsername().equals(username)) {
            fail("unexpected lobby");
            return;
        }
        var player = players.iterator().next();
        if (viewer == null) {
            viewer = player;
            origin = viewer.getPosition();
            base = viewer.getFieldViewModifier();
            System.out.println("CAMERA base " + base);
        }
        // Let the initial lobby placement settle before requiring a stationary viewer.
        if (viewer != player || player.getInstance() == null) {
            fail("viewer changed");
            return;
        }
        Pos position = player.getPosition();
        if (stable < 40) {
            stable = position.equals(origin) ? stable + 1 : 0;
            origin = position;
            return;
        }
        if (!origin.equals(position)) {
            fail("viewer moved by " + origin.distance(position) + " blocks, yaw delta "
                    + (origin.yaw() - position.yaw()) + ", pitch delta " + (origin.pitch() - position.pitch()));
            return;
        }
        if (++elapsed < 30) return;
        elapsed = 0;
        if (step == cycles * 2) {
            done = true;
            System.out.println("CAMERA done " + step);
            return;
        }
        float value = step % 2 == 0 ? base * 2 : base;
        viewer.setFieldViewModifier(value);
        System.out.println("CAMERA step " + (++step) + " " + value);
    }

    private void fail(String reason) {
        done = true;
        if (viewer != null && viewer.isOnline()) viewer.setFieldViewModifier(base);
        System.out.println("CAMERA failed " + reason);
    }
}
