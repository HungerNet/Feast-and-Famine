package com.feastandfamine.fabric;

import java.util.UUID;

/** What {@code FoodDataMixin} adds to a player's food: whose it is. */
public interface Eater {
    void feastandfamine$eater(UUID player);
}
