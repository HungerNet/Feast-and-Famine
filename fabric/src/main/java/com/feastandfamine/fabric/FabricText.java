package com.feastandfamine.fabric;

import com.feastandfamine.common.display.DisplayText;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;

/** Formatted text from the configuration as components, for names that Minecraft stores. */
final class FabricText {

    private FabricText() {}

    /** @param mob what {@code {mob}} stands for, in the color it is written in; may be null */
    static Component of(String formatted, Style base, Component mob) {
        String text = DisplayText.colorize(formatted);
        MutableComponent out = Component.empty();
        Style style = base;
        StringBuilder run = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            ChatFormatting code = text.charAt(i) == '§' && i + 1 < text.length() ? ChatFormatting.getByCode(text.charAt(i + 1)) : null;
            boolean name = mob != null && text.startsWith("{mob}", i);
            if (code == null && !name) {
                run.append(text.charAt(i));
                continue;
            }
            if (!run.isEmpty()) out.append(Component.literal(run.toString()).withStyle(style));
            run.setLength(0);
            if (name) {
                out.append(mob.copy().withStyle(style));
                i += "{mob}".length() - 1;
            } else {
                // A color ends bold, italic and so on, as in chat.
                style = code == ChatFormatting.RESET ? base : "0123456789abcdef".indexOf(text.charAt(i + 1)) >= 0 ? base.withColor(code) : style.applyFormat(code);
                i++;
            }
        }
        if (!run.isEmpty()) out.append(Component.literal(run.toString()).withStyle(style));
        return out;
    }
}
