package com.feastandfamine.common;

import com.feastandfamine.common.config.Timing;
import com.feastandfamine.common.config.Units;
import org.junit.jupiter.api.Test;

import java.util.SplittableRandom;

import static org.junit.jupiter.api.Assertions.*;

class UnitsAndTimingTest {

    @Test
    void durationsNeedUnits() {
        assertEquals(90, Units.seconds("90s").orElseThrow());
        assertEquals(1_200, Units.seconds("20m").orElseThrow());
        assertEquals(5_400, Units.seconds("1h 30m").orElseThrow());
        assertEquals(5_400, Units.seconds("1.5h").orElseThrow());
        assertEquals(93_600, Units.seconds("1d 2h").orElseThrow());
        assertEquals(65, Units.seconds(" 1M 5S ").orElseThrow());
        assertTrue(Units.seconds("90").isEmpty(), "a bare number is ambiguous");
        assertTrue(Units.seconds("10 minutes").isEmpty());
        assertTrue(Units.seconds("").isEmpty());
        assertTrue(Units.seconds(null).isEmpty());
        assertTrue(Units.seconds("-5m").isEmpty());
    }

    @Test
    void chancesArePercentages() {
        assertEquals(0.06, Units.chance("6%").orElseThrow(), 1e-12);
        assertEquals(0.125, Units.chance("12.5%").orElseThrow(), 1e-12);
        assertEquals(1.0, Units.chance("100%").orElseThrow(), 1e-12);
        assertEquals(0.0, Units.chance("0%").orElseThrow(), 1e-12);
        assertTrue(Units.chance("0.06").isEmpty(), "a fraction without % is rejected");
        assertTrue(Units.chance("101%").isEmpty());
        assertTrue(Units.chance("-1%").isEmpty());
    }

    @Test
    void describesForPeople() {
        assertEquals("0s", Units.describeSeconds(0));
        assertEquals("45s", Units.describeSeconds(45));
        assertEquals("6m 30s", Units.describeSeconds(390));
        assertEquals("1h", Units.describeSeconds(3_600));
        assertEquals("2h 14m", Units.describeSeconds(2 * 3_600 + 14 * 60 + 20));
        assertEquals("1d 2h", Units.describeSeconds(93_600));
        assertEquals("12.5%", Units.describeChance(0.125));
        assertEquals("6%", Units.describeChance(0.06));
    }

    @Test
    void timingRequiresOrder() {
        assertThrows(IllegalArgumentException.class, () -> new Timing(10, 5, 20));
        assertThrows(IllegalArgumentException.class, () -> new Timing(-1, 5, 20));
        assertEquals((10 + 4 * 15 + 30) / 6.0, new Timing(10, 15, 30).meanSeconds(), 1e-12);
        assertEquals("20s", new Timing(20, 20, 20).describe());
        assertEquals(400, new Timing(20, 20, 20).sampleTicks(new SplittableRandom(1), 0));
    }

    /** Waits are bounded, centred on the typical value, and not uniform. */
    @Test
    void pertSamplesAreBoundedAndCentred() {
        Timing t = new Timing(900, 1_200, 1_500); // 15m / 20m / 25m
        SplittableRandom random = new SplittableRandom(42);
        int n = 200_000;
        double sum = 0, min = Double.MAX_VALUE, max = 0;
        int middle = 0, outerEdges = 0;
        for (int i = 0; i < n; i++) {
            double s = t.sampleSeconds(random);
            sum += s;
            min = Math.min(min, s);
            max = Math.max(max, s);
            if (s >= 1_100 && s <= 1_300) middle++;          // the middle third of the range
            if (s < 1_000 || s > 1_400) outerEdges++;        // the outer sixths
        }
        assertTrue(min >= 900 && max <= 1_500, min + " .. " + max);
        assertEquals(t.meanSeconds(), sum / n, 2.0);
        // Uniform would put a third in the middle and a third in the edges; PERT concentrates.
        assertTrue(middle / (double) n > 0.55, "middle share " + middle / (double) n);
        assertTrue(outerEdges / (double) n < 0.10, "edge share " + outerEdges / (double) n);
    }

    @Test
    void skewedTimingKeepsItsMean() {
        Timing t = new Timing(60, 120, 600);
        SplittableRandom random = new SplittableRandom(7);
        double sum = 0;
        int n = 200_000;
        for (int i = 0; i < n; i++) sum += t.sampleSeconds(random);
        assertEquals(t.meanSeconds(), sum / n, 2.0);
    }
}
