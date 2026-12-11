package com.feastandfamine.common.display;

import com.feastandfamine.common.config.FafConfig;
import com.feastandfamine.common.engine.WorldStateEngine;
import com.feastandfamine.common.state.WorldState;

import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns configured text into display strings: fills {@code {placeholders}} and translates
 * {@code &} colour/format codes to Minecraft's section-sign codes (rendered by the client in
 * literal text components). {@code &&} produces a literal {@code &}.
 */
public final class DisplayText {

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{([a-z_]+)}");
    private static final String CODES = "0123456789abcdefklmnor";

    private DisplayText() {}

    /** Placeholder values for {@code state} (and the transition from {@code previous}, which may be null). */
    public static Map<String, String> values(WorldStateEngine engine, WorldState state, WorldState previous, String player) {
        FafConfig config = engine.config();
        FafConfig.StateSettings settings = config.state(state);
        Map<String, String> values = new HashMap<>();
        values.put("prefix", config.prefix());
        values.put("state", settings.coloredName() + "&r");
        values.put("state_plain", settings.displayName());
        values.put("state_id", state.id());
        values.put("stage", Integer.toString(engine.displayStage(state)));
        values.put("previous_state", previous == null ? "-" : config.state(previous).coloredName() + "&r");
        values.put("player", player == null ? "" : player);
        long ticks = engine.ticksUntilNextRoll();
        values.put("next_roll", ticks < 0 ? "-" : Long.toString((ticks + 1199) / 1200));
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
        return colorize(sb.toString());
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

    /** Text without colour codes (for logs and the console). */
    public static String strip(String text) {
        return text.replaceAll("§[0-9a-fk-or]", "");
    }
}
