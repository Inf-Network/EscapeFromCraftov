package net.infnetwork.snowball.craftov.client;

import com.mojang.logging.LogUtils;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.loader.api.FabricLoader;
import net.infnetwork.snowball.craftov.client.InfPayloads.Challenge;
import net.infnetwork.snowball.craftov.client.InfPayloads.Account;
import net.infnetwork.snowball.craftov.client.InfPayloads.Proof;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

import java.io.IOException;
import java.security.GeneralSecurityException;

import static net.fabricmc.fabric.api.client.command.v2.ClientCommandManager.literal;

/** A local command opts in. Network messages can only request proof of an existing registration. */
final class CompetitionClient {
    private static final Logger LOG = LogUtils.getLogger();

    private static @Nullable ClientPacketListener owner;
    private static AccountBinding binding = new AccountBinding();

    private CompetitionClient() {}

    static void install() {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registry) -> dispatcher.register(literal("inf")
                .then(literal("register").executes(ctx -> show(ctx.getSource(), true)))
                .then(literal("key").executes(ctx -> show(ctx.getSource(), false)))));
        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> {
            owner = handler;
            binding = new AccountBinding();
        });
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
            if (owner == handler) {
                owner = null;
                binding = new AccountBinding();
            }
        });
        PayloadTypeRegistry.playS2C().register(Account.TYPE, Account.CODEC);
        ClientPlayNetworking.registerGlobalReceiver(Account.TYPE, (message, context) -> {
            var connection = context.client().getConnection();
            if (connection == null || owner != connection || !connection.getConnection().isConnected()
                    || context.responseSender() != ClientPlayNetworking.getSender()) return;
            binding.accept(message.bytes());
        });
        PayloadTypeRegistry.playS2C().register(Challenge.TYPE, Challenge.CODEC);
        PayloadTypeRegistry.playC2S().register(Proof.TYPE, Proof.CODEC);
        ClientPlayNetworking.registerGlobalReceiver(Challenge.TYPE, (message, context) -> {
            var connection = context.client().getConnection();
            // A delayed callback from a previous server must never use the new connection's binding.
            if (connection == null || !connection.getConnection().isConnected()
                    || context.responseSender() != ClientPlayNetworking.getSender()) return;
            var registration = current(connection);
            if (registration == null) return;
            try {
                byte[] proof = registration.prove(message.bytes());
                if (proof == null) return;
                context.responseSender().sendPacket(new Proof(proof));
                LOG.debug("Sent craftov:proof ({} bytes)", proof.length);
            } catch (IOException | GeneralSecurityException | UnsupportedOperationException e) {
                LOG.warn("Cannot read local INF registration ({})", e.getClass().getSimpleName());
            }
        });
    }

    // A direct pre-enrolled client must still answer the challenge before hello.
    // Only the explicit registration commands wait for a confirmed Craftov backend.
    static void ready(@Nullable ClientPacketListener connection) {
        if (connection != null && connection == owner && connection.getConnection().isConnected()) {
            binding.backendReady();
        }
    }

    private static @Nullable DeviceRegistration current(ClientPacketListener connection) {
        var data = connection.getServerData();
        if (connection != owner || data == null || !(connection.getConnection() instanceof DirectLogin login)) return null;
        var direct = DeviceRegistration.forServer(FabricLoader.getInstance().getGameDir().resolve("inf-event"),
                data.ip, connection.getLocalGameProfile().id(), login.infClient$directLogin());
        return binding.resolve(direct, Minecraft.getInstance().getUser().getProfileId());
    }

    private static int show(FabricClientCommandSource source, boolean register) {
        if (!binding.canRegister()) {
            source.sendError(Component.literal("尚未确认报名账号，请进入 Craftov 大厅后重试。"));
            return 0;
        }
        var registration = current(source.getPlayer().connection);
        if (registration == null) {
            source.sendError(Component.literal("请从多人游戏列表直接连接报名服务器。"));
            return 0;
        }
        try {
            String key = register ? registration.register() : registration.publicKey();
            if (key == null) {
                source.sendFeedback(Component.literal("本机尚未登记此服务器。如需参赛，请输入 /inf register。"));
                return 0;
            }
            String row = registration.player() + " " + key;
            source.sendFeedback(Component.literal("本机已登记 " + registration.endpoint()).withStyle(ChatFormatting.GOLD));
            source.sendFeedback(Component.literal(row));
            source.sendFeedback(copy("[复制报名行]", row).append("  ").append(copy("[仅复制公钥]", key)));
            source.sendFeedback(Component.literal("请将报名行私发给管理员，录入后重新连接比赛服。"));
            return 1;
        } catch (IOException | GeneralSecurityException | UnsupportedOperationException e) {
            source.sendError(Component.literal("无法读写本机登记。请检查游戏目录 inf-event 的权限和文件完整性。"));
            return 0;
        }
    }

    private static net.minecraft.network.chat.MutableComponent copy(String label, String text) {
        return Component.literal(label).withStyle(style -> style.withColor(ChatFormatting.AQUA)
                .withClickEvent(new ClickEvent.CopyToClipboard(text)));
    }
}
