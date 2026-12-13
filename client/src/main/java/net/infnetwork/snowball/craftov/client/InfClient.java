package net.infnetwork.snowball.craftov.client;

import com.mojang.logging.LogUtils;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.infnetwork.snowball.craftov.client.InfPayloads.Hello;
import net.infnetwork.snowball.craftov.client.InfPayloads.State;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;

/** A server-confirmed status strip. No local input or timer can move it between phases. */
public final class InfClient implements ClientModInitializer {
    private static final Logger LOG = LogUtils.getLogger();
    private static final InfSession SESSION = new InfSession();

    @Override
    public void onInitializeClient() {
        PayloadTypeRegistry.playS2C().register(Hello.TYPE, Hello.CODEC);
        PayloadTypeRegistry.playC2S().register(Hello.TYPE, Hello.CODEC);
        PayloadTypeRegistry.playS2C().register(State.TYPE, State.CODEC);
        CompetitionClient.install();

        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> SESSION.reset());
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> SESSION.reset());
        ClientPlayNetworking.registerGlobalReceiver(Hello.TYPE, (hello, context) -> {
            // A non-Fabric server can speak v1 without advertising minecraft:register.
            if (SESSION.hello(hello.version())) {
                context.responseSender().sendPacket(hello);
                LOG.debug("Replied to craftov:hello {}", hello.version());
            }
        });
        ClientPlayNetworking.registerGlobalReceiver(State.TYPE, (state, context) -> {
            SESSION.state(state.phase());
            LOG.debug("Received craftov:state {} -> {}", state.phase(), SESSION.phase());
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

        Font font = game.font;
        int right = graphics.guiWidth() - 8;
        int divider = right - 14 - font.width(phase.label);
        int left = divider - 22 - font.width("INF");
        int top = game.player.getActiveEffects().isEmpty() ? 8 : 58;
        graphics.fill(left, top, right, top + 18, 0xD3101923);
        for (int i = 0; i < 3; i++) {
            int x = left + 5 + i * 3;
            graphics.fill(x, top + 10 - i * 3, x + 2, top + 13, phase.color);
        }
        graphics.drawString(font, "INF", left + 17, top + 5, 0xFFF2F6FA, false);
        graphics.fill(divider, top + 4, divider + 1, top + 14, 0xFF506171);
        graphics.drawString(font, phase.label, divider + 7, top + 5, phase.color, false);
    }
}
