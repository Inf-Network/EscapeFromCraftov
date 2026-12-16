package net.infnetwork.snowball.craftov.client;

import com.mojang.logging.LogUtils;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientConfigurationConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.loader.api.FabricLoader;
import net.infnetwork.snowball.craftov.client.InfPayloads.Hello;
import net.infnetwork.snowball.craftov.client.InfPayloads.Practice;
import net.infnetwork.snowball.craftov.client.InfPayloads.State;
import net.infnetwork.snowball.craftov.client.InfPayloads.Display;
import net.infnetwork.snowball.craftov.client.InfPayloads.HudAck;
import net.infnetwork.snowball.craftov.client.InfPayloads.HudCaps;
import net.infnetwork.snowball.craftov.client.InfPayloads.HudOffer;
import net.infnetwork.snowball.craftov.client.InfPayloads.LayoutHint;
import net.infnetwork.snowball.craftov.client.InfPayloads.LayoutOffer;
import net.infnetwork.snowball.craftov.core.hud.HudFrame;
import net.infnetwork.snowball.craftov.core.hud.NoticeFrame;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.resources.Identifier;
import net.minecraft.client.renderer.item.ItemModelResolver;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

/** A server-confirmed status strip. No local input or timer can move it between phases. */
public final class InfClient implements ClientModInitializer {
    private static final Logger LOG = LogUtils.getLogger();
    private static final BackendSession<ClientPacketListener> BACKEND = new BackendSession<>();
    private static final InfSession SESSION = BACKEND.session;
    private static final HudMotion HUD = BACKEND.hud;
    private static HudSettings settings = HudSettings.DEFAULT;

    static AccountBinding account() { return BACKEND.account(); }

    static boolean connected(@Nullable ClientPacketListener handler) {
        if (handler == null) return false;
        var network = handler.getConnection();
        if (!BACKEND.playing(handler, network.getPacketListener(), network.isConnected())
                || Minecraft.getInstance().getConnection() != handler) return false;
        BACKEND.observe(handler.getCommands());
        return true;
    }

    static long confirmedGeneration(@Nullable ClientPacketListener handler) {
        return connected(handler) && SESSION.phase() != null ? BACKEND.generation() : -1;
    }

    static boolean current(ClientPlayNetworking.Context context) {
        return connected(context.client().getConnection()) && context.responseSender() == ClientPlayNetworking.getSender();
    }

    private static void localNotice(NoticeFrame notice) {
        var game = Minecraft.getInstance();
        if (game.player != null) game.gui.getChat().addMessage(Component.literal(notice.sender() + " " + notice.message())
                .withColor(notice.color()));
    }

    private static void reportLayout(Minecraft game) {
        // Check the previous handler even while Minecraft has no local player.
        if (!connected(BACKEND.owner()) || SESSION.phase() == null) return;
        HUD.flushNotices(System.nanoTime(), InfClient::localNotice);
        // Vanilla skips the player FOV sample while a non-player entity owns the camera.
        boolean local = localCamera(game);
        int released = SESSION.releaseEdge(local ? SESSION.hand.selectedSlot(game) : -1, game.options.keyUse.isDown());
        if (released >= 0) ClientPlayNetworking.send(new InfPayloads.FocusEnd(released));
        int hint = SESSION.layoutHint(game.getWindow().getGuiScaledHeight());
        if (hint >= 0) ClientPlayNetworking.send(new LayoutHint(hint));
    }

    @Override
    public void onInitializeClient() {
        PayloadTypeRegistry.playS2C().register(Hello.TYPE, Hello.CODEC);
        PayloadTypeRegistry.playC2S().register(Hello.TYPE, Hello.CODEC);
        PayloadTypeRegistry.playS2C().register(State.TYPE, State.CODEC);
        PayloadTypeRegistry.playS2C().register(Practice.TYPE, Practice.CODEC);
        PayloadTypeRegistry.playS2C().register(InfPayloads.FocusOffer.TYPE, InfPayloads.FocusOffer.CODEC);
        PayloadTypeRegistry.playC2S().register(InfPayloads.FocusEnd.TYPE, InfPayloads.FocusEnd.CODEC);
        PayloadTypeRegistry.playS2C().register(LayoutOffer.TYPE, LayoutOffer.CODEC);
        PayloadTypeRegistry.playC2S().register(LayoutHint.TYPE, LayoutHint.CODEC);
        PayloadTypeRegistry.playS2C().register(HudOffer.TYPE, HudOffer.CODEC);
        PayloadTypeRegistry.playS2C().register(Display.TYPE, Display.CODEC);
        PayloadTypeRegistry.playC2S().register(HudAck.TYPE, HudAck.CODEC);
        PayloadTypeRegistry.playC2S().register(HudCaps.TYPE, HudCaps.CODEC);
        PayloadTypeRegistry.playC2S().register(InfPayloads.IconCaps.TYPE, InfPayloads.IconCaps.CODEC);
        PayloadTypeRegistry.playC2S().register(InfPayloads.ConditionCaps.TYPE, InfPayloads.ConditionCaps.CODEC);
        PayloadTypeRegistry.playC2S().register(InfPayloads.NoticeCaps.TYPE, InfPayloads.NoticeCaps.CODEC);
        PayloadTypeRegistry.playS2C().register(InfPayloads.NoticeDisplay.TYPE, InfPayloads.NoticeDisplay.CODEC);
        PayloadTypeRegistry.playC2S().register(InfPayloads.HandCaps.TYPE, InfPayloads.HandCaps.CODEC);
        PayloadTypeRegistry.playS2C().register(InfPayloads.HandDisplay.TYPE, InfPayloads.HandDisplay.CODEC);
        CompetitionClient.install();
        var file = FabricLoader.getInstance().getConfigDir().resolve("inf-hud.json");
        settings = HudSettings.load(file);
        // Observe the scaled window even with a screen open, before menu shortcuts run.
        ClientTickEvents.END_CLIENT_TICK.register(InfClient::reportLayout);
        var bindings = MenuKeys.register(SESSION, HUD, () -> {
            var game = Minecraft.getInstance();
            var connection = game.getConnection();
            long opened = BACKEND.generation();
            game.setScreen(new HudSettingsScreen(settings, HUD, file,
                    () -> game.player != null && connected(connection) && BACKEND.editorActive(opened),
                    saved -> settings = saved));
        });

        InfHomeScreen.install(bindings, parent -> {
            var game = Minecraft.getInstance();
            if (game.screen == parent && InfHomeScreen.local(game)) {
                game.setScreen(new HudSettingsScreen(settings, new HudMotion(), file,
                        () -> InfHomeScreen.local(game), saved -> settings = saved, parent));
            }
        });

        // A proxy may reconfigure the existing socket before the next Join Game. A normal
        // respawn or dimension transfer stays in PLAY and must keep the current capabilities.
        ClientConfigurationConnectionEvents.START.register((handler, client) -> client.execute(() -> {
            var previous = BACKEND.owner();
            if (previous != null && previous.getConnection().getPacketListener() == handler) {
                LOG.debug("INF left PLAY for configuration");
                BACKEND.leave(previous);
            }
        }));
        ClientPlayConnectionEvents.INIT.register((handler, client) -> LOG.debug("INF created PLAY handler"));
        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> {
            LOG.debug("INF joined PLAY");
            BACKEND.join(handler);
            MenuKeys.discard(bindings);
        });
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> BACKEND.leave(handler));
        ClientPlayNetworking.registerGlobalReceiver(Hello.TYPE, (hello, context) -> {
            if (!current(context)) return;
            // A non-Fabric server can speak v1 without advertising minecraft:register.
            MenuKeys.discard(bindings);
            if (BACKEND.hello(hello.version(), context.client().getConnection().getCommands())) {
                context.responseSender().sendPacket(hello);
                LOG.debug("Replied to craftov:hello {}", hello.version());
            }
        });
        ClientPlayNetworking.registerGlobalReceiver(State.TYPE, (state, context) -> {
            if (!current(context)) return;
            SESSION.state(state.phase());
            if (SESSION.reportIcons()) {
                // Older servers ignore v2. A new server keeps the highest advertised version.
                context.responseSender().sendPacket(new InfPayloads.IconCaps(2));
                context.responseSender().sendPacket(new InfPayloads.IconCaps(1));
                LOG.debug("Enabled local Craftov search models v2 (v1 fallback)");
            }
            HUD.phase(SESSION.phase(), System.nanoTime());
            LOG.debug("Received craftov:state {} -> {}", state.phase(), SESSION.phase());
        });
        ClientPlayNetworking.registerGlobalReceiver(Practice.TYPE, (practice, context) -> {
            if (current(context)) SESSION.practice(practice.mode());
        });
        ClientPlayNetworking.registerGlobalReceiver(InfPayloads.FocusOffer.TYPE, (offer, context) -> {
            if (current(context)) SESSION.offerRelease(offer.version());
        });
        ClientPlayNetworking.registerGlobalReceiver(LayoutOffer.TYPE, (offer, context) -> {
            if (!current(context)) return;
            SESSION.offerLayout(offer.version());
            reportLayout(context.client());
        });
        ClientPlayNetworking.registerGlobalReceiver(HudOffer.TYPE, (offer, context) -> {
            if (current(context) && HUD.offer(offer.version(), System.nanoTime())) {
                context.responseSender().sendPacket(new HudAck(HudFrame.VERSION));
                // V1 servers ignore the additional capability and keep sending their original frames.
                context.responseSender().sendPacket(new HudCaps(HudFrame.DETAILED));
                // A separate optional capability preserves the v2 detail on older hosts.
                context.responseSender().sendPacket(new InfPayloads.ConditionCaps(1));
                context.responseSender().sendPacket(new InfPayloads.HandCaps(1));
                context.responseSender().sendPacket(new InfPayloads.NoticeCaps(NoticeFrame.VERSION));
                LOG.debug("Enabled INF HUD v{}", HudFrame.VERSION);
            }
        });
        ClientPlayNetworking.registerGlobalReceiver(InfPayloads.NoticeDisplay.TYPE, (payload, context) -> {
            if (current(context) && !HUD.receiveNotice(payload.bytes(), System.nanoTime(), InfClient::localNotice)) {
                context.responseSender().sendPacket(new InfPayloads.NoticeCaps(0));
            }
        });
        ClientPlayNetworking.registerGlobalReceiver(InfPayloads.HandDisplay.TYPE, (payload, context) -> {
            if (current(context) && !HUD.receiveHand(payload.bytes())) {
                context.responseSender().sendPacket(new InfPayloads.HandCaps(0));
            }
        });
        ClientPlayNetworking.registerGlobalReceiver(Display.TYPE, (payload, context) -> {
            if (!current(context)) return;
            int ack = HUD.receive(payload.bytes(), System.nanoTime(), InfClient::localNotice);
            if (ack >= 0) context.responseSender().sendPacket(new HudAck(ack));
        });
        HudElementRegistry.attachElementAfter(VanillaHudElements.BOSS_BAR,
                Identifier.fromNamespaceAndPath("inf_client", "phase"), (graphics, delta) -> drawPhase(graphics));
    }

    private static boolean localCamera(Minecraft game) {
        return SESSION.cameraOwner(game.player, game.level, game.getCameraEntity() == game.player
                && game.options.getCameraType().isFirstPerson() && game.options.fovEffectScale().get() > 0);
    }

    public static void sampleFovModifier(float target) {
        if (SESSION.phase() == null) return;
        Minecraft game = Minecraft.getInstance();
        if (!connected(game.getConnection())) return;
        long now = System.nanoTime();
        boolean local = localCamera(game);
        float previous = SESSION.previousView(now);
        SESSION.cameraTick(target, local, now);
        if (local && SESSION.hasHandView()) SESSION.hand.tick(game, previous, now);
        else SESSION.hand.clear();
    }

    public static float smoothFovModifier(float vanilla) {
        if (SESSION.phase() == null) return vanilla;
        Minecraft game = Minecraft.getInstance();
        if (!connected(game.getConnection())) return vanilla;
        return SESSION.cameraFrame(vanilla, localCamera(game), System.nanoTime());
    }

    public static void applyHand(LivingEntity owner, ItemStack stack, ItemDisplayContext context,
                                 ItemModelResolver resolver, ItemStackRenderState state) {
        if (!SESSION.hasHandView()) return;
        var game = Minecraft.getInstance();
        if (owner != game.player || game.screen != null || !connected(game.getConnection()) || !localCamera(game)) return;
        SESSION.hand.apply(game.player, stack, context, resolver, state);
    }

    private static void drawPhase(GuiGraphics graphics) {
        Minecraft game = Minecraft.getInstance();
        if (game.player == null || !connected(game.getConnection()) || game.getDebugOverlay().showDebugScreen()) return;
        InfSession.Phase phase = SESSION.phase();
        if (phase == null) return;

        if (game.screen != null) return;
        long now = System.nanoTime();
        int height = graphics.guiHeight();
        int chatTop = HUD.current(now) == null ? height : ChatSpace.top(game, height);
        RaidOverlay.draw(new RaidOverlay.Screen(graphics, game.font), phase, HUD, now,
                game.player.getActiveEffects().size(), settings, chatTop, SESSION.badgeLabel());
    }
}
