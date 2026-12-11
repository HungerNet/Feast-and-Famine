package com.feastandfamine.common;

import com.feastandfamine.common.config.GeneratedConfig;
import com.feastandfamine.common.scheduler.RollScheduler;
import com.feastandfamine.common.state.WorldState;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RollSchedulerTest {

    private static GeneratedConfig gen(String balanceSteps) throws Exception {
        return GeneratedConfig.parse(GeneratedConfigTest.config("\"balance\": {\"progression\": [" + balanceSteps + "]}"));
    }

    @Test
    void drawsAreDeterministicPerSeedAndRoll() {
        assertEquals(RollScheduler.draw(7, 100), RollScheduler.draw(7, 100));
        assertNotEquals(RollScheduler.draw(7, 100), RollScheduler.draw(7, 101));
        assertNotEquals(RollScheduler.draw(7, 100), RollScheduler.draw(8, 100));
        for (int i = 0; i < 10_000; i++) {
            double d = RollScheduler.draw(-99, i);
            assertTrue(d >= 0.0 && d < 1.0);
        }
    }

    @Test
    void decideReplaysIdentically() throws Exception {
        GeneratedConfig g = gen("{\"from_roll\": 0, \"transitions\": {\"plenty\": 0.3, \"famine_1\": 0.3}}");
        for (long roll = 0; roll < 500; roll++) {
            var a = RollScheduler.decide(g, WorldState.BALANCE, 0, 12345, roll);
            var b = RollScheduler.decide(g, WorldState.BALANCE, 0, 12345, roll);
            assertEquals(a, b);
        }
    }

    @Test
    void outcomesFollowTheGeneratedProbabilitiesWithoutBias() throws Exception {
        GeneratedConfig g = gen("{\"from_roll\": 0, \"transitions\": {\"plenty\": 0.2, \"famine_1\": 0.3}}");
        int plenty = 0, famine = 0, stay = 0, n = 200_000;
        for (long roll = 0; roll < n; roll++) {
            var o = RollScheduler.decide(g, WorldState.BALANCE, 0, 42, roll);
            if (!o.changed()) stay++;
            else if (o.to() == WorldState.PLENTY) plenty++;
            else if (o.to() == WorldState.FAMINE_1) famine++;
            else fail("illegal target " + o.to());
        }
        assertEquals(0.2, plenty / (double) n, 0.005);
        assertEquals(0.3, famine / (double) n, 0.005);
        assertEquals(0.5, stay / (double) n, 0.005);
    }

    @Test
    void escalationStepIsChosenByRollsInState() throws Exception {
        GeneratedConfig g = gen("{\"from_roll\": 0, \"transitions\": {}}, {\"from_roll\": 5, \"transitions\": {\"famine_1\": 1.0}}");
        for (long rolls = 0; rolls < 5; rolls++) assertFalse(RollScheduler.decide(g, WorldState.BALANCE, rolls, 1, rolls).changed());
        var forced = RollScheduler.decide(g, WorldState.BALANCE, 5, 1, 5);
        assertTrue(forced.changed());
        assertEquals(WorldState.FAMINE_1, forced.to());
        assertEquals(5, forced.step().fromRoll());
    }

    @Test
    void statesWithoutDataNeverChange() throws Exception {
        GeneratedConfig g = gen("{\"from_roll\": 0, \"transitions\": {\"famine_1\": 1.0}}");
        var o = RollScheduler.decide(g, WorldState.BLIGHT, 0, 1, 0);
        assertFalse(o.changed());
        assertNull(o.step());
    }

    @Test
    void isDueOnlyAtTheInterval() {
        assertFalse(RollScheduler.isDue(19, 20));
        assertTrue(RollScheduler.isDue(20, 20));
        assertTrue(RollScheduler.isDue(500, 20));
        assertFalse(RollScheduler.isDue(500, 0));
    }
}
