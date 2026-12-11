package com.feastandfamine.common;

import com.feastandfamine.common.state.WorldState;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Optional;
import java.util.Set;

import static com.feastandfamine.common.state.WorldState.*;
import static org.junit.jupiter.api.Assertions.*;

class WorldStateTest {

    /** The exact list of valid transitions from the specification. */
    private static final Set<String> SPEC = Set.of(
            "balance->plenty", "plenty->balance",
            "balance->famine_1", "famine_1->balance",
            "famine_1->famine_2", "famine_2->balance",
            "famine_2->famine_3", "famine_3->balance",
            "famine_3->blight", "blight->balance");

    @Test
    void transitionGraphMatchesTheSpecificationExactly() {
        Set<String> actual = new HashSet<>();
        for (WorldState from : values()) {
            for (WorldState to : values()) {
                if (from.canTransitionTo(to)) actual.add(from.id() + "->" + to.id());
            }
        }
        assertEquals(SPEC, actual);
    }

    @Test
    void noStateTransitionsToItself() {
        for (WorldState s : values()) assertFalse(s.canTransitionTo(s), s.id());
        assertFalse(BALANCE.canTransitionTo(null));
    }

    @Test
    void escalationFollowsTheValidGraph() {
        assertEquals(Optional.of(BALANCE), PLENTY.escalation());
        assertEquals(Optional.of(FAMINE_1), BALANCE.escalation());
        assertEquals(Optional.of(FAMINE_2), FAMINE_1.escalation());
        assertEquals(Optional.of(FAMINE_3), FAMINE_2.escalation());
        assertEquals(Optional.of(BLIGHT), FAMINE_3.escalation());
        assertEquals(Optional.empty(), BLIGHT.escalation());
        for (WorldState s : values()) s.escalation().ifPresent(next -> assertTrue(s.canTransitionTo(next)));
    }

    @Test
    void famineStages() {
        assertEquals(0, PLENTY.famineStage());
        assertEquals(0, BALANCE.famineStage());
        assertEquals(1, FAMINE_1.famineStage());
        assertEquals(2, FAMINE_2.famineStage());
        assertEquals(3, FAMINE_3.famineStage());
        assertEquals(4, FAMINE_4.famineStage());
        assertEquals(0, BLIGHT.famineStage());
        assertTrue(FAMINE_2.isFamine());
        assertTrue(FAMINE_4.isFamine());
        assertFalse(BLIGHT.isFamine());
    }

    @Test
    void blightDisplayStageFollowsConfiguredFamineCount() {
        assertEquals(4, BLIGHT.displayStage(3));
        assertEquals(5, BLIGHT.displayStage(4));
        assertFalse(BLIGHT.isFamine());
    }

    @Test
    void configuredStageCountControlsTheTerminalFamineTier() {
        assertEquals(Optional.of(BLIGHT), FAMINE_4.escalation(4));
        assertTrue(FAMINE_4.canTransitionTo(BLIGHT, 4));
        assertFalse(FAMINE_3.canTransitionTo(BLIGHT, 4));
        assertTrue(FAMINE_2.successors(2).contains(BLIGHT));
        assertTrue(FAMINE_3.successors(2).isEmpty());
    }

    @Test
    void parsesIdsNamesAndAliases() {
        assertEquals(Optional.of(FAMINE_1), WorldState.parse("famine_1"));
        assertEquals(Optional.of(FAMINE_2), WorldState.parse("FAMINE_2"));
        assertEquals(Optional.of(FAMINE_3), WorldState.parse("famine-3"));
        assertEquals(Optional.of(FAMINE_1), WorldState.parse("famine1"));
        assertEquals(Optional.of(FAMINE_2), WorldState.parse("Famine II"));
        assertEquals(Optional.of(FAMINE_4), WorldState.parse("Famine IV"));
        assertEquals(Optional.of(PLENTY), WorldState.parse(" Plenty "));
        assertEquals(Optional.of(FAMINE_4), WorldState.parse("famine_4"));
        assertTrue(WorldState.parse(null).isEmpty());
    }
}
