package net.infnetwork.snowball.craftov.minestom.pack;

import net.kyori.adventure.key.Key;
import net.kyori.adventure.resource.ResourcePackInfo;
import net.kyori.adventure.resource.ResourcePackRequest;
import net.kyori.adventure.resource.ResourcePackStatus;
import net.kyori.adventure.text.Component;
import net.minestom.server.entity.Player;
import org.jspecify.annotations.Nullable;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Offers the exported Craftov pack and uses its rounded HUD font once the client has loaded it. */
public final class PackService {
    private static final System.Logger LOG = System.getLogger(PackService.class.getName());
    private static final Key TEXT = Key.key("craftov:text");

    // A late reply belongs to the old connection, even when the same account has already rejoined.
    private static final class Session {
        private volatile @Nullable ResourcePackStatus status;
    }

    private final Map<Player, Session> sessions = new ConcurrentHashMap<>();
    private final @Nullable ResourcePackRequest request;
    private final boolean rewardPanels;
    private final String fingerprint;

    // A pre-compact reward declaration could still match an old ZIP after a server upgrade.
    public PackService() {
        this(setting("url"), setting("sha1"), setting("required"), setting("compact_v1_sha1"));
    }

    private static String setting(String name) {
        return System.getProperty("craftov.pack." + name,
                System.getenv().getOrDefault("CRAFTOV_PACK_" + name.toUpperCase(Locale.ROOT), "")).strip();
    }

    PackService(String url, String sha1, String required) {
        this(url, sha1, required, false);
    }

    PackService(String url, String sha1, String required, String compactSha1) {
        // A load acknowledgement cannot identify the glyphs in an external ZIP. Pin the
        // operator's compatibility declaration to one export, so replacing it resets to text.
        this(url, sha1, required, !sha1.isEmpty() && sha1.equalsIgnoreCase(compactSha1));
    }

    PackService(String url, String sha1, String required, boolean rewardPanels) {
        this.rewardPanels = rewardPanels;
        fingerprint = sha1;
        if (!required.isEmpty() && !required.equalsIgnoreCase("true") && !required.equalsIgnoreCase("false")) {
            throw new IllegalArgumentException("craftov.pack.required must be true or false");
        }
        boolean forced = Boolean.parseBoolean(required);
        if (url.isEmpty() && sha1.isEmpty() && !forced) {
            request = null;
            return;
        }
        URI uri = URI.create(url);
        if (!("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                || uri.getHost() == null || uri.getUserInfo() != null || uri.getFragment() != null
                || uri.getPort() == 0 || uri.getPort() > 65535) {
            throw new IllegalArgumentException("craftov.pack.url must be a direct HTTP(S) URL for clients");
        }
        if (!sha1.matches("[0-9a-fA-F]{40}")) {
            throw new IllegalArgumentException("craftov.pack.sha1 must be the 40-digit hex SHA-1 of the exported ZIP");
        }
        String hash = sha1.toLowerCase(Locale.ROOT);
        UUID id = UUID.nameUUIDFromBytes(("craftov:" + hash).getBytes(StandardCharsets.US_ASCII));
        request = ResourcePackRequest.resourcePackRequest()
                .packs(ResourcePackInfo.resourcePackInfo(id, uri, hash))
                .replace(false).required(forced)
                .prompt(Component.text("加载 Craftov 的模型、贴图、声音和界面字体"))
                .build();
    }

    public boolean loaded(Player player, String hash) { return fingerprint.equalsIgnoreCase(hash) && loaded(player); }

    public boolean enabled() {
        return request != null;
    }

    /** Call on first spawn so Minestom doesn't wait for an optional pack during configuration. */
    public void join(Player player) {
        if (request == null) return;
        Session session = new Session();
        if (sessions.putIfAbsent(player, session) != null) return;
        // Minestom routes each reply by player and pack ID and removes the callback at terminal status.
        player.sendResourcePacks(request.callback((id, status, audience) -> {
            if (sessions.get(player) != session) return;
            session.status = status;
            if (!status.intermediate()) {
                LOG.log(System.Logger.Level.INFO, "Craftov pack player={0} status={1}", player.getUsername(), status);
            }
        }));
    }

    public void quit(Player player) {
        sessions.remove(player);
    }

    /** Empty until the first reply, or when the player has no current request. */
    public Optional<ResourcePackStatus> status(Player player) {
        Session session = sessions.get(player);
        return session == null ? Optional.empty() : Optional.ofNullable(session.status);
    }

    public boolean loaded(Player player) {
        return status(player).orElse(null) == ResourcePackStatus.SUCCESSFULLY_LOADED;
    }

    public boolean rewardPanels(Player player) {
        return rewardPanels && loaded(player);
    }

    /** Pass an ordinary HUD line on every refresh. Existing colours and child styles are preserved. */
    public Component hud(Player player, Component line) {
        return loaded(player) ? line.font(TEXT) : line;
    }
}
