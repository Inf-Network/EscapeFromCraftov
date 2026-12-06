package net.infnetwork.snowball.craftov.util;

import io.netty.channel.Channel;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPipeline;
import io.netty.channel.ChannelPromise;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.jspecify.annotations.Nullable;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;

/**
 * What one player is told about squads (#216), rewritten on its way to them by a handler in their
 * connection, so nothing another player is sent changes:
 * <ul>
 *   <li>Glow: the glowing bit of another entity's shared flags is set when the rewriter says the
 *   viewer sees it glow (a squadmate), so its outline shows through walls on that viewer's screen
 *   alone, in the colour of its team there. A real glow (the range's target plates) is never taken
 *   off. An entity that comes into view without flags in its spawn data (all of them clear) gets
 *   them added, glowing.</li>
 *   <li>Name tags: a team's name-tag visibility becomes always or never, as the rewriter says, so
 *   one squad's tags show to its own members only, whether or not the viewer is still on a team
 *   (a dead player watching a squadmate, say).</li>
 * </ul>
 * Pushing a change ({@link #sendFlags}, {@link #sendTeam}) sends the entity's real flags or the
 * team's real settings again; the handler rewrites them like any other. Everything is found by
 * reflection on the Mojang-mapped runtime and fails soft: without it players glow nowhere and the
 * squads' name tags follow the scoreboard's own rules.
 */
public final class SquadPackets {

    private static final String HANDLER = "craftov_squad";
    /** Entity shared flags, bit 6: glowing. */
    private static final byte GLOWING = 0x40;

    private static boolean ready;
    private static @Nullable Class<?> dataClass;
    private static @Nullable Method dataId;
    private static @Nullable Method dataValues;
    private static @Nullable Constructor<?> dataCtor;
    private static @Nullable Method valueId;
    private static @Nullable Method valueValue;
    private static @Nullable Method valueCreate;
    private static @Nullable Object sharedFlags;
    private static int sharedFlagsId = -1;
    private static @Nullable Class<?> bundleClass;
    private static @Nullable Method bundleParts;
    private static @Nullable Constructor<?> bundleCtor;
    private static @Nullable Class<?> addEntityClass;
    private static @Nullable Method addEntityId;
    private static @Nullable Method entityHandle;
    private static @Nullable Method entityData;
    private static @Nullable Method dataGet;
    private static @Nullable Class<?> teamPacketClass;
    private static @Nullable Method teamName;
    private static @Nullable Method teamParameters;
    private static @Nullable Field teamMethod;
    private static @Nullable Method teamPlayers;
    private static @Nullable Constructor<?> teamPacketCtor;
    private static @Nullable Method createModify;
    private static @Nullable Field craftTeam;
    private static @Nullable Constructor<?> paramsCtor;
    private static @Nullable Method paramsDisplayName;
    private static @Nullable Method paramsPrefix;
    private static @Nullable Method paramsSuffix;
    private static @Nullable Method paramsVisibility;
    private static @Nullable Method paramsCollision;
    private static @Nullable Method paramsColor;
    private static @Nullable Method paramsOptions;
    private static @Nullable Constructor<?> playerTeamCtor;
    private static @Nullable Method setDisplayName;
    private static @Nullable Method setPrefix;
    private static @Nullable Method setSuffix;
    private static @Nullable Method setVisibility;
    private static @Nullable Method setCollision;
    private static @Nullable Method setColor;
    private static @Nullable Method unpackOptions;
    private static @Nullable Object scratchBoard;
    private static @Nullable Object visibleAlways;
    private static @Nullable Object visibleNever;

    /** Decides, on Netty threads, what a viewer sees of squads. */
    public interface Rewriter {
        /** True if {@code viewer} sees the entity glow (a squadmate of theirs). */
        boolean glows(UUID viewer, int entityId);

        /**
         * The name tags {@code viewer} sees on the members of {@code team}: true always, false never,
         * null as the server's scoreboard has it (a team that is none of the viewer's business).
         */
        @Nullable Boolean nameTags(UUID viewer, String team);
    }

    private SquadPackets() {
    }

    public static void init(Logger logger) {
        try {
            String game = "net.minecraft.network.protocol.game.";
            dataClass = Class.forName(game + "ClientboundSetEntityDataPacket");
            dataId = dataClass.getMethod("id");
            dataValues = dataClass.getMethod("packedItems");
            dataCtor = dataClass.getConstructor(int.class, List.class);
            Class<?> value = Class.forName("net.minecraft.network.syncher.SynchedEntityData$DataValue");
            valueId = value.getMethod("id");
            valueValue = value.getMethod("value");
            Class<?> accessor = Class.forName("net.minecraft.network.syncher.EntityDataAccessor");
            valueCreate = value.getMethod("create", accessor, Object.class);
            Class<?> entity = Class.forName("net.minecraft.world.entity.Entity");
            Field flags = entity.getDeclaredField("DATA_SHARED_FLAGS_ID");
            flags.setAccessible(true);
            sharedFlags = flags.get(null);
            sharedFlagsId = (int) accessor.getMethod("id").invoke(sharedFlags);
            entityData = entity.getMethod("getEntityData");
            dataGet = Class.forName("net.minecraft.network.syncher.SynchedEntityData").getMethod("get", accessor);
            entityHandle = Class.forName("org.bukkit.craftbukkit.entity.CraftEntity").getMethod("getHandle");
            bundleClass = Class.forName(game + "ClientboundBundlePacket");
            bundleParts = bundleClass.getMethod("subPackets");
            bundleCtor = bundleClass.getConstructor(Iterable.class);
            addEntityClass = Class.forName(game + "ClientboundAddEntityPacket");
            addEntityId = addEntityClass.getMethod("getId");

            teamPacketClass = Class.forName(game + "ClientboundSetPlayerTeamPacket");
            Class<?> params = Class.forName(game + "ClientboundSetPlayerTeamPacket$Parameters");
            Class<?> playerTeam = Class.forName("net.minecraft.world.scores.PlayerTeam");
            Class<?> visibility = Class.forName("net.minecraft.world.scores.Team$Visibility");
            Class<?> collision = Class.forName("net.minecraft.world.scores.Team$CollisionRule");
            Class<?> component = Class.forName("net.minecraft.network.chat.Component");
            Class<?> formatting = Class.forName("net.minecraft.ChatFormatting");
            Class<?> scoreboard = Class.forName("net.minecraft.world.scores.Scoreboard");
            teamName = teamPacketClass.getMethod("getName");
            teamParameters = teamPacketClass.getMethod("getParameters");
            teamPlayers = teamPacketClass.getMethod("getPlayers");
            teamMethod = teamPacketClass.getDeclaredField("method");
            teamMethod.setAccessible(true);
            teamPacketCtor = teamPacketClass.getDeclaredConstructor(String.class, int.class, Optional.class, Collection.class);
            teamPacketCtor.setAccessible(true);
            createModify = teamPacketClass.getMethod("createAddOrModifyPacket", playerTeam, boolean.class);
            craftTeam = Class.forName("org.bukkit.craftbukkit.scoreboard.CraftTeam").getDeclaredField("team");
            craftTeam.setAccessible(true);
            paramsCtor = params.getConstructor(playerTeam);
            paramsDisplayName = params.getMethod("getDisplayName");
            paramsPrefix = params.getMethod("getPlayerPrefix");
            paramsSuffix = params.getMethod("getPlayerSuffix");
            paramsVisibility = params.getMethod("getNametagVisibility");
            paramsCollision = params.getMethod("getCollisionRule");
            paramsColor = params.getMethod("getColor");
            paramsOptions = params.getMethod("getOptions");
            playerTeamCtor = playerTeam.getConstructor(scoreboard, String.class);
            setDisplayName = playerTeam.getMethod("setDisplayName", component);
            setPrefix = playerTeam.getMethod("setPlayerPrefix", component);
            setSuffix = playerTeam.getMethod("setPlayerSuffix", component);
            setVisibility = playerTeam.getMethod("setNameTagVisibility", visibility);
            setCollision = playerTeam.getMethod("setCollisionRule", collision);
            setColor = playerTeam.getMethod("setColor", formatting);
            unpackOptions = playerTeam.getMethod("unpackOptions", int.class);
            // A scoreboard of our own that nothing reads: the scratch teams the rewritten
            // parameters are built from belong to it, and its change hooks do nothing.
            scratchBoard = scoreboard.getConstructor().newInstance();
            visibleAlways = visibility.getField("ALWAYS").get(null);
            visibleNever = visibility.getField("NEVER").get(null);
            ready = Nms.ready();
        } catch (ReflectiveOperationException | RuntimeException ex) {
            ready = false;
            logger.warning("Squad view hooks unavailable (" + ex + "); squadmates do not glow and name tags follow the teams.");
        }
    }

    public static boolean ready() {
        return ready;
    }

    /** Routes what {@code player} is sent about entity flags and teams through the rewriter. */
    public static void install(Player player, Rewriter rewriter) {
        if (!ready) {
            return;
        }
        try {
            Channel channel = Nms.channel(player);
            if (channel != null) {
                Nms.install(channel, HANDLER, Handler.class, new Handler(player.getUniqueId(), rewriter));
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            // the glow and the tags are cosmetic
        }
    }

    /** Takes the handler out of these players' connections (plugin shutdown). */
    public static void shutdown(Collection<? extends Player> players) {
        if (!ready) {
            return;
        }
        for (Player player : players) {
            try {
                Channel channel = Nms.channel(player);
                if (channel == null) {
                    continue;
                }
                ChannelPipeline pipeline = channel.pipeline();
                ChannelHandler handler = pipeline.get(HANDLER);
                if (handler instanceof Handler) {
                    pipeline.remove(handler);
                }
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                // the connection is closing anyway
            }
        }
    }

    /**
     * Sends {@code viewer} the entity's shared flags as they are; their handler then adds the glow
     * or leaves it off. False when it could not be sent.
     */
    public static boolean sendFlags(Player viewer, Entity entity) {
        if (!ready) {
            return false;
        }
        try {
            Object flags = dataGet.invoke(entityData.invoke(entityHandle.invoke(entity)), sharedFlags);
            List<Object> values = new ArrayList<>(1);
            values.add(valueCreate.invoke(null, sharedFlags, flags));
            Nms.send(viewer, dataCtor.newInstance(entity.getEntityId(), values));
            return true;
        } catch (ReflectiveOperationException | RuntimeException ex) {
            return false;
        }
    }

    /** Sends {@code viewer} the team's settings again (a change packet), for their handler to rewrite. */
    public static boolean sendTeam(Player viewer, org.bukkit.scoreboard.Team team) {
        if (!ready) {
            return false;
        }
        try {
            Nms.send(viewer, createModify.invoke(null, craftTeam.get(team), false));
            return true;
        } catch (ReflectiveOperationException | RuntimeException ex) {
            return false;
        }
    }

    private static final class Handler extends ChannelOutboundHandlerAdapter {
        private final UUID viewer;
        private final Rewriter rewriter;

        Handler(UUID viewer, Rewriter rewriter) {
            this.viewer = viewer;
            this.rewriter = rewriter;
        }

        @Override
        public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) throws Exception {
            Object out;
            try {
                out = rewrite(msg, viewer, rewriter);
            } catch (ReflectiveOperationException | RuntimeException ex) {
                out = msg;
            }
            super.write(ctx, out, promise);
        }
    }

    private static Object rewrite(Object msg, UUID viewer, Rewriter rewriter) throws ReflectiveOperationException {
        if (dataClass.isInstance(msg)) {
            return rewriteData(msg, viewer, rewriter);
        }
        if (teamPacketClass.isInstance(msg)) {
            return rewriteTeam(msg, viewer, rewriter);
        }
        if (!bundleClass.isInstance(msg)) {
            return msg;
        }
        // An entity coming into view: its pairing bundle holds the spawn and its data, and flags that
        // are all clear are left out of the data. A glowing squadmate gets them added.
        List<Object> parts = new ArrayList<>();
        Set<Integer> spawned = new HashSet<>();
        Set<Integer> flagged = new HashSet<>();
        boolean changed = false;
        for (Object part : (Iterable<?>) bundleParts.invoke(msg)) {
            Object replaced = part;
            if (dataClass.isInstance(part)) {
                if (carriesFlags(part)) {
                    flagged.add((int) dataId.invoke(part));
                }
                replaced = rewriteData(part, viewer, rewriter);
            } else if (teamPacketClass.isInstance(part)) {
                replaced = rewriteTeam(part, viewer, rewriter);
            } else if (addEntityClass.isInstance(part)) {
                int id = (int) addEntityId.invoke(part);
                if (rewriter.glows(viewer, id)) {
                    spawned.add(id);
                }
            }
            changed |= replaced != part;
            parts.add(replaced);
        }
        for (int id : spawned) {
            if (!flagged.contains(id)) {
                List<Object> values = new ArrayList<>(1);
                values.add(valueCreate.invoke(null, sharedFlags, GLOWING));
                parts.add(dataCtor.newInstance(id, values));
                changed = true;
            }
        }
        return changed ? bundleCtor.newInstance(parts) : msg;
    }

    private static boolean carriesFlags(Object packet) throws ReflectiveOperationException {
        for (Object value : (List<?>) dataValues.invoke(packet)) {
            if ((int) valueId.invoke(value) == sharedFlagsId) {
                return true;
            }
        }
        return false;
    }

    /** The entity's data with the glowing bit set for a squadmate of the viewer's; a real glow stays. */
    private static Object rewriteData(Object packet, UUID viewer, Rewriter rewriter) throws ReflectiveOperationException {
        int id = (int) dataId.invoke(packet);
        List<?> values = (List<?>) dataValues.invoke(packet);
        List<Object> out = null;
        for (int i = 0; i < values.size(); i++) {
            Object value = values.get(i);
            if ((int) valueId.invoke(value) != sharedFlagsId || !(valueValue.invoke(value) instanceof Byte real)
                    || (real & GLOWING) != 0 || !rewriter.glows(viewer, id)) {
                continue;
            }
            if (out == null) {
                out = new ArrayList<>(values);
            }
            out.set(i, valueCreate.invoke(null, sharedFlags, (byte) (real | GLOWING)));
        }
        return out == null ? packet : dataCtor.newInstance(id, out);
    }

    /** The team's settings with the name-tag visibility the viewer is to see, built afresh (the packet is shared). */
    private static Object rewriteTeam(Object packet, UUID viewer, Rewriter rewriter) throws ReflectiveOperationException {
        String name = (String) teamName.invoke(packet);
        Boolean shown = rewriter.nameTags(viewer, name);
        Optional<?> parameters = (Optional<?>) teamParameters.invoke(packet);
        if (shown == null || parameters.isEmpty()) {
            return packet;
        }
        Object params = parameters.get();
        Object wanted = shown ? visibleAlways : visibleNever;
        if (paramsVisibility.invoke(params) == wanted) {
            return packet;
        }
        Object scratch = playerTeamCtor.newInstance(scratchBoard, name);
        setDisplayName.invoke(scratch, paramsDisplayName.invoke(params));
        setPrefix.invoke(scratch, paramsPrefix.invoke(params));
        setSuffix.invoke(scratch, paramsSuffix.invoke(params));
        setVisibility.invoke(scratch, wanted);
        setCollision.invoke(scratch, paramsCollision.invoke(params));
        setColor.invoke(scratch, paramsColor.invoke(params));
        unpackOptions.invoke(scratch, paramsOptions.invoke(params));
        return teamPacketCtor.newInstance(name, teamMethod.getInt(packet), Optional.of(paramsCtor.newInstance(scratch)),
                teamPlayers.invoke(packet));
    }
}
