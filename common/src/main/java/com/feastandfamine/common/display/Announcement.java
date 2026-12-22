package com.feastandfamine.common.display;

import com.feastandfamine.common.config.MessageVariant;
import com.feastandfamine.common.config.Settings;
import com.feastandfamine.common.config.Sound;

import java.util.Map;

/**
 * One message, ready for one player: placeholders filled, colour codes translated to section
 * signs, and every channel removed that the server or the player has turned off. An empty text
 * (or {@link Sound#NONE}) means that channel is not used.
 */
public record Announcement(String chat, String actionbar, String title, String subtitle, Sound sound) {

    /** Which channels one kind of message may use. */
    public enum Channels { ALL, CHAT_ONLY }

    static Announcement of(MessageVariant message, Map<String, String> values, Channels channels,
                           Settings.Display display, boolean actionbarWanted) {
        boolean all = channels == Channels.ALL;
        return new Announcement(
                display.chat() ? DisplayText.format(message.chat(), values) : "",
                all && display.actionbar() && actionbarWanted ? DisplayText.format(message.actionbar(), values) : "",
                all && display.titles() ? DisplayText.format(message.title(), values) : "",
                all && display.titles() ? DisplayText.format(message.subtitle(), values) : "",
                all && display.sounds() && message.sound().isSet() ? message.sound() : Sound.NONE);
    }

    public boolean hasTitle() {
        return !title.isEmpty() || !subtitle.isEmpty();
    }

    public boolean isEmpty() {
        return chat.isEmpty() && actionbar.isEmpty() && !hasTitle() && !sound.isSet();
    }
}
