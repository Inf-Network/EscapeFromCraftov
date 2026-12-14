package net.infnetwork.snowball.craftov.paperbridge;

import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import net.infnetwork.snowball.craftov.core.network.PublicCounts;
import org.bukkit.OfflinePlayer;
import org.bukkit.plugin.java.JavaPlugin;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;

/** A Paper lobby can render live Minestom totals without accessing its database or holding a game connection. */
public final class CraftovPaperBridge extends JavaPlugin {
    private final CountsExpansion expansion = new CountsExpansion();
    private boolean registered;

    @Override public void onEnable() {
        String configured = System.getenv("CRAFTOV_PUBLIC_DIR");
        if (configured == null || configured.isBlank() || !Path.of(configured).isAbsolute()) {
            getLogger().warning("请将 CRAFTOV_PUBLIC_DIR 设置为共享目录的绝对路径。");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        Path directory = Path.of(configured);
        registered = expansion.register();
        if (!registered) {
            getLogger().warning("无法注册 craftov 占位符，请检查是否有重名扩展。");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        // Only read off-thread. Delayed polls naturally age out when the caller checks the timestamp.
        getServer().getScheduler().runTaskTimerAsynchronously(this, () -> expansion.refresh(directory), 1, 20);
    }

    @Override public void onDisable() {
        if (registered) expansion.unregister();
        registered = false;
    }

    private final class CountsExpansion extends PlaceholderExpansion {
        private volatile PublicCounts latest = PublicCounts.OFFLINE;
        private boolean reading;
        private boolean warned;

        @Override public String getIdentifier() { return "craftov"; }
        @Override public String getAuthor() { return "Inf-Network"; }
        @Override public String getVersion() { return "1.0.0"; }
        @Override public boolean persist() { return true; }

        @Override public @Nullable String onRequest(@Nullable OfflinePlayer player, String params) {
            return latest.value(params, System.currentTimeMillis());
        }

        void refresh(Path directory) {
            synchronized (this) {
                if (reading) return;
                reading = true;
            }
            try {
                latest = PublicCounts.load(directory);
                warned = false;
            } catch (NoSuchFileException absent) {
                latest = PublicCounts.OFFLINE;
            } catch (IOException | SecurityException unavailable) {
                latest = PublicCounts.OFFLINE;
                if (!warned) getLogger().warning("无法读取公开人数文件，请检查文件与共享组权限。" + unavailable.getMessage());
                warned = true;
            } finally {
                synchronized (this) { reading = false; }
            }
        }
    }
}
