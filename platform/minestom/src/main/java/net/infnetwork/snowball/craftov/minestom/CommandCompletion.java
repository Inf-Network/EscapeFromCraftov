package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.minestom.operator.Operator;
import net.infnetwork.snowball.craftov.minestom.world.PracticeWorld;
import net.infnetwork.snowball.craftov.minestom.world.Worlds;
import net.minestom.server.MinecraftServer;
import net.minestom.server.command.builder.Command;
import net.minestom.server.command.builder.arguments.ArgumentStringArray;
import net.minestom.server.entity.Player;
import net.minestom.server.network.packet.client.play.ClientTabCompletePacket;
import net.minestom.server.network.packet.server.play.TabCompletePacket;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/** Player-facing command suggestions. Resolve names on the same scheduler as party commands. */
final class CommandCompletion {
    private static final List<String> LOBBY = List.of("menu", "help", "status", "deploy", "queue", "party",
            "guide", "training", "range", "fov", "operator", "stash", "loadout", "secure", "mailbox", "presets",
            "skins", "trader", "kit", "mail", "market", "hideout", "expand", "bounty", "escort", "tasks", "season",
            "collection", "insurance", "quote", "profile", "rank", "report", "identity");
    private static final List<String> RAID = List.of("menu", "help", "status", "vitals", "exits", "skill", "revive",
            "bag", "secure", "tasks", "leave", "identity");
    private static final List<String> PARTY = List.of("invite", "accept", "kick", "leave");
    private static final List<String> TIERS = Arrays.stream(TerminalMenu.Tier.values()).map(Enum::name).toList();
    private final Game game;
    private final Worlds worlds;
    private final Map<String, String> commands = new HashMap<>();

    CommandCompletion(Game game, Worlds worlds) {
        this.game = game;
        this.worlds = worlds;
    }

    void declare(Command command, ArgumentStringArray rest) {
        for (String name : command.getNames()) commands.put(name, command.getName());
        // Advertise minecraft:ask_server on the greedy argument. The synchronous Minestom
        // callback cannot read tick-owned state or defer its reply. request() handles the packet.
        rest.setSuggestionCallback((sender, context, suggestion) -> {});
    }

    boolean request(Player player, ClientTabCompletePacket packet) {
        String input = packet.text();
        int space = input.indexOf(' ');
        if (space <= 0) return false;
        String root = commands.get(input.substring(input.startsWith("/") ? 1 : 0, space).toLowerCase(Locale.ROOT));
        if (root == null) return false;
        var source = player.getInstance();
        Server.next(() -> {
            if (!player.isOnline() || player.isRemoved()) return;
            int start = input.lastIndexOf(' ') + 1;
            String prefix = input.substring(start);
            List<String> choices = List.of();
            if (source != null && player.getInstance() == source) {
                String preceding = input.substring(space + 1, start).strip().toLowerCase(Locale.ROOT);
                var args = preceding.isEmpty() ? List.<String>of() : List.of(preceding.split(" +"));
                choices = options(player, root, args);
            }
            var matches = choices.stream().filter(s -> s.regionMatches(true, 0, prefix, 0, prefix.length()))
                    .limit(TabCompletePacket.MAX_ENTRIES).map(s -> new TabCompletePacket.Match(s, null)).toList();
            player.sendPacket(new TabCompletePacket(packet.transactionId(), start, prefix.length(), matches));
        });
        return true;
    }

    private List<String> options(Player player, String root, List<String> args) {
        if (root.equals("party")) return party(player, args);
        if (args.isEmpty()) {
            if (player.getInstance() instanceof PracticeWorld) return List.of("menu", "status", "vitals", "exits", "fov", "leave");
            if (game.canUseRaidTerminal(player)) return RAID;
            if (!game.canUseTerminal(player)) return List.of("leave");
            return game.queued(player) ? List.of("menu", "help", "party", "status", "cancel", "leave") : LOBBY;
        }
        String sub = args.getFirst();
        if (sub.equals("party")) return party(player, args.subList(1, args.size()));
        if (sub.equals("fov") && args.size() == 1 && player.getInstance() instanceof PracticeWorld) return List.of("ok");
        if (args.size() == 1 && (sub.equals("menu") || sub.equals("deploy")) && game.canUseTerminal(player)) {
            if (sub.equals("menu") || !available(player)) return TerminalLayout.OPTIONS;
            var options = new ArrayList<>(deployment(player, args));
            for (var layout : TerminalLayout.OPTIONS) if (!options.contains(layout)) options.add(layout);
            return options;
        }
        if (!available(player)) return List.of();
        if (sub.equals("queue") || sub.equals("deploy")) return deployment(player, args);
        if (sub.equals("escort") && args.equals(List.of("escort", "create"))) return List.of("20000", "50000", "100000", "250000");
        if (args.size() != 1) return List.of();
        return switch (sub) {
            case "fov" -> List.of("ok");
            case "guide" -> List.of("1", "2", "3", "start", "skip");
            case "quote" -> TIERS;
            case "insurance" -> List.of("on", "off");
            case "season" -> List.of("claim");
            case "market" -> List.of("browse", "search", "mine", "list", "buy", "cancel");
            case "escort" -> List.of("create", "accept", "cancel");
            case "operator" -> {
                var profile = game.lobbyEditor(player);
                yield profile == null ? List.of() : Arrays.stream(Operator.values()).map(op -> op.id)
                        .filter(profile.unlockedOperators::contains).toList();
            }
            default -> List.of();
        };
    }

    private List<String> deployment(Player player, List<String> args) {
        var roster = game.terminalRoster(player);
        if (!roster.getFirst().equals(player.getUuid())) return List.of();
        if (args.size() == 1) return game.visibleMaps(player).stream().sorted().toList();
        String map = args.get(1);
        if (!game.mayPlay(player, map)) return List.of();
        if (args.size() == 2) return TIERS.stream().filter(tier -> worlds.allows(map, tier)).toList();
        String tier = args.get(2).toUpperCase(Locale.ROOT);
        if (!TIERS.contains(tier) || !worlds.allows(map, tier)) return List.of();
        var modes = roster.size() == 1 ? List.of("solo", "trio", "ranked") : List.of("trio", "ranked");
        if (args.size() == 3) return modes;
        String mode = args.get(3);
        if (!modes.contains(mode) || mode.equals("ranked")) return List.of();
        if (args.size() == 4) return List.of("casual", "ranked");
        if (args.size() == 5 && mode.equals("trio") && QueueOptions.parse(args.toArray(String[]::new), roster.size()) != null) {
            return List.of("fill", "nofill");
        }
        return List.of();
    }

    private boolean available(Player p) {
        return p.getInstance() == worlds.lobby() && p.isOnline() && !p.isRemoved() && game.canUseTerminal(p) && !game.queued(p);
    }

    private List<String> party(Player player, List<String> args) {
        if (!available(player)) return args.isEmpty() && game.queuedInvite(player) ? List.of("accept") : List.of();
        if (args.isEmpty()) return PARTY;
        if (args.size() != 1 || !List.of("invite", "kick").contains(args.getFirst())) return List.of();
        var group = game.terminalRoster(player);
        boolean kick = args.getFirst().equals("kick");
        if (!player.getUuid().equals(group.getFirst()) || (kick ? group.size() == 1 : group.size() >= Parties.LIMIT)) return List.of();
        var people = new ArrayList<Member>();
        for (Player other : MinecraftServer.getConnectionManager().getOnlinePlayers()) {
            if (other.getInstance() instanceof PracticeWorld) continue;
            boolean lobby = (available(other) || !kick && game.partyInviteTarget(other))
                    && (other == player || !other.isInvisible() && other.isViewer(player));
            people.add(new Member(other.getUuid(), other.getUsername(), game.terminalName(other.getUuid()), lobby,
                    lobby && game.terminalRoster(other).size() == 1));
        }
        return targets(group, people, kick);
    }

    record Member(UUID id, String username, String display, boolean available, boolean solo) {}

    static List<String> targets(List<UUID> group, List<Member> people, boolean kick) {
        // Parties resolves either spelling. Suppress ambiguous labels, never suggest a hidden username.
        var counts = new TreeMap<String, Integer>(String.CASE_INSENSITIVE_ORDER);
        var ready = new HashSet<UUID>();
        for (Member m : people) {
            if (m.available) ready.add(m.id);
            counts.merge(m.display, 1, Integer::sum);
            if (!m.username.equalsIgnoreCase(m.display)) counts.merge(m.username, 1, Integer::sum);
        }
        if (!ready.containsAll(group)) return List.of();
        return people.stream().filter(m -> m.available && !group.getFirst().equals(m.id))
                .filter(m -> kick ? group.contains(m.id) : m.solo && !group.contains(m.id))
                .map(Member::display).filter(name -> counts.get(name) == 1).sorted(String.CASE_INSENSITIVE_ORDER).toList();
    }
}
