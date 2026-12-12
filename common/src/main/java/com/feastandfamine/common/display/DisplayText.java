package com.feastandfamine.common.display;

import com.feastandfamine.common.config.FafConfig;
import com.feastandfamine.common.config.Phase;
import com.feastandfamine.common.config.StateDefinition;
import com.feastandfamine.common.config.Units;
import com.feastandfamine.common.engine.WorldEngine;
import com.feastandfamine.common.state.WorldState;

import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns messages-file text into display strings: fills {@code {placeholders}} and translates
 * {@code &} colour/format codes to Minecraft's section-sign codes. {@code &&} gives a literal {@code &}.
 *
 * <p>Placeholders: {@code {prefix} {state} {state_plain} {state_id} {stage} {phase} {phase_plain}
 * {phase_id} {age} {player} {previous_state} {phase_message}}. None of them reveals chances,
 * counters or timers.
 */
public final class DisplayText {

    public static final String PHASE_MESSAGE = "phase_message";

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{([a-z_]+)}");
    private static final String CODES = "0123456789abcdefklmnor";

    private DisplayText() {}

    /** Placeholder values for the world now (the current state and phase). */
    public static Map<String, String> values(WorldEngine engine, WorldState previous, String player) {
        return values(engine.config(), engine.currentState(), engine.currentPhaseIndex(), engine.stateAgeTicks(), previous, player);
    }

    public static Map<String, String> values(FafConfig config, WorldState state, int phaseIndex, long ageTicks,
                                             WorldState previous, String player) {
        StateDefinition def = config.state(state);
        Phase phase = def.phase(phaseIndex);
        Map<String, String> values = new HashMap<>();
        values.put("prefix", config.prefix());
        values.put("state", def.coloredName() + "&r");
        values.put("state_plain", def.name());
        values.put("state_id", state.id());
        values.put("stage", Integer.toString(state.famineStage()));
        values.put("phase", def.color() + phase.name() + "&r");
        values.put("phase_plain", phase.name());
        values.put("phase_id", phase.id());
        values.put("age", Units.describeSeconds(ageTicks / 20.0));
        values.put("previous_state", previous == null ? "-" : config.state(previous).coloredName() + "&r");
        values.put("player", player == null ? "" : player);
        return values;
    }

    /**
     * Fills placeholders (unknown ones stay as written) and translates colour codes. Null or
     * empty gives "". {@code {phase_message}} is filled first (without its leading
     * {@code {prefix}}), so the line it inserts may use placeholders too.
     */
    public static String format(String template, Map<String, String> values) {
        if (template == null || template.isEmpty()) return "";
        String text = template;
        String inserted = values.get(PHASE_MESSAGE);
        if (text.contains("{" + PHASE_MESSAGE + "}")) {
            // The inserted line usually starts with {prefix}; inside another line it would be doubled.
            String line = inserted == null ? "" : inserted.replaceFirst("^\\s*\\{prefix}", "");
            text = text.replace("{" + PHASE_MESSAGE + "}", line);
        }
        Matcher m = PLACEHOLDER.matcher(text);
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
