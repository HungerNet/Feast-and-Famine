package com.feastandfamine.common.config;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class MissingOptionsTest {

    private static final String FILE = HardshipLoader.CHAMPIONS + "baker.yaml";

    /** What was there is there in the same order, and only lines or settings were added. */
    private static String add(String file, String text) {
        String next = MissingOptions.add(file, text);
        assertNotNull(next);
        int at = 0;
        for (char c : text.toCharArray()) {
            at = next.indexOf(c, at) + 1;
            assertTrue(at > 0, next);
        }
        assertEquals(next, MissingOptions.add(file, next), "a second time changes nothing");
        return next;
    }

    @Test
    void theDefaultsLeaveNothingOut() throws Exception {
        for (String name : ConfigLoader.shippedFiles()) assertEquals(ConfigFolder.shipped(name), MissingOptions.add(name, ConfigFolder.shipped(name)), name);
    }

    @Test
    void anEditedFileKeepsItsValuesCommentsAndOrder() {
        String next = add(FILE, """
                # \uD83C\uDF5E mine
                name: "&6The Baker \uD83C\uDF5E"   # a comment
                health: 60 # low
                mob: husk

                totems: 4      # was 1
                damage: 9
                abilities:
                    # his oven
                    swap_places: { warning: 2s }   # quick
                    dash: {}
                    volley:
                        arrows: 5
                        # more?

                # the end of the abilities
                weapons:
                    roll: { item: "minecraft:bread", lore: [ "a, b" ], reach: 2 }
                    knife:
                        item: "minecraft:iron_sword"
                        lore:
                            - "one"
                            - >-
                              two
                              lines

                    # nothing after this
                defeat: "{scourge} is toast"
                """);
        assertTrue(next.startsWith("# \uD83C\uDF5E mine\nenabled: true "), next);
        assertTrue(next.contains("totems: 4      # was 1\n") && next.contains("health: 60 # low\n") && !next.contains("totems: 1"), next);
        assertTrue(next.contains("\ndamage: 9\nranged-damage: 9 "), next);
        assertTrue(next.contains("    swap_places: { warning: 2s, below-health: 50%, range: 24 }   # quick\n"), next);
        assertTrue(next.contains("    dash: { cooldown: 8s, warning: 0.5s, range: 14, strength: 1, in-water: false }\n"), next);
        assertTrue(next.contains("        arrows: 5\n        spread: 9\n        range: 24\n        # more?\nphases: [] "), next);
        assertTrue(next.contains("    roll: { item: \"minecraft:bread\", lore: [ \"a, b\" ], reach: 2, weight: 1, locked: false, merge: {} }\n"), next);
        assertTrue(next.contains("              lines\n        weight: 1 "), next);
    }

    @Test
    void lineEndsAndTheLastLineAreKept() {
        String next = add(FILE, "name: a\r\nmob: husk\r\nhealth: 5");
        assertEquals(next.chars().filter(c -> c == '\n').count(), next.split("\r\n", -1).length - 1);
        assertTrue(next.contains("\r\ntotems: 1 "), next);
        String flow = add(FILE, "{ mob: husk, health: 5 }\n");
        assertTrue(flow.startsWith("{ mob: husk, health: 5, enabled: true, ") && flow.endsWith(" }\n"), flow);
    }

    @Test
    void whatIsSharedOrBrokenIsNotGuessedAt() {
        String shared = add(FILE, """
                mob: husk
                health: 5
                phases:
                  - below: 100%
                    abilities: &a
                      dash: { range: 9 }
                  - { below: 50%, abilities: *a }
                weapons:
                  one: &w { item: "minecraft:bread", weight: 3 }
                  two: { <<: *w, name: "x" }
                """);
        assertEquals(1, shared.split("in-water", -1).length - 1, shared);
        assertTrue(shared.contains("two: { <<: *w, name: \"x\" }\n"), shared);
        for (String broken : List.of("mob: husk\n", "mob: husk\nhealth: lots\n", "mob: {a\n", "- a\n", "mob: husk\nhealth: 5\ndamage: 1\ndamage: [\n")) {
            assertNull(MissingOptions.add(FILE, broken), broken);
        }
    }

    @Test
    void bountiesAndHardship() {
        assertTrue(add(HardshipLoader.BOUNTIES, "bounties:\n  cull:\n    name: Mine   # yes\n    objective: kill_blighted\n")
                .contains("  cull:\n    enabled: true\n    name: Mine   # yes\n"));
        String states = add(HardshipLoader.HARDSHIP, "states:\n  famine_1: {}\n  famine_2:\n    blighted: 3%\n  blight: { illusioners: 9% }\n");
        assertTrue(states.contains("famine_1: { illusioners: 0% }") && states.contains("    blighted: 3%\n    illusioners: 0%\n") && states.contains("{ illusioners: 9% }"), states);
    }
}
