package com.feastandfamine.common.hardship;

import com.feastandfamine.common.config.HardshipConfig.Night;

/**
 * Midnight for as long as a Blight lasts. The sky glides there (slowly at first, faster, then
 * slowly again), stays, and glides on to the next morning once the Blight is over. It moves the
 * world's real time, so monsters, crops and beds behave as at any other night. Engine thread.
 */
final class NightSky {

    static final long DAY = 24_000, MIDNIGHT = 18_000, MORNING = 1_000;

    private enum Phase { FREE, FALLING, HOLDING, RISING }

    private final HardshipPlatform platform;
    private Phase phase = Phase.FREE;
    private long from, to;
    private int elapsed;

    NightSky(HardshipPlatform platform) {
        this.platform = platform;
    }

    /** Every tick. */
    void tick(boolean blight, Night config) {
        int duration = Math.max(1, (int) Math.round(config.transitionSeconds() * 20));
        if (blight) {
            if (phase == Phase.FREE || phase == Phase.RISING) begin(Phase.FALLING, midnight(platform.time()));
        } else if (phase == Phase.FALLING || phase == Phase.HOLDING) {
            begin(Phase.RISING, morning(platform.time()));
        }
        switch (phase) {
            case FREE -> { }
            case HOLDING -> platform.time(to, false);
            case FALLING, RISING -> {
                elapsed++;
                platform.time(from + Math.round((to - from) * ease(elapsed / (double) duration)), true);
                if (elapsed >= duration) phase = phase == Phase.FALLING ? Phase.HOLDING : Phase.FREE;
            }
        }
    }

    private void begin(Phase next, long target) {
        phase = next;
        from = platform.time();
        to = target;
        elapsed = 0;
    }

    /** This night's midnight: ahead by day and evening; just behind when it is already past it. */
    static long midnight(long time) { return Math.floorDiv(time, DAY) * DAY + MIDNIGHT; }

    /** The next morning; now, if it is morning. */
    static long morning(long time) {
        long of = Math.floorMod(time, DAY), day = time - of;
        if (of >= MORNING && of < 6_000) return time;
        return of < MORNING ? day + MORNING : day + DAY + MORNING;
    }

    static double ease(double share) {
        return 0.5 - 0.5 * Math.cos(Math.PI * Math.max(0, Math.min(1, share)));
    }

    String describe() {
        return switch (phase) {
            case FREE -> "the world's own time";
            case FALLING -> "turning to midnight";
            case HOLDING -> "held at midnight";
            case RISING -> "turning to morning";
        };
    }
}
