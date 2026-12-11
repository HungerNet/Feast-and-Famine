package com.feastandfamine.common.config;

import java.util.List;

/** A configuration file that cannot be used; {@link #problems()} lists every problem found. */
public final class ConfigException extends Exception {

    private final List<String> problems;

    public ConfigException(String file, List<String> problems) {
        super(file + ": " + String.join("; ", problems));
        this.problems = List.copyOf(problems);
    }

    public ConfigException(String file, String problem) {
        this(file, List.of(problem));
    }

    public List<String> problems() {
        return problems;
    }
}
