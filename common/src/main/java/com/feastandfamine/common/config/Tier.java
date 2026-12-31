package com.feastandfamine.common.config;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * One of the three age tiers of Balance or Plenty ({@code tiers:} in {@code advanced/states/<state>.yaml}).
 *
 * <p>A tier is a name for the state's age: it tells players "this state has lasted a while". It
 * has no chances, timing or effects of its own. A state begins in {@code tier_1}, enters
 * {@code tier_2} and {@code tier_3} at the ages given in {@code balancing.yaml}
 * ({@link Balancing.TierAges}), and keeps {@code tier_3} until it ends. The count and the ids
 * never change; names, colours and messages are configurable.
 *
 * @param number   1, 2 or 3
 * @param messages said when the world enters this tier ({@code tier_1}: as the state begins,
 *                 after its arrival message)
 */
public record Tier(int number, String name, String color, List<MessageVariant> messages) {

    public static final int COUNT = 3;
    public static final List<String> IDS = List.of("tier_1", "tier_2", "tier_3");
    /** Names used when a state file does not name its tiers. */
    static final List<String> DEFAULT_NAMES = List.of("Young", "Aging", "Old");

    public Tier {
        if (number < 1 || number > COUNT) throw new IllegalArgumentException("tier number must be 1-3");
        messages = List.copyOf(messages);
    }

    static Tier fallback(int number, String stateColor) {
        return new Tier(number, DEFAULT_NAMES.get(number - 1), stateColor, List.of());
    }

    /** Stable identifier: {@code tier_1}, {@code tier_2} or {@code tier_3}. */
    public String id() {
        return IDS.get(number - 1);
    }

    public String coloredName() {
        return color + name;
    }

    /**
     * Resolves a tier typed by an admin: {@code tier_2}, {@code 2}, or a display name such as
     * {@code Restless}, case-insensitively.
     */
    public static Optional<Integer> find(List<Tier> tiers, String reference) {
        if (reference == null || reference.isBlank() || tiers.isEmpty()) return Optional.empty();
        String ref = normalize(reference);
        for (Tier t : tiers) {
            if (ref.equals(t.id()) || ref.equals(Integer.toString(t.number())) || ref.equals("tier" + t.number())
                    || ref.equals(normalize(t.name()))) {
                return Optional.of(t.number());
            }
        }
        return Optional.empty();
    }

    private static String normalize(String s) {
        return s.trim().toLowerCase(Locale.ROOT).replace('-', '_').replace(' ', '_').replace("'", "");
    }
}
