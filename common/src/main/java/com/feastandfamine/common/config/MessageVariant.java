package com.feastandfamine.common.config;

/**
 * One way of saying something to players. In a messages file it is written either as plain
 * text (shown in chat) or as a mapping with any of {@code chat}, {@code actionbar}, {@code title},
 * {@code subtitle} and {@code sound}. An empty string means that channel is not used.
 */
public record MessageVariant(String chat, String actionbar, String title, String subtitle, Sound sound) {

    public static final MessageVariant EMPTY = new MessageVariant("", "", "", "", Sound.NONE);

    public static MessageVariant chat(String text) {
        return new MessageVariant(text, "", "", "", Sound.NONE);
    }

    public boolean isEmpty() {
        return chat.isEmpty() && actionbar.isEmpty() && title.isEmpty() && subtitle.isEmpty() && !sound.isSet();
    }

    /** This variant, using {@code fallback} when it has no sound of its own. */
    public MessageVariant withDefaultSound(Sound fallback) {
        if (sound.isSet() || fallback == null || !fallback.isSet()) return this;
        return new MessageVariant(chat, actionbar, title, subtitle, fallback);
    }

    /** The text to use outside the game (webhooks): chat, else actionbar, else title. */
    public String primaryText() {
        if (!chat.isEmpty()) return chat;
        if (!actionbar.isEmpty()) return actionbar;
        if (!title.isEmpty()) return subtitle.isEmpty() ? title : title + " - " + subtitle;
        return "";
    }
}
