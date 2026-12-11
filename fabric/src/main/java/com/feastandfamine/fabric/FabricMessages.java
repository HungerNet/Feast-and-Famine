package com.feastandfamine.fabric;

import com.feastandfamine.common.message.FafMessage;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

/** Renders {@link FafMessage}s as Minecraft components (HungerBridge's palette, gold brand). */
final class FabricMessages {

    private FabricMessages() {}

    static Component render(FafMessage message) {
        MutableComponent line = Component.empty();
        for (FafMessage.Segment segment : message.segments()) {
            MutableComponent part = Component.literal(segment.text()).withStyle(color(segment.tone()));
            if (segment.bold()) part = part.withStyle(ChatFormatting.BOLD);
            line.append(part);
        }
        return line;
    }

    static ChatFormatting color(FafMessage.Tone tone) {
        return switch (tone) {
            case BRAND -> ChatFormatting.GOLD;
            case TEXT -> ChatFormatting.WHITE;
            case MUTED -> ChatFormatting.GRAY;
            case VALUE -> ChatFormatting.AQUA;
            case COMMAND -> ChatFormatting.YELLOW;
            case SUCCESS -> ChatFormatting.GREEN;
            case WARNING -> ChatFormatting.GOLD;
            case ERROR -> ChatFormatting.RED;
        };
    }
}
