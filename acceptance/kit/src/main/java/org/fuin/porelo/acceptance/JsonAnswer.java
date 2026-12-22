package org.fuin.porelo.acceptance;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.UnaryOperator;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.contracts.base.JsonException;
import org.fuin.porelo.machines.Ssh;
import org.jspecify.annotations.Nullable;

/**
 * What a porelo command answered under {@code --json}, read by path.
 *
 * <p><strong>A step that reads a fact about a task or an agent reads it here</strong>, never by
 * cutting a printed column or line: the printed form is for a person and may change its words, a
 * field keeps its name. A path that is not in the answer fails naming the path, the keys present
 * where it failed and the answer itself, so a renamed field is told apart from a wrong value.
 *
 * <p>A path is dot-separated keys with {@code [n]} for an array's entry, such as {@code
 * agents[0].defaultProvider} or {@code repositories.own}; a key holding a dot or a bracket is
 * written {@code ["key"]}. A boolean, a number or null reads as its JSON text ({@code true}, {@code
 * 2}, {@code null}), a string as its value without quotes.
 */
final class JsonAnswer {

    /** How much of an answer a failure shows: enough to see its shape, not a whole listing. */
    static final int SHOWN = 2000;

    private final @Nullable Object tree;
    private final String shown;
    private final String where;
    private final UnaryOperator<String> redact;

    private JsonAnswer(
            @Nullable Object tree, String shown, String where, UnaryOperator<String> redact) {
        this.tree = tree;
        this.shown = shown;
        this.where = where;
        this.redact = redact;
    }

    /**
     * Runs a porelo command, requires it to exit zero and reads its one answer.
     *
     * @param world The scenario, whose machine runs it and whose secrets a failure hides.
     * @param command The command, with {@code --json}.
     * @return The answer.
     * @throws IOException If the machine cannot be reached.
     */
    static JsonAnswer ask(World world, String command) throws IOException {
        final Ssh.Output output = world.run(command);
        if (output.status() != 0) {
            throw new AssertionError(
                    "'"
                            + command
                            + "' exited "
                            + output.status()
                            + ":\n"
                            + cut(world.redact(output.all())));
        }
        return parse(command, output.out(), world::redact);
    }

    /**
     * Reads an answer a command printed.
     *
     * @param what What printed it, as a failure names it.
     * @param out What it printed on standard output.
     * @param redact Hides a secret in what a failure shows.
     * @return The answer.
     */
    static JsonAnswer parse(String what, String out, UnaryOperator<String> redact) {
        final String shown = cut(redact.apply(out));
        try {
            return new JsonAnswer(Json.parseExact(out.strip()), shown, "", redact);
        } catch (JsonException ex) {
            throw new AssertionError(
                    "'"
                            + what
                            + "' did not answer JSON ("
                            + ex.getMessage()
                            + "); it printed:\n"
                            + shown,
                    ex);
        }
    }

    /**
     * Says whether a path is in the answer.
     *
     * @param path The path.
     * @return Whether every step of it is there.
     */
    boolean has(String path) {
        return walk(path, false).isPresent();
    }

    /**
     * Reads the value at a path, failing naming it when it is not there.
     *
     * @param path The path.
     * @return The value, {@code null} for a JSON null.
     */
    @Nullable Object value(String path) {
        return walk(path, true).orElseThrow().value();
    }

    /**
     * Reads the value at a path as the steps compare it.
     *
     * @param path The path.
     * @return A string's value, or any other value's JSON text.
     */
    String text(String path) {
        return text(value(path));
    }

    /**
     * Reads this part of the answer itself as the steps compare it, such as one entry of an array
     * of strings.
     *
     * @return A string's value, or any other value's JSON text.
     */
    String asText() {
        return text(tree);
    }

    /**
     * Reads the part of the answer at a path, to read further from.
     *
     * @param path The path.
     * @return The part, whose failures name their path from the whole answer.
     */
    JsonAnswer at(String path) {
        return new JsonAnswer(value(path), shown, joined(path), redact);
    }

    /**
     * Reads the array at a path as its entries.
     *
     * @param path The path.
     * @return Each entry, to read further from.
     */
    List<JsonAnswer> entries(String path) {
        final @Nullable Object found = value(path);
        if (!(found instanceof List<?> list)) {
            throw failure(path, "names " + kind(found) + ", not an array");
        }
        final List<JsonAnswer> entries = new ArrayList<>(list.size());
        for (int index = 0; index < list.size(); index++) {
            entries.add(
                    new JsonAnswer(
                            list.get(index), shown, joined(path) + "[" + index + "]", redact));
        }
        return entries;
    }

    /**
     * Finds the one entry of an array whose key reads as a value.
     *
     * @param path The array's path.
     * @param key The key each entry is matched by.
     * @param value The value it must read as.
     * @return The entry, or empty when none is.
     */
    Optional<JsonAnswer> entry(String path, String key, String value) {
        for (final JsonAnswer each : entries(path)) {
            if (value.equals(each.text(key))) {
                return Optional.of(each);
            }
        }
        return Optional.empty();
    }

    /**
     * Hides a secret in a value a failure shows.
     *
     * @param text The value.
     * @return It, each secret replaced by its name.
     */
    String redacted(String text) {
        return redact.apply(text);
    }

    /**
     * Shows the answer, cut, for a failure that is not about one path.
     *
     * @return The answer as printed, secrets hidden.
     */
    String shown() {
        return shown;
    }

    /**
     * Writes this part of the answer back as JSON, cut, for a failure that shows one entry.
     *
     * @return The part as JSON.
     */
    String json() {
        return cut(redact.apply(Json.write(tree)));
    }

    /**
     * Makes the failure of a step about a path, with the answer shown.
     *
     * @param path The path, from this part.
     * @param what What is wrong there.
     * @return The failure.
     */
    AssertionError failure(String path, String what) {
        return new AssertionError(
                "the JSON answer's " + joined(path) + " " + what + "; the answer was:\n" + shown);
    }

    /**
     * Says how a value reads when compared: a string by its value, anything else by its JSON text.
     *
     * @param value The value.
     * @return Its text.
     */
    static String text(@Nullable Object value) {
        return value instanceof String string ? string : Json.write(value);
    }

    private String joined(String path) {
        if (where.isEmpty()) {
            return path;
        }
        return path.startsWith("[") ? where + path : where + "." + path;
    }

    /** A value found, which may itself be null. */
    private record Found(@Nullable Object value) {}

    private Optional<Found> walk(String path, boolean required) {
        @Nullable Object current = tree;
        final StringBuilder walked = new StringBuilder();
        for (final Object step : steps(path)) {
            if (step instanceof Integer index) {
                if (!(current instanceof List<?> list)) {
                    return missing(
                            required, path, walked, "is " + kind(current) + ", not an array");
                }
                if (index >= list.size()) {
                    return missing(
                            required,
                            path,
                            walked,
                            "has " + list.size() + " entries, no [" + index + "]");
                }
                current = list.get(index);
                walked.append('[').append(index).append(']');
            } else {
                final String key = (String) step;
                if (!(current instanceof Map<?, ?> map)) {
                    return missing(
                            required, path, walked, "is " + kind(current) + ", not an object");
                }
                if (!map.containsKey(key)) {
                    return missing(required, path, walked, "has the keys " + map.keySet());
                }
                current = map.get(key);
                walked.append(walked.isEmpty() ? "" : ".").append(key);
            }
        }
        return Optional.of(new Found(current));
    }

    private Optional<Found> missing(
            boolean required, String path, CharSequence walked, String there) {
        if (!required) {
            return Optional.empty();
        }
        final String level =
                walked.isEmpty()
                        ? (where.isEmpty() ? "the answer" : where)
                        : joined(walked.toString());
        throw new AssertionError(
                "the JSON answer has no "
                        + joined(path)
                        + ": "
                        + level
                        + " "
                        + there
                        + "; the answer was:\n"
                        + shown);
    }

    /**
     * Splits a path into its keys and indexes.
     *
     * @param path The path.
     * @return Each step: a {@link String} key or an {@link Integer} index.
     */
    static List<Object> steps(String path) {
        final List<Object> steps = new ArrayList<>();
        int at = 0;
        while (at < path.length()) {
            final char here = path.charAt(at);
            if (here == '[') {
                final int close = path.indexOf(']', at);
                if (at + 1 < path.length() && path.charAt(at + 1) == '"') {
                    final int quote = path.indexOf("\"]", at + 2);
                    if (quote < 0) {
                        throw badPath(path, "a [\" is not closed by \"]");
                    }
                    steps.add(path.substring(at + 2, quote));
                    at = quote + 2;
                } else if (close < 0) {
                    throw badPath(path, "a [ is not closed");
                } else {
                    final String index = path.substring(at + 1, close);
                    if (!index.matches("[0-9]+")) {
                        throw badPath(path, "[" + index + "] is no index");
                    }
                    steps.add(Integer.valueOf(index));
                    at = close + 1;
                }
                if (at < path.length() && path.charAt(at) == '.') {
                    at++;
                    if (at == path.length()) {
                        throw badPath(path, "it ends in a dot");
                    }
                } else if (at < path.length() && path.charAt(at) != '[') {
                    throw badPath(path, "a key follows a ] without a dot");
                }
            } else {
                int end = at;
                while (end < path.length() && path.charAt(end) != '.' && path.charAt(end) != '[') {
                    end++;
                }
                if (end == at) {
                    throw badPath(path, "it holds an empty key");
                }
                steps.add(path.substring(at, end));
                at = end;
                if (at < path.length() && path.charAt(at) == '.') {
                    at++;
                    if (at == path.length()) {
                        throw badPath(path, "it ends in a dot");
                    }
                }
            }
        }
        if (steps.isEmpty()) {
            throw badPath(path, "it is empty");
        }
        return steps;
    }

    private static IllegalArgumentException badPath(String path, String why) {
        return new IllegalArgumentException(
                "'"
                        + path
                        + "' is no path: "
                        + why
                        + ". A path is dot-separated keys, [n] for an entry and [\"key\"] for a key"
                        + " holding a dot or a bracket");
    }

    private static String kind(@Nullable Object value) {
        return switch (value) {
            case null -> "null";
            case Map<?, ?> ignored -> "an object";
            case List<?> ignored -> "an array";
            case String ignored -> "a string";
            case Boolean ignored -> "a boolean";
            default -> "a number";
        };
    }

    private static String cut(String text) {
        return text.length() <= SHOWN
                ? text
                : text.substring(0, SHOWN)
                        + "... ("
                        + (text.length() - SHOWN)
                        + " more characters)";
    }
}
