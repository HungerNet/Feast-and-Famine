package com.feastandfamine.common.config;

/** A sound played to players: {@code { id: <sound id>, volume: <float>, pitch: <float> }}. */
public record Sound(String id, float volume, float pitch) {

    public static final Sound NONE = new Sound("", 1f, 1f);

    public boolean isSet() {
        return id != null && !id.isBlank();
    }
}
