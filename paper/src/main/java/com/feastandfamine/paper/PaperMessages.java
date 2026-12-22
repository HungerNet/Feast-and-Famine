package com.feastandfamine.paper;

import com.feastandfamine.common.message.FafMessage;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;

/** Renders {@link FafMessage}s and formatted text as Adventure components (same palette as Fabric's renderer). */
final class PaperMessages {

    private PaperMessages() {}

    /** Text with section-sign colour codes, as {@code DisplayText.format} produces it. */
    static Component text(String formatted) {
        return LegacyComponentSerializer.legacySection().deserialize(formatted);
    }

    static Component render(FafMessage message) {
        TextComponent.Builder line = Component.text();
        for (FafMessage.Segment segment : message.segments()) {
            Component part = Component.text(segment.text(), color(segment.tone()));
            line.append(segment.bold() ? part.decorate(TextDecoration.BOLD) : part);
        }
        return line.build();
    }

    static NamedTextColor color(FafMessage.Tone tone) {
        return switch (tone) {
            case BRAND -> NamedTextColor.GOLD;
            case TEXT -> NamedTextColor.WHITE;
            case MUTED -> NamedTextColor.GRAY;
            case VALUE -> NamedTextColor.AQUA;
            case COMMAND -> NamedTextColor.YELLOW;
            case SUCCESS -> NamedTextColor.GREEN;
            case WARNING -> NamedTextColor.GOLD;
            case ERROR -> NamedTextColor.RED;
        };
    }
}
