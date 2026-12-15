package fixture;

import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.command.PlayerAvailableCommandsEvent;

import java.util.List;

/** Test-only Velocity command filtering. It never sends plugin messages or switches the client. */
public final class InfSwitchCommands {
    @Subscribe public void onCommands(PlayerAvailableCommandsEvent event) {
        var root = event.getRootNode();
        boolean peer = root.getChild("probe") != null;
        if (!peer && root.getChild("craftov") == null) return;
        if (System.getenv("INF_HIDE_COMMANDS").equals("true")) {
            for (String name : List.of("cv", "sdz", "craftov")) root.removeChildByName(name);
        }
        System.out.println("SWITCH TREE " + (peer ? "plain" : "craftov") + " cv=" + (root.getChild("cv") != null)
                + " craftov=" + (root.getChild("craftov") != null) + " sdz=" + (root.getChild("sdz") != null));
    }
}
