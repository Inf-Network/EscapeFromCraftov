package net.infnetwork.snowball.craftov.client;

import com.mojang.logging.LogUtils;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.loader.api.FabricLoader;
import net.infnetwork.snowball.craftov.client.InfPayloads.Hello;
import net.infnetwork.snowball.craftov.client.InfPayloads.State;
import net.infnetwork.snowball.craftov.client.InfPayloads.Display;
import net.infnetwork.snowball.craftov.client.InfPayloads.HudAck;
import net.infnetwork.snowball.craftov.client.InfPayloads.HudCaps;
import net.infnetwork.snowball.craftov.client.InfPayloads.HudOffer;
import net.infnetwork.snowball.craftov.client.InfPayloads.LayoutHint;
import net.infnetwork.snowball.craftov.client.InfPayloads.LayoutOffer;
import net.infnetwork.snowball.craftov.core.hud.HudFrame;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

/** A server-confirmed status strip. No local input or timer can move it between phases. */
public final class InfClient implements ClientModInitializer {
    private static final Logger LOG = LogUtils.getLogger();
    private static final InfSession SESSION = new InfSession();

    private static final HudMotion HUD = new HudMotion();
    private static HudSettings settings = HudSettings.DEFAULT;
    private static @Nullable ClientPacketListener owner;

    private static void reset(@Nullable ClientPacketListener connection) {
        owner = connection;
        SESSION.reset();
        HUD.reset();
    }

    private static boolean connected(Minecraft game) {
        return owner != null && owner == game.getConnection() && owner.getConnection().isConnected();
    }

    private static boolean current(ClientPlayNetworking.Context context) {
        return connected(context.client()) && context.responseSender() == ClientPlayNetworking.getSender();
    }

    private static void reportLayout(Minecraft game) {
        if (SESSION.phase() == null || !connected(game)) return;
        int hint = SESSION.layoutHint(game.getWindow().getGuiScaledHeight());
        if (hint >= 0) ClientPlayNetworking.send(new LayoutHint(hint));
    }

    @Override
    public void onInitializeClient() {
        PayloadTypeRegistry.playS2C().register(Hello.TYPE, Hello.CODEC);
        PayloadTypeRegistry.playC2S().register(Hello.TYPE, Hello.CODEC);
        PayloadTypeRegistry.playS2C().register(State.TYPE, State.CODEC);
        PayloadTypeRegistry.playS2C().register(LayoutOffer.TYPE, LayoutOffer.CODEC);
        PayloadTypeRegistry.playC2S().register(LayoutHint.TYPE, LayoutHint.CODEC);
        PayloadTypeRegistry.playS2C().register(HudOffer.TYPE, HudOffer.CODEC);
        PayloadTypeRegistry.playS2C().register(Display.TYPE, Display.CODEC);
        PayloadTypeRegistry.playC2S().register(HudAck.TYPE, HudAck.CODEC);
        PayloadTypeRegistry.playC2S().register(HudCaps.TYPE, HudCaps.CODEC);
        PayloadTypeRegistry.playC2S().register(InfPayloads.IconCaps.TYPE, InfPayloads.IconCaps.CODEC);
        CompetitionClient.install();
        var file = FabricLoader.getInstance().getConfigDir().resolve("inf-hud.json");
        settings = HudSettings.load(file);
        // Observe the scaled window even with a screen open, before menu shortcuts run.
        ClientTickEvents.END_CLIENT_TICK.register(InfClient::reportLayout);
        var bindings = MenuKeys.register(SESSION, HUD, () -> {
            var game = Minecraft.getInstance();
            var connection = game.getConnection();
            game.setScreen(new HudSettingsScreen(settings, HUD, file,
                    () -> game.player != null && game.getConnection() == connection && SESSION.phase() != null && HUD.enabled(),
                    saved -> settings = saved));
        });

        InfHomeScreen.install(bindings, parent -> {
            var game = Minecraft.getInstance();
            if (game.screen == parent && InfHomeScreen.local(game)) {
                game.setScreen(new HudSettingsScreen(settings, new HudMotion(), file,
                        () -> InfHomeScreen.local(game), saved -> settings = saved, parent));
            }
        });

        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> reset(handler));
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
            if (handler == owner) reset(null);
        });
        ClientPlayNetworking.registerGlobalReceiver(Hello.TYPE, (hello, context) -> {
            if (!current(context)) return;
            // A non-Fabric server can speak v1 without advertising minecraft:register.
            HUD.reset();
            if (SESSION.hello(hello.version())) {
                CompetitionClient.ready(context.client().getConnection());
                context.responseSender().sendPacket(hello);
                LOG.debug("Replied to craftov:hello {}", hello.version());
            }
        });
        ClientPlayNetworking.registerGlobalReceiver(State.TYPE, (state, context) -> {
            if (!current(context)) return;
            SESSION.state(state.phase());
            if (SESSION.reportIcons()) {
                context.responseSender().sendPacket(new InfPayloads.IconCaps(1));
                LOG.debug("Enabled local Craftov search models v1");
            }
            HUD.phase(SESSION.phase(), System.nanoTime());
            LOG.debug("Received craftov:state {} -> {}", state.phase(), SESSION.phase());
        });
        ClientPlayNetworking.registerGlobalReceiver(LayoutOffer.TYPE, (offer, context) -> {
            if (!current(context)) return;
            SESSION.offerLayout(offer.version());
            reportLayout(context.client());
        });
        ClientPlayNetworking.registerGlobalReceiver(HudOffer.TYPE, (offer, context) -> {
            if (HUD.offer(offer.version(), System.nanoTime())) {
                context.responseSender().sendPacket(new HudAck(HudFrame.VERSION));
                // V1 servers ignore the additional capability and keep sending their original frames.
                context.responseSender().sendPacket(new HudCaps(HudFrame.DETAILED));
                LOG.debug("Enabled INF HUD v{}", HudFrame.VERSION);
            }
        });
        ClientPlayNetworking.registerGlobalReceiver(Display.TYPE, (payload, context) -> {
            int ack = HUD.receive(payload.bytes(), System.nanoTime());
            if (ack >= 0) context.responseSender().sendPacket(new HudAck(ack));
        });
        HudElementRegistry.attachElementAfter(VanillaHudElements.BOSS_BAR,
                Identifier.fromNamespaceAndPath("inf_client", "phase"), (graphics, delta) -> drawPhase(graphics));
    }

    public static float smoothFovModifier(float vanilla) {
        if (SESSION.phase() == null) return vanilla;
        Minecraft game = Minecraft.getInstance();
        return SESSION.smooth(vanilla, game.options.getCameraType().isFirstPerson()
                && game.getCameraEntity() == game.player, System.nanoTime());
    }

    private static void drawPhase(GuiGraphics graphics) {
        InfSession.Phase phase = SESSION.phase();
        Minecraft game = Minecraft.getInstance();
        if (phase == null || game.player == null || game.getDebugOverlay().showDebugScreen()) return;

        if (game.screen != null) return;
        long now = System.nanoTime();
        int height = graphics.guiHeight();
        int chatTop = HUD.current(now) == null ? height : ChatSpace.top(game, height);
        RaidOverlay.draw(new RaidOverlay.Screen(graphics, game.font), phase, HUD, now,
                game.player.getActiveEffects().size(), settings, chatTop);
    }
}
