package com.feastandfamine.common.engine;

/** Why the world changed. Ids are used in {@code state.json} and webhooks. */
public enum Cause {
    /** The world changed on its own at an evaluation (also when an admin forced one with /faf debug evaluate). */
    EVALUATION("evaluation"),
    /** Balance or Plenty reached the age at which its next tier begins (tier changes only). */
    AGE("age"),
    /** {@code /faf state set}: immediate. */
    ADMIN_SET("admin-set"),
    /** {@code /faf state next set}: the admin chose the destination; warned as usual. */
    ADMIN_NEXT("admin-next"),
    /** {@code /faf state next roll}: the admin asked for a change and the world chose the destination. */
    ADMIN_ROLL("admin-roll");

    private final String id;

    Cause(String id) { this.id = id; }

    public String id() { return id; }

    public boolean isAdmin() { return this != EVALUATION && this != AGE; }

    public static Cause fromId(String id) {
        for (Cause c : values()) {
            if (c.id.equals(id)) return c;
        }
        return EVALUATION;
    }
}
