package com.feastandfamine.common.config;

import java.util.Locale;
import java.util.OptionalDouble;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The value grammar shared by the runtime and the generator ({@code generator/fafgen/model.py}
 * implements the same rules). Units are always written out so a file reads unambiguously:
 *
 * <ul>
 *   <li>Durations: one or more {@code <number><unit>} parts, units {@code d h m s}:
 *       {@code 90s}, {@code 20m}, {@code 1h 30m}, {@code 1.5h}. A bare number is rejected.</li>
 *   <li>Chances: a percentage with a percent sign, 0 to 100: {@code 6%}, {@code 12.5%}.</li>
 * </ul>
 */
public final class Units {

    private static final Pattern DURATION_PART = Pattern.compile("(\\d+(?:\\.\\d+)?)\\s*([dhms])");
    private static final Pattern DURATION = Pattern.compile("^\\s*(?:\\d+(?:\\.\\d+)?\\s*[dhms]\\s*)+$");
    private static final Pattern PERCENT = Pattern.compile("^\\s*(\\d+(?:\\.\\d+)?)\\s*%\\s*$");

    private Units() {}

    /** Seconds in a duration such as {@code 1h 30m}; empty if it does not follow the grammar. */
    public static OptionalDouble seconds(String text) {
        if (text == null) return OptionalDouble.empty();
        String value = text.toLowerCase(Locale.ROOT);
        if (!DURATION.matcher(value).matches()) return OptionalDouble.empty();
        double total = 0;
        Matcher m = DURATION_PART.matcher(value);
        while (m.find()) {
            double n = Double.parseDouble(m.group(1));
            total += switch (m.group(2)) {
                case "d" -> n * 86_400;
                case "h" -> n * 3_600;
                case "m" -> n * 60;
                default -> n;
            };
        }
        return OptionalDouble.of(total);
    }

    /** A chance such as {@code 6%} as a probability (0.06); empty if it does not follow the grammar. */
    public static OptionalDouble chance(String text) {
        if (text == null) return OptionalDouble.empty();
        Matcher m = PERCENT.matcher(text);
        if (!m.matches()) return OptionalDouble.empty();
        double percent = Double.parseDouble(m.group(1));
        if (percent > 100.0) return OptionalDouble.empty();
        return OptionalDouble.of(percent / 100.0);
    }

    /** Human duration from seconds: {@code 2h 14m}, {@code 6m 30s}, {@code 45s}. */
    public static String describeSeconds(double seconds) {
        long s = Math.max(0, Math.round(seconds));
        long d = s / 86_400, h = (s % 86_400) / 3_600, m = (s % 3_600) / 60, sec = s % 60;
        if (d > 0) return h == 0 ? d + "d" : d + "d " + h + "h";
        if (h > 0) return m == 0 ? h + "h" : h + "h " + m + "m";
        if (m > 0) return sec == 0 ? m + "m" : m + "m " + sec + "s";
        return sec + "s";
    }

    /** A probability as a percentage for admins: {@code 6%}, {@code 12.5%}. */
    public static String describeChance(double probability) {
        double percent = probability * 100.0;
        String text = String.format(Locale.ROOT, "%.2f", percent).replaceAll("\\.?0+$", "");
        return text + "%";
    }
}
