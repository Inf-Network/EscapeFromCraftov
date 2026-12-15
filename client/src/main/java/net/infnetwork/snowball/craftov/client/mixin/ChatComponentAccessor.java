package net.infnetwork.snowball.craftov.client.mixin;

import net.minecraft.client.GuiMessage;
import net.minecraft.client.gui.components.ChatComponent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

import java.util.List;

/** Measure already wrapped vanilla lines without changing chat rendering, scroll or history. */
@Mixin(ChatComponent.class)
public interface ChatComponentAccessor {
    @Accessor("trimmedMessages") List<GuiMessage.Line> infClient$lines();
    @Accessor("chatScrollbarPos") int infClient$scroll();
    @Invoker("getLineHeight") int infClient$lineHeight();
    @Invoker("isChatHidden") boolean infClient$hidden();
}
