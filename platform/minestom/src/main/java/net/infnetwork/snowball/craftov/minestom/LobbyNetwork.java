package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.core.network.IdentityWire.Channel;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.minestom.server.Auth;
import net.minestom.server.entity.Player;
import net.minestom.server.sound.SoundEvent;
import org.jspecify.annotations.Nullable;

import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;

/** Keep proxy messages in the lobby. A seat never subscribes to any cross-server channel. */
final class LobbyNetwork {
    static final String DOWN = "trchat:server", UP = "trchat:proxy";
    private static final class Connection {
        final MetaState meta = new MetaState();
        long requested = -1;
        boolean announced;
        boolean waitingToAnnounce;
        @Nullable Channel selected;
    }
    private final Map<Player, Connection> entries = new IdentityHashMap<>();
    private final ChannelCodec codec = new ChannelCodec();
    private final NetworkIdentity identity;
    private final Predicate<Player> lobby;
    private final Collection<Player> online;
    private final boolean enabled;
    private final boolean meta;
    private final int port;
    private boolean muted;

    LobbyNetwork(Settings settings, NetworkIdentity identity, Predicate<Player> lobby, Collection<Player> online,
                 Map<String, String> environment) {
        this.identity = identity;
        this.lobby = lobby;
        this.online = online;
        port = settings.port();
        boolean connected = settings.auth() instanceof Auth.Velocity && environment.get("CRAFTOV_BRIDGE_FILE") != null;
        enabled = connected && Boolean.parseBoolean(environment.get("CRAFTOV_NETWORK_CHAT"));
        meta = connected && Boolean.parseBoolean(environment.get("CRAFTOV_META"));
    }

    String name(Player player) {
        Connection state = entries.get(player);
        return state == null ? player.getUsername() : state.meta.name(player.getUsername());
    }

    void join(Player player) {
        var connection = new Connection();
        entries.put(player, connection);
        // A reconnect goes through the lobby instance before resuming its existing seat.
        // It must never become a fresh lobby arrival, even after the player extracts.
        connection.waitingToAnnounce = lobby.test(player);
        if (!meta) notifyPresence(player, true);
    }

    void refresh(Player player, long now) {
        Connection state = entries.get(player);
        if (state == null || !identity.trusted(player)) return;
        if (meta) {
            state.requested = now;
            player.sendPluginMessage(MetaState.CHANNEL, state.meta.hello(now));
        }
    }

    Component label(Player player) {
        return Component.text(identity.prefix(player) + name(player));
    }

    void leaveLobby(Player player) {
        Connection state = entries.get(player);
        if (state != null) {
            state.selected = null;
            state.waitingToAnnounce = false;
        }
    }

    void quit(Player player, boolean fromLobby) {
        // Use the lobby roster, since the player has already detached from their instance.
        if (fromLobby) notifyPresence(player, false);
        entries.remove(player);
    }

    private void notifyPresence(Player player, boolean joined) {
        Connection connection = entries.get(player);
        if (connection == null || (joined ? !connection.waitingToAnnounce || !lobby.test(player) : !connection.announced)) return;
        connection.waitingToAnnounce = false;
        connection.announced = joined;
        var line = Component.text("[", NamedTextColor.GRAY)
                .append(Component.text(joined ? "+" : "-", joined ? NamedTextColor.GREEN : NamedTextColor.RED))
                .append(Component.text("] " + identity.prefix(player) + name(player), NamedTextColor.GRAY));
        for (Player viewer : online) {
            if (!viewer.isOnline() || !lobby.test(viewer)) continue;
            viewer.sendMessage(line);
            if (joined) viewer.playSound(Sound.sound(SoundEvent.ENTITY_PLAYER_LEVELUP, Sound.Source.PLAYER, .8f, 1.2f));
        }
    }

    void tick(long now) {
        if (!meta || now % 20 != 0) return;
        entries.forEach((player, connection) -> {
            if (connection.waitingToAnnounce && connection.requested >= 0 && now - connection.requested > 60) {
                notifyPresence(player, true);
            }
        });
    }

    void packet(Player carrier, String channel, byte[] bytes, long now) {
        Connection connection = entries.get(carrier);
        if (connection == null || !carrier.isOnline() || !identity.trusted(carrier)) return;
        if (meta && channel.equals(MetaState.CHANNEL)) {
            if (bytes.length == 1 && bytes[0] == (byte) 130) {
                refresh(carrier, now);
            } else if (connection.meta.accept(bytes, now)) {
                notifyPresence(carrier, true);
            }
        } else if (enabled && channel.equals(DOWN)) {
            var fields = codec.accept(bytes, System.nanoTime());
            if (fields != null) incoming(fields);
        }
    }

    private void incoming(List<String> data) {
        if (data.isEmpty()) return;
        if (data.getFirst().equals("ForwardMessage")) data = data.subList(1, data.size());
        if (data.isEmpty()) return;
        if (data.getFirst().equals("GlobalMute") && data.size() == 2) {
            if (data.get(1).equals("on")) muted = true;
            else if (data.get(1).equals("off")) muted = false;
            return;
        }
        if (!data.getFirst().equals("BroadcastRaw") || data.size() < 6) return;
        if (!data.get(5).isEmpty() && !List.of(data.get(5).split(";")).contains(Integer.toString(port))) return;
        try { UUID.fromString(data.get(1)); } catch (IllegalArgumentException invalid) { return; }
        Channel channel = null;
        for (Channel known : Channel.values()) if (known.permission.equals(data.get(3))) channel = known;
        if (channel == null) return;
        var message = ChannelCodec.render(data.get(2), data.size() >= 7 ? data.get(6) : "");
        for (Player receiver : online) {
            if (receiver.isOnline() && lobby.test(receiver) && identity.allowed(receiver, channel)) receiver.sendMessage(message);
        }
    }

    boolean blocked(Player player) {
        String refusal = muted ? "当前无法发言。" : identity.chatRefusal(player);
        if (refusal == null) return false;
        player.sendMessage(refusal);
        return true;
    }

    /** A command with a message sends it once. A bare command changes the current lobby channel. */
    void select(Player player, @Nullable Channel channel, String[] args) {
        Connection state = entries.get(player);
        if (state == null) return;
        if (channel == null) {
            state.selected = null;
            player.sendMessage("已切回本地聊天。");
        } else if (!lobby.test(player)) {
            player.sendMessage("行动中只能使用小队聊天。");
        } else if (!enabled || !identity.allowed(player, channel)) {
            player.sendMessage("该频道不可用或没有权限。");
        } else if (args.length == 0) {
            state.selected = channel;
            player.sendMessage("已切换到 " + channel.label + " 频道，输入 /nc 回到本地聊天。");
        } else if (!blocked(player)) send(player, channel, String.join(" ", args));
    }

    boolean selected(Player player, String message) {
        Connection state = entries.get(player);
        if (state == null || state.selected == null) return false;
        if (!identity.allowed(player, state.selected)) {
            state.selected = null;
            player.sendMessage("频道权限已变化，请重新选择。");
        } else send(player, state.selected, message);
        return true;
    }

    private void send(Player player, Channel channel, String text) {
        if (text.isBlank() || text.length() > 256 || !lobby.test(player)) return;
        Component line = Component.text("Inf " + channel.label + " » ", NamedTextColor.AQUA)
                .append(Component.text(identity.prefix(player) + name(player) + ": " + text, NamedTextColor.WHITE));
        for (byte[] frame : ChannelCodec.encode("BroadcastRaw", player.getUuid().toString(),
                ChannelCodec.serialize(line), channel.permission, "true", "", text)) player.sendPluginMessage(UP, frame);
    }
}
