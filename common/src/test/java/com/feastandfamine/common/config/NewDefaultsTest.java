package com.feastandfamine.common.config;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class NewDefaultsTest {

    @Test
    void everyWayOfWritingAFileIsMergedOrLeftAlone() throws Exception {
        for (String name : List.of("hardship.yaml", "loot.yaml", "advanced/bounties.yaml", "advanced/scourges/hollow.yaml", "advanced/scourges/starved.yaml", "advanced/blighted.yaml")) {
            String old, now = ConfigFolder.shipped(name);
            try (var in = getClass().getResourceAsStream("/earlier/1.0-dev.17/" + name)) { old = new String(in.readAllBytes(), StandardCharsets.UTF_8); }
            assertEquals(new org.yaml.snakeyaml.Yaml().<Object>load(now), new org.yaml.snakeyaml.Yaml().load(NewDefaults.merge(old, old, now)), name);
            for (var style : org.yaml.snakeyaml.DumperOptions.FlowStyle.values()) {
                var o = new org.yaml.snakeyaml.DumperOptions();
                o.setDefaultFlowStyle(style);
                o.setIndent(4);
                String mine = new org.yaml.snakeyaml.Yaml(o).dump(new org.yaml.snakeyaml.Yaml().load(old));
                String merged = NewDefaults.merge(mine, old, now);
                assertNotNull(merged, name + " " + style);
                assertEquals(new org.yaml.snakeyaml.Yaml().<Object>load(now), new org.yaml.snakeyaml.Yaml().load(merged), name + " " + style);
            }
            // Each top-level part taken out, and the last line without an end.
            java.util.Map<String, Object> parts = new org.yaml.snakeyaml.Yaml().load(old);
            for (String key : parts.keySet()) {
                java.util.Map<String, Object> less = new java.util.LinkedHashMap<>(parts);
                less.remove(key);
                if (less.isEmpty()) continue;
                String merged = NewDefaults.merge(new org.yaml.snakeyaml.Yaml().dump(less).stripTrailing(), old, now);
                assertNotNull(merged, name + " without " + key);
                assertFalse(new org.yaml.snakeyaml.Yaml().<java.util.Map<String, Object>>load(merged).containsKey(key), key);
            }
        }
        assertNull(NewDefaults.merge("[1]", "a: 1", "a: 2"));
        assertEquals("# x\na: 2 # mine\nb: 3", NewDefaults.merge("# x\na: 1 # mine\nb: 3", "a: 1\nb: 1\n", "a: 2\nb: 2\n"));
    }
}
