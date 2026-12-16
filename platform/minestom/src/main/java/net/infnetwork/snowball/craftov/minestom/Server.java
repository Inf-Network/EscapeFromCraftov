package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.minestom.encounter.movement.Locomotion;
import net.infnetwork.snowball.craftov.minestom.pack.PackService;
import net.infnetwork.snowball.craftov.minestom.pack.PackOrigin;
import net.infnetwork.snowball.craftov.minestom.world.Worlds;
import net.minestom.server.MinecraftServer;
import net.infnetwork.snowball.craftov.core.network.IdentityWire;
import net.minestom.server.command.builder.Command;
import net.minestom.server.command.builder.arguments.ArgumentStringArray;
import net.minestom.server.entity.PlayerHand;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.rewards.DailyTasks;
import net.infnetwork.snowball.craftov.storage.ProfileStore;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.minestom.server.entity.Player;
import net.minestom.server.event.player.*;
import net.minestom.server.event.entity.EntityAttackEvent;
import net.minestom.server.event.entity.EntityDamageEvent;
import net.minestom.server.network.packet.client.play.ClientTabCompletePacket;
import net.minestom.server.network.packet.client.play.ClientTickEndPacket;
import net.minestom.server.network.packet.client.play.ClientPlayerActionPacket;
import net.minestom.server.network.packet.client.play.ClientVehicleMovePacket;
import net.minestom.server.network.packet.client.play.ClientPlayerPositionPacket;
import net.minestom.server.network.packet.client.play.ClientPlayerPositionAndRotationPacket;
import net.minestom.server.timer.TaskSchedule;
import org.jspecify.annotations.Nullable;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.function.BiConsumer;
import java.nio.file.Path;
import java.util.Locale;

/** Standalone Craftov host. Only the tick scheduler mutates matchmaking and raid state. */
public final class Server {
    private Server() {}

    public static void main(String[] args) throws Exception {
        long start = System.nanoTime();
        // Resolve and validate the entire overlay before opening any listener or profile store.
        var env = GameConfig.hostDefaults(System.getenv(), ContentTables.CONFIG);
        Settings settings = Settings.read(env);
        long compensation = Long.parseLong(env.get("CRAFTOV_VOID_MONEY"));
        var server = MinecraftServer.init(settings.auth());
        try {
            launch(server, settings, start, compensation);
        } catch (Exception | LinkageError error) {
            // Even before Minecraft starts, a bound pack origin may own a non-daemon thread.
            MinecraftServer.getSchedulerManager().shutdown();
            throw error;
        }
    }

    private static void launch(MinecraftServer server, Settings settings, long start, long compensation) throws IOException {
        var roster = Competition.roster(System.getenv("CRAFTOV_TOURNAMENT_ROSTER"));
        Worlds worlds = new Worlds(settings.content());
        Transfers.load(worlds.lobby(), worlds.home(), worlds.lobby().viewDistance() + 1).join();
        String zip = System.getenv("CRAFTOV_PACK_FILE");
        PackService packs;
        if (zip == null) {
            packs = new PackService();
        } else {
            PackOrigin origin = new PackOrigin(Path.of(zip), Integer.parseInt(System.getenv().getOrDefault("CRAFTOV_PACK_PORT", "21211")));
            MinecraftServer.getSchedulerManager().buildShutdownTask(origin::close);
            packs = origin.service();
        }
        LootCatalog catalog = new LootCatalog();
        Path dataRoot = roster.isEmpty() ? Path.of(".") : Path.of("competition");
        var daily = DailyTasks.forWorlds(worlds);
        var policy = new DeploymentPolicy(catalog, ContentTables.CONFIG);
        var backups = BackupConfig.read(System.getenv());
        var store = ProfileStore.open(dataRoot, compensation);
        Accounts accounts = new Accounts(store, compensation, catalog, policy, daily);
        Game game;
        try {
            game = new Game(settings, worlds, packs, accounts, catalog);
        } catch (IOException | RuntimeException | LinkageError error) {
            accounts.shutdown();
            throw error;
        }
        MinecraftServer.getSchedulerManager().buildShutdownTask(game::shutdown);
        game.installMenus();
        if (roster.isEmpty()) PublicStatus.start(game);
        var events = MinecraftServer.getGlobalEventHandler();
        var completion = new CommandCompletion(game, worlds);
        var competition = new Competition(roster, game, worlds.lobby(), worlds.home(),
                settings.auth() instanceof net.minestom.server.Auth.Velocity);
        events.addListener(AsyncPlayerConfigurationEvent.class, competition::configure);
        events.addListener(PlayerSpawnEvent.class, event -> {
            if (event.isFirstSpawn()) next(() -> competition.join(event.getPlayer()));
        });
        events.addListener(PlayerInputEvent.class, event -> {
            if (!event.hasPressedShiftKey()) return;
            Player player = event.getPlayer();
            var source = player.getInstance();
            next(() -> game.sneak(player, source));
        });
        events.addListener(PlayerDisconnectEvent.class, event -> next(() -> competition.quit(event.getPlayer())));
        events.addListener(PlayerPluginMessageEvent.class, event -> {
            if (event.getIdentifier().equals(IdentityWire.CHANNEL) && event.getMessage().length <= 2048) {
                next(() -> game.identity(event.getPlayer(), event.getMessage()));
            } else if ((event.getIdentifier().equals(MetaState.CHANNEL) || event.getIdentifier().equals(LobbyNetwork.DOWN))
                    && event.getMessage().length <= 32767) {
                next(() -> game.social(event.getPlayer(), event.getIdentifier(), event.getMessage()));
            } else if (event.getIdentifier().equals("craftov:hello") && ClientLink.supported(event.getMessage())) {
                next(() -> game.hello(event.getPlayer()));
            } else if (event.getIdentifier().equals("craftov:icons_caps")) {
                int version = ClientLink.iconVersion(event.getMessage());
                if (version != 0) next(() -> game.enableIcons(event.getPlayer(), version));
            } else if (event.getIdentifier().equals("craftov:focus_end") && event.getMessage().length == 1) {
                int slot = event.getMessage()[0];
                if ((slot == 0 || slot == 1) && slot == event.getPlayer().getHeldSlot()) {
                    input(game, event.getPlayer(), Game.Input.FOCUS_END);
                }
            } else if (event.getIdentifier().equals("craftov:layout_hint") && event.getMessage().length == 1) {
                int value = event.getMessage()[0];
                if (value == 0 || value == 1) next(() -> game.layoutHint(event.getPlayer(), value));
            } else if (!roster.isEmpty() && event.getIdentifier().equals("craftov:proof") && event.getMessage().length == 64) {
                next(() -> competition.prove(event.getPlayer(), event.getMessage()));
            } else {
                hudMessage(game, event.getPlayer(), event.getIdentifier(), event.getMessage());
            }
        });
        events.addListener(PlayerChatEvent.class, event -> {
            event.setCancelled(true);
            var source = event.getPlayer().getInstance();
            next(game.chatDelivery(event.getPlayer(), source, event.getRawMessage()));
        });
        events.addListener(EntityDamageEvent.class, event -> {
            if (event.getEntity() instanceof Player) event.setCancelled(true);
        });
        events.addListener(EntityAttackEvent.class, event -> {
            if (event.getEntity() instanceof Player player) input(game, player, Game.Input.PRIMARY);
        });
        events.addListener(PlayerHandAnimationEvent.class, event -> {
            if (event.getHand() == PlayerHand.MAIN) input(game, event.getPlayer(), Game.Input.SWING);
        });
        events.addListener(PlayerUseItemEvent.class, event -> {
            if (event.getHand() != PlayerHand.MAIN) return;
            Player p = event.getPlayer();
            if (p.getHeldSlot() == Cargo.TERMINAL) {
                event.setCancelled(true);
                var source = p.getInstance();
                next(() -> game.useTerminal(p, source));
            } else input(game, p, Game.Input.SECONDARY);
        });
        events.addListener(PlayerInputEvent.class, event -> {
            if (event.hasPressedShiftKey() || event.hasReleasedShiftKey()) motion(game, event.getPlayer(), false);
        });
        events.addListener(PlayerStopSprintingEvent.class, event -> motion(game, event.getPlayer(), true));
        // Cargo cancels the vanilla drop. Observe the key intent before any inventory handler,
        // without changing the authoritative server-side contents of the selected slot.
        events.addListener(PlayerPacketEvent.class, event -> {
            if (event.getPacket() instanceof ClientTabCompletePacket request && completion.request(event.getPlayer(), request)) {
                event.setCancelled(true);
                return;
            }
            // Display seats are driven only by the raid clock. Look-only and input packets
            // still reach Minestom, including jump and the steering keys.
            if (Locomotion.riding(event.getPlayer()) && (event.getPacket() instanceof ClientVehicleMovePacket
                    || event.getPacket() instanceof ClientPlayerPositionPacket
                    || event.getPacket() instanceof ClientPlayerPositionAndRotationPacket)) {
                event.setCancelled(true);
                return;
            }
            if (event.getPacket() instanceof ClientTickEndPacket) game.swapKeys().frame(event.getPlayer());
            if (event.getPacket() instanceof ClientPlayerActionPacket packet) {
                switch (packet.status()) {
                    case SWAP_ITEM_HAND -> game.swapKeys().press(event.getPlayer());
                    case DROP_ITEM, DROP_ITEM_STACK -> input(game, event.getPlayer(), Game.Input.DROP);
                    case UPDATE_ITEM_STATE -> input(game, event.getPlayer(), Game.Input.RELEASE);
                    default -> { }
                }
            }
        });
        events.addListener(PlayerChangeHeldSlotEvent.class, event -> {
            // Some clients echo a server-selected slot. It is not a change of selection.
            if (event.getOldSlot() != event.getNewSlot()) input(game, event.getPlayer(), Game.Input.SWITCH);
        });
        // A shared map must remain immutable, including interactions with the template containers.
        events.addListener(PlayerBlockBreakEvent.class, event -> event.setCancelled(true));
        events.addListener(PlayerBlockPlaceEvent.class, event -> event.setCancelled(true));
        events.addListener(PlayerBlockInteractEvent.class, event -> {
            event.setCancelled(true);
            event.setBlockingItemUse(true);
            if (event.getHand() != PlayerHand.MAIN) return;
            var source = event.getInstance();
            if (source == worlds.lobby() && event.getPlayer().getHeldSlot() == Cargo.TERMINAL) {
                next(() -> game.useTerminal(event.getPlayer(), source));
                return;
            }
            var block = event.getBlockPosition();
            // A client-only pointer reports air here. It must not mask a held gesture.
            if (!event.getBlock().isAir()) input(game, event.getPlayer(), Game.Input.INTERACT);
            next(() -> game.pull(event.getPlayer(), source, block));
        });
        events.addListener(PlayerResourcePackStatusEvent.class, event -> {
            if (!event.getStatus().intermediate()) next(() -> game.packChanged(event.getPlayer()));
        });
        events.addListener(PlayerEntityInteractEvent.class, event -> {
            if (event.getHand() != PlayerHand.MAIN) return;
            var player = event.getPlayer();
            var target = event.getTarget();
            input(game, player, Game.Input.INTERACT);
            var source = player.getInstance();
            next(() -> {
                if (source != player.getInstance()) return;
                if (source == worlds.lobby()) game.lobbyStation(player, target);
                else game.search(player, target);
            });
        });
        command(new Command("craftov", "cv", "sdz"), game::command, completion);
        command(new Command("party", "squad"), game::party, completion);
        command(new Command("ac", "admin"), (p, args) -> game.channel(p, IdentityWire.Channel.ADMIN, args));
        command(new Command("sc", "staff"), (p, args) -> game.channel(p, IdentityWire.Channel.STAFF, args));
        command(new Command("bc", "build"), (p, args) -> game.channel(p, IdentityWire.Channel.BUILD, args));
        command(new Command("nc"), (p, args) -> game.channel(p, null, args));
        MinecraftServer.getSchedulerManager().scheduleTask(game::tick, TaskSchedule.nextTick(), TaskSchedule.nextTick());
        try {
            TickPacer.start(server, settings.port());
            store.startBackups(backups);
        } catch (RuntimeException error) {
            MinecraftServer.stopCleanly();
            throw error;
        }
        System.out.printf(Locale.ROOT, "Done (%.3fs)! Craftov %s 127.0.0.1:%d maps=%s%n",
                (System.nanoTime() - start) / 1e9, MinecraftServer.VERSION_NAME, settings.port(), worlds.maps());
        Thread.startVirtualThread(() -> {
            try (var input = new BufferedReader(new InputStreamReader(System.in))) {
                for (String line; (line = input.readLine()) != null;) {
                    if (line.trim().equalsIgnoreCase("stop")) {
                        MinecraftServer.stopCleanly();
                        return;
                    }
                    if (line.trim().equalsIgnoreCase("list")) next(() -> System.out.println(game.summary()));
                }
            } catch (IOException e) {
                System.err.println("Console closed: " + e.getMessage());
            }
        });
    }

    private static void command(Command cmd, BiConsumer<Player, String[]> handler) {
        command(cmd, handler, null);
    }

    private static void command(Command cmd, BiConsumer<Player, String[]> handler, @Nullable CommandCompletion completion) {
        var rest = new ArgumentStringArray("args");
        if (completion != null) completion.declare(cmd, rest);
        cmd.setDefaultExecutor((sender, context) -> {
            if (sender instanceof Player player) dispatch(player, handler, new String[0]);
        });
        cmd.addSyntax((sender, context) -> {
            if (sender instanceof Player player) dispatch(player, handler, context.get(rest));
        }, rest);
        MinecraftServer.getCommandManager().register(cmd);
    }

    private static void dispatch(Player player, BiConsumer<Player, String[]> handler, String[] args) {
        // A command typed in a private world must not be replayed in a lobby channel.
        var source = player.getInstance();
        next(() -> {
            if (player.getInstance() == source) handler.accept(player, args);
        });
    }

    private static void motion(Game game, Player player, boolean stop) {
        var source = player.getInstance();
        var input = Locomotion.Input.of(player, stop);
        next(() -> game.motion(player, source, input));
    }

    private static void input(Game game, Player player, Game.Input input) {
        var world = player.getInstance();
        game.input(player, world, input);
    }

    static void hudMessage(Game game, Player player, String channel, byte[] payload) {
        if (payload.length != 1) return;
        int version = Byte.toUnsignedInt(payload[0]);
        switch (channel) {
            case "craftov:hud_ack" -> next(() -> game.hudAck(player, version));
            case "craftov:hud_caps" -> next(() -> game.hudCapabilities(player, version));
            case "craftov:condition_caps" -> next(() -> game.conditionCapabilities(player, version));
            case "craftov:notice_caps" -> next(() -> game.noticeCapabilities(player, version));
            case "craftov:hand_caps" -> next(() -> game.handCapabilities(player, version));
        }
    }

    static void next(Runnable task) {
        MinecraftServer.getSchedulerManager().scheduleNextTick(task);
    }
}
