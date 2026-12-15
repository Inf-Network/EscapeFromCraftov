package net.infnetwork.snowball.craftov.client;

import com.mojang.logging.LogUtils;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.infnetwork.snowball.craftov.client.InfPayloads.Hello;
import net.infnetwork.snowball.craftov.client.InfPayloads.State;
import net.infnetwork.snowball.craftov.client.InfPayloads.Display;
import net.infnetwork.snowball.craftov.client.InfPayloads.HudAck;
import net.infnetwork.snowball.craftov.client.InfPayloads.HudCaps;
import net.infnetwork.snowball.craftov.client.InfPayloads.HudOffer;
import net.infnetwork.snowball.craftov.core.hud.HudFrame;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;

/** A server-confirmed status strip. No local input or timer can move it between phases. */
public final class InfClient implements ClientModInitializer {
    private static final Logger LOG = LogUtils.getLogger();
    private static final InfSession SESSION = new InfSession();

    private static final HudMotion HUD = new HudMotion();
    private static HudSettings settings = HudSettings.DEFAULT;

    private static void reset() {
        SESSION.reset();
        HUD.reset();
    }

    @Override
    public void onInitializeClient() {
        PayloadTypeRegistry.playS2C().register(Hello.TYPE, Hello.CODEC);
        PayloadTypeRegistry.playC2S().register(Hello.TYPE, Hello.CODEC);
        PayloadTypeRegistry.playS2C().register(State.TYPE, State.CODEC);
        PayloadTypeRegistry.playS2C().register(HudOffer.TYPE, HudOffer.CODEC);
        PayloadTypeRegistry.playS2C().register(Display.TYPE, Display.CODEC);
        PayloadTypeRegistry.playC2S().register(HudAck.TYPE, HudAck.CODEC);
        PayloadTypeRegistry.playC2S().register(HudCaps.TYPE, HudCaps.CODEC);
        CompetitionClient.install();
        var file = FabricLoader.getInstance().getConfigDir().resolve("inf-hud.json");
        settings = HudSettings.load(file);
        MenuKeys.register(SESSION, HUD, () -> {
            var game = Minecraft.getInstance();
            var connection = game.getConnection();
            game.setScreen(new HudSettingsScreen(settings, HUD, file,
                    () -> game.player != null && game.getConnection() == connection && SESSION.phase() != null && HUD.enabled(),
                    saved -> settings = saved));
        });

        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> reset());
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> reset());
        ClientPlayNetworking.registerGlobalReceiver(Hello.TYPE, (hello, context) -> {
            // A non-Fabric server can speak v1 without advertising minecraft:register.
            HUD.reset();
            if (SESSION.hello(hello.version())) {
                if (context.responseSender() == ClientPlayNetworking.getSender()) {
                    CompetitionClient.ready(context.client().getConnection());
                }
                context.responseSender().sendPacket(hello);
                LOG.debug("Replied to craftov:hello {}", hello.version());
            }
        });
        ClientPlayNetworking.registerGlobalReceiver(State.TYPE, (state, context) -> {
            SESSION.state(state.phase());
            HUD.phase(SESSION.phase(), System.nanoTime());
            LOG.debug("Received craftov:state {} -> {}", state.phase(), SESSION.phase());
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
