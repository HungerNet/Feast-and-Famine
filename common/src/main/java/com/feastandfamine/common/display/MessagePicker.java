package com.feastandfamine.common.display;

import com.feastandfamine.common.config.MessageVariant;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.random.RandomGenerator;

/**
 * Picks one variant from a list at random, never the same variant twice in a row for the same
 * key (when there is more than one). Memory only; server thread only.
 */
public final class MessagePicker {

    private final RandomGenerator random;
    private final Map<String, Integer> last = new HashMap<>();

    public MessagePicker(RandomGenerator random) {
        this.random = random;
    }

    /** A variant from {@code options}, or null when it is empty. */
    public MessageVariant pick(String key, List<MessageVariant> options) {
        if (options == null || options.isEmpty()) return null;
        if (options.size() == 1) return options.get(0);
        Integer previous = last.get(key);
        int index;
        if (previous == null || previous >= options.size()) {
            index = random.nextInt(options.size());
        } else {
            index = random.nextInt(options.size() - 1);
            if (index >= previous) index++;
        }
        last.put(key, index);
        return options.get(index);
    }

    public void clear() {
        last.clear();
    }
}
