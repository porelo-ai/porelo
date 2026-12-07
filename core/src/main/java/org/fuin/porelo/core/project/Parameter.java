package org.fuin.porelo.core.project;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import org.jspecify.annotations.Nullable;

/**
 * A value a task of a project may be started with, as the project declares it.
 *
 * @param name The name a start hands it in by: letters, digits and hyphens.
 * @param description For people.
 * @param list Whether it takes 1 to {@link #MOST} values rather than exactly one.
 * @param values The values allowed, or {@code null} when a pattern or anything goes.
 * @param pattern The regular expression the whole value must match, or {@code null}.
 * @param defaultValues The values when none are handed in, or {@code null}; exactly one unless it
 *     is a list.
 * @param required Whether a start without it is refused.
 * @param env The variable the task sees it in, and the caller's shell is read from; {@code null}
 *     keeps it out of the task.
 */
public record Parameter(
        String name,
        String description,
        boolean list,
        @Nullable List<String> values,
        @Nullable String pattern,
        @Nullable List<String> defaultValues,
        boolean required,
        @Nullable String env) {

    /** What a declaration's {@code env} says to keep a value out of the task. */
    public static final String NO_ENV = "none";

    /** The most values a list parameter takes. */
    public static final int MOST = 16;

    /** What a parameter's name looks like. */
    public static final String NAME = "[A-Za-z0-9][A-Za-z0-9-]{0,62}";

    /**
     * Constructor with checks.
     *
     * @param name The name.
     * @param description For people.
     * @param list Whether it takes a list of values.
     * @param values The values allowed, or {@code null}.
     * @param pattern The pattern, or {@code null}.
     * @param defaultValues The default, or {@code null}.
     * @param required Whether it is required.
     * @param env The variable, or {@code null} for none.
     */
    public Parameter {
        if (!name.matches(NAME)) {
            throw new ProjectException(
                    "'parameters." + name + "' is no parameter name: letters, digits and hyphens");
        }
        if (values != null && pattern != null) {
            throw new ProjectException(
                    "'parameters." + name + "' names both 'values' and 'pattern'; say one");
        }
        if (values != null) {
            values = List.copyOf(values);
            if (values.isEmpty()) {
                throw new ProjectException("'parameters." + name + ".values' names no value");
            }
        }
        if (pattern != null) {
            try {
                Pattern.compile(pattern);
            } catch (PatternSyntaxException ex) {
                throw new ProjectException(
                        "'parameters." + name + ".pattern' is no regular expression: " + pattern,
                        ex);
            }
        }
        if (env != null
                && (!env.matches("[A-Za-z_][A-Za-z0-9_]{0,63}")
                        || TaskVariables.reserved(env) && !env.startsWith("PORELO_PARAM_"))) {
            // Porelo sets these in every task; a value under one of them would decide where the
            // task's tools and its own token are found.
            throw new ProjectException(
                    "'parameters."
                            + name
                            + ".env' cannot be '"
                            + env
                            + "': a variable name Porelo does not set itself, or 'none'");
        }
        if (defaultValues != null) {
            defaultValues = List.copyOf(defaultValues);
            if (listRefusal(name, list, values, pattern, defaultValues) != null) {
                throw new ProjectException(
                        "'parameters." + name + ".default' is not allowed by its own declaration");
            }
        }
    }

    /**
     * Returns the variable a value is set in by default, when its declaration names none.
     *
     * @param name The parameter's name.
     * @return {@code PORELO_PARAM_<NAME>}.
     */
    public static String defaultEnv(String name) {
        return "PORELO_PARAM_" + name.toUpperCase(Locale.ROOT).replace('-', '_');
    }

    /**
     * Says why a value is not allowed, or nothing when it is.
     *
     * @param value The value.
     * @return The reason, or {@code null}.
     */
    public @Nullable String refusal(String value) {
        return refusal(name, values, pattern, value);
    }

    /**
     * Says why the values given for it are not allowed, or nothing when they are.
     *
     * @param given The values, in the order given.
     * @return The reason, or {@code null}.
     */
    public @Nullable String refusal(List<String> given) {
        return listRefusal(name, list, values, pattern, given);
    }

    private static @Nullable String listRefusal(
            String name,
            boolean list,
            @Nullable List<String> values,
            @Nullable String pattern,
            List<String> given) {
        if (given.isEmpty()) {
            return "'" + name + "' has no value";
        }
        if (!list && given.size() > 1) {
            return "'" + name + "' is no list and takes one value";
        }
        if (given.size() > MOST) {
            return "'" + name + "' takes at most " + MOST + " values";
        }
        final java.util.Set<String> seen = new java.util.HashSet<>();
        for (final String value : given) {
            if (!seen.add(value)) {
                return "'" + name + "' names '" + value.replaceAll("\\p{Cntrl}", "?") + "' twice";
            }
            final String refusal = refusal(name, values, pattern, value);
            if (refusal != null) {
                return refusal;
            }
        }
        return null;
    }

    private static @Nullable String refusal(
            String name, @Nullable List<String> values, @Nullable String pattern, String value) {
        if (value.chars().anyMatch(character -> character < 0x20 || character == 0x7f)) {
            return "'" + name + "' holds a control character";
        }
        if (values != null && !values.contains(value)) {
            return "'" + name + "' is '" + value + "', and its declaration allows " + values;
        }
        if (pattern != null && !Pattern.matches(pattern, value)) {
            return "'" + name + "' is '" + value + "', and its declaration allows only " + pattern;
        }
        return null;
    }
}
