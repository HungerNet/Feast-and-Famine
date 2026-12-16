package com.feastandfamine.common.display;

import com.feastandfamine.common.config.FafConfig;
import com.feastandfamine.common.config.StateDefinition;
import com.feastandfamine.common.config.Tier;
import com.feastandfamine.common.config.Units;
import com.feastandfamine.common.engine.WorldEngine;
import com.feastandfamine.common.state.WorldState;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns message text into display strings: fills {@code {placeholders}} and translates
 * {@code &} colour/format codes to Minecraft's section-sign codes. {@code &&} gives a literal {@code &}.
 *
 * <p>Placeholders: {@code {prefix} {state} {state_plain} {state_id} {stage} {tier} {tier_plain}
 * {tier_id} {age} {player} {previous_state}}. The tier placeholders are empty for states without
 * tiers. None of them reveals chances, counters or timers.
 */
public final class DisplayText {

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{([a-z_]+)}");
    private static final String CODES = "0123456789abcdefklmnor";

    private DisplayText() {}

    /** Placeholder values for the world now (the current state and tier). */
    public static Map<String, String> values(WorldEngine engine, WorldState previous, String player) {
        return values(engine.config(), engine.currentState(), engine.stateAgeTicks(), previous, player);
    }

    /** Placeholder values for {@code state} after it has lasted {@code ageTicks} (its tier follows its age). */
    public static Map<String, String> values(FafConfig config, WorldState state, long ageTicks,
                                             WorldState previous, String player) {
        StateDefinition def = config.state(state);
        Optional<Tier> tier = config.tier(state, ageTicks);
        Map<String, String> values = new HashMap<>();
        values.put("prefix", config.prefix());
        values.put("state", def.coloredName() + "&r");
        values.put("state_plain", def.name());
        values.put("state_id", state.id());
        values.put("stage", Integer.toString(state.famineStage()));
        values.put("tier", tier.map(t -> t.coloredName() + "&r").orElse(""));
        values.put("tier_plain", tier.map(Tier::name).orElse(""));
        values.put("tier_id", tier.map(Tier::id).orElse(""));
        values.put("age", Units.describeSeconds(ageTicks / 20.0));
        values.put("previous_state", previous == null ? "-" : config.state(previous).coloredName() + "&r");
        values.put("player", player == null ? "" : player);
        return values;
    }

    /** Fills placeholders (unknown ones stay as written) and translates colour codes. Null or empty gives "". */
    public static String format(String template, Map<String, String> values) {
        if (template == null || template.isEmpty()) return "";
        Matcher m = PLACEHOLDER.matcher(template);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String value = values.get(m.group(1));
            m.appendReplacement(sb, Matcher.quoteReplacement(value != null ? value : m.group()));
        }
        m.appendTail(sb);
        return colorize(sb.toString()).strip();
    }

    /** Text for outside the game (webhooks, logs): no prefix, no player, no colour codes. */
    public static String plain(String template, Map<String, String> values) {
        Map<String, String> copy = new HashMap<>(values);
        copy.put("prefix", "");
        copy.put("player", "");
        return strip(format(template, copy)).strip();
    }

    public static String colorize(String text) {
        StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '&' && i + 1 < text.length()) {
                char next = text.charAt(i + 1);
                if (next == '&') {
                    out.append('&');
                    i++;
                    continue;
                }
                if (CODES.indexOf(Character.toLowerCase(next)) >= 0) {
                    out.append('§').append(Character.toLowerCase(next));
                    i++;
                    continue;
                }
            }
            out.append(c);
        }
        return out.toString();
    }

    /** Text without colour codes. */
    public static String strip(String text) {
        return text.replaceAll("§[0-9a-fk-or]", "");
    }
}
