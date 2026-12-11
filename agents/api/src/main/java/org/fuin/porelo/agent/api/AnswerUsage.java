package org.fuin.porelo.agent.api;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.regex.Pattern;
import org.fuin.porelo.wire.varlink.VarlinkNumbers;
import org.jspecify.annotations.Nullable;

/**
 * One answer's usage in porelo's own record; the wire's {@code Usage}.
 *
 * <p>Read by the agent's adapter from what porelo's proxy observed on the wire, so porelo itself
 * knows no provider's format.
 *
 * @param format An opaque name of the answer's format ({@code [A-Za-z0-9._-]{1,64}}), which porelo
 *     writes as it is.
 * @param modelAsked The model the request named, or {@code null}.
 * @param modelAnswered The model the answer named, or {@code null}.
 * @param input Input tokens not read from a cache, or {@code null}.
 * @param cacheRead Input tokens read from a cache, or {@code null}.
 * @param cacheWrite Input tokens written to a cache, or {@code null}.
 * @param output Output tokens, or {@code null}.
 * @param reasoning Reasoning tokens, or {@code null}.
 * @param reported The kinds of count the format carries, a subset of {@link #KINDS} with no
 *     duplicate.
 * @param tools Each tool name called with its count, at least 1; at most {@value #MOST_TOOLS} names
 *     of at most {@value #MOST_TOOL_NAME} characters.
 * @param reportedCost Costs the answer reports by name, as decimal text ({@code
 *     [0-9]+(\.[0-9]+)?}); at most {@value #MOST_COSTS}, each name 1 to {@value #MOST_COST_NAME}
 *     characters without a control character.
 * @param finishReason The answer's own finish reason, or {@code null}; like a model name at most
 *     {@value #MOST_TEXT} characters without a control character.
 * @param complete Whether the format's own end mark was seen.
 * @param error Whether the answer holds an error event or object.
 * @param limitReached {@code true} when the answer says the agent's usage limit for this credential
 *     is reached, classified by the answer's status and error object only, never by generated text;
 *     {@code null} when it says nothing of a limit. Never {@code false}: clearing a limit is
 *     Porelo's, on a positive answer.
 * @param limitResets When the provider says the limit resets, as ISO-8601 UTC ({@code
 *     2026-12-11T06:00:00Z}, fractions of a second allowed, the zone {@code Z} only); {@code null}
 *     when it names none. Only with {@code limitReached}.
 */
public record AnswerUsage(
        String format,
        @Nullable String modelAsked,
        @Nullable String modelAnswered,
        @Nullable Long input,
        @Nullable Long cacheRead,
        @Nullable Long cacheWrite,
        @Nullable Long output,
        @Nullable Long reasoning,
        List<String> reported,
        Map<String, Long> tools,
        Map<String, String> reportedCost,
        @Nullable String finishReason,
        boolean complete,
        boolean error,
        @Nullable Boolean limitReached,
        @Nullable String limitResets) {

    /** The kinds of count, as {@code reported} names them. */
    public static final List<String> KINDS =
            List.of("input", "cacheRead", "cacheWrite", "output", "reasoning");

    /** The most tool names one answer's record holds. */
    public static final int MOST_TOOLS = 256;

    /** The longest tool name. */
    public static final int MOST_TOOL_NAME = 256;

    /** The most costs one answer's record holds. */
    public static final int MOST_COSTS = 64;

    /** The longest cost name. */
    public static final int MOST_COST_NAME = 64;

    /** The longest model name or finish reason. */
    public static final int MOST_TEXT = 256;

    private static final Pattern FORMAT = Pattern.compile("[A-Za-z0-9._-]{1,64}");

    private static final Pattern DECIMAL = Pattern.compile("[0-9]+(\\.[0-9]+)?");

    /**
     * Checks the record and keeps its own copies of the lists and maps.
     *
     * @throws IllegalArgumentException When a count is negative or a part is out of shape.
     */
    public AnswerUsage {
        if (!FORMAT.matcher(format).matches()) {
            throw new IllegalArgumentException(
                    "The usage's format is a name of 1 to 64 letters, digits, '.', '_' or '-'");
        }
        text("model asked", modelAsked);
        text("model answered", modelAnswered);
        text("finish reason", finishReason);
        count("input", input);
        count("cacheRead", cacheRead);
        count("cacheWrite", cacheWrite);
        count("output", output);
        count("reasoning", reasoning);
        for (final String kind : reported) {
            if (!KINDS.contains(kind)) {
                throw new IllegalArgumentException(
                        "The usage reports a kind of count out of " + KINDS);
            }
        }
        if (new LinkedHashSet<>(reported).size() != reported.size()) {
            throw new IllegalArgumentException("The usage names a reported kind twice");
        }
        if (tools.size() > MOST_TOOLS) {
            throw new IllegalArgumentException(
                    "The usage names more than " + MOST_TOOLS + " tools");
        }
        for (final Map.Entry<String, Long> tool : tools.entrySet()) {
            if (tool.getKey().isEmpty()
                    || tool.getKey().length() > MOST_TOOL_NAME
                    || hasControl(tool.getKey())) {
                throw new IllegalArgumentException(
                        "A tool name holds 1 to "
                                + MOST_TOOL_NAME
                                + " characters without a control character");
            }
            if (tool.getValue() < 1) {
                throw new IllegalArgumentException("A tool's call count is at least 1");
            }
        }
        if (reportedCost.size() > MOST_COSTS) {
            throw new IllegalArgumentException(
                    "The usage reports more than " + MOST_COSTS + " costs");
        }
        for (final Map.Entry<String, String> cost : reportedCost.entrySet()) {
            if (cost.getKey().isEmpty()
                    || cost.getKey().length() > MOST_COST_NAME
                    || hasControl(cost.getKey())) {
                throw new IllegalArgumentException(
                        "A cost name holds 1 to "
                                + MOST_COST_NAME
                                + " characters without a control character");
            }
            if (!DECIMAL.matcher(cost.getValue()).matches()) {
                throw new IllegalArgumentException("A reported cost is decimal text");
            }
        }
        if (Boolean.FALSE.equals(limitReached)) {
            throw new IllegalArgumentException(
                    "The usage's limitReached is true or absent, never false");
        }
        if (limitResets != null) {
            if (limitReached == null) {
                throw new IllegalArgumentException(
                        "The usage names limitResets only with limitReached");
            }
            requireUtc(limitResets);
        }
        reported = List.copyOf(reported);
        tools = Map.copyOf(tools);
        reportedCost = Map.copyOf(reportedCost);
    }

    /**
     * Checks a reset time: ISO-8601 in UTC, ending in {@code Z}, as {@link java.time.Instant#parse}
     * reads it.
     *
     * @param value The time.
     * @throws IllegalArgumentException When it is longer than 64 characters, has another zone or
     *     does not parse.
     */
    private static void requireUtc(String value) {
        if (value.length() > 64 || !value.endsWith("Z")) {
            throw new IllegalArgumentException(
                    "The usage's limitResets is an ISO-8601 time in UTC, ending in 'Z'");
        }
        try {
            java.time.Instant.parse(value);
        } catch (java.time.format.DateTimeParseException ex) {
            throw new IllegalArgumentException(
                    "The usage's limitResets is an ISO-8601 time in UTC, ending in 'Z'", ex);
        }
    }

    private static boolean hasControl(String value) {
        return value.chars().anyMatch(c -> c < 0x20 || c == 0x7f);
    }

    private static void text(String name, @Nullable String value) {
        if (value != null && (value.length() > MOST_TEXT || hasControl(value))) {
            throw new IllegalArgumentException(
                    "The usage's "
                            + name
                            + " holds at most "
                            + MOST_TEXT
                            + " characters without a control character");
        }
    }

    private static void count(String name, @Nullable Long value) {
        if (value != null && value < 0) {
            throw new IllegalArgumentException("The usage's " + name + " is negative");
        }
    }

    /**
     * Returns the record as the wire's {@code Usage}; a member that is {@code null} is left out.
     *
     * @return The members, in the IDL's order.
     */
    public Map<String, Object> asMap() {
        final Map<String, Object> map = new LinkedHashMap<>();
        map.put("format", format);
        put(map, "modelAsked", modelAsked);
        put(map, "modelAnswered", modelAnswered);
        put(map, "input", input);
        put(map, "cacheRead", cacheRead);
        put(map, "cacheWrite", cacheWrite);
        put(map, "output", output);
        put(map, "reasoning", reasoning);
        map.put("reported", reported);
        map.put("tools", tools);
        map.put("reportedCost", reportedCost);
        put(map, "finishReason", finishReason);
        map.put("complete", Boolean.valueOf(complete));
        map.put("error", Boolean.valueOf(error));
        put(map, "limitReached", limitReached);
        put(map, "limitResets", limitResets);
        return map;
    }

    private static void put(Map<String, Object> map, String key, @Nullable Object value) {
        if (value != null) {
            map.put(key, value);
        }
    }

    /**
     * Reads the wire's {@code Usage}.
     *
     * @param said The members as they crossed the wire.
     * @return The record.
     * @throws IllegalArgumentException When a member is missing, of another type or out of shape.
     */
    public static AnswerUsage fromMap(Map<?, ?> said) {
        final List<String> reported = new ArrayList<>();
        for (final Object kind : list(said, "reported")) {
            reported.add(text(kind, "reported"));
        }
        final Map<String, Long> tools = new LinkedHashMap<>();
        for (final Map.Entry<?, ?> tool : object(said, "tools").entrySet()) {
            final OptionalLong count = VarlinkNumbers.whole(tool.getValue());
            if (count.isEmpty()) {
                throw new IllegalArgumentException("A tool's call count is a whole number");
            }
            tools.put(text(tool.getKey(), "tools"), Long.valueOf(count.getAsLong()));
        }
        final Map<String, String> costs = new LinkedHashMap<>();
        for (final Map.Entry<?, ?> cost : object(said, "reportedCost").entrySet()) {
            costs.put(text(cost.getKey(), "reportedCost"), text(cost.getValue(), "reportedCost"));
        }
        return new AnswerUsage(
                text(said.get("format"), "format"),
                optionalText(said, "modelAsked"),
                optionalText(said, "modelAnswered"),
                optionalCount(said, "input"),
                optionalCount(said, "cacheRead"),
                optionalCount(said, "cacheWrite"),
                optionalCount(said, "output"),
                optionalCount(said, "reasoning"),
                reported,
                tools,
                costs,
                optionalText(said, "finishReason"),
                flag(said, "complete"),
                flag(said, "error"),
                optionalFlag(said, "limitReached"),
                optionalText(said, "limitResets"));
    }

    private static @Nullable Boolean optionalFlag(Map<?, ?> said, String member) {
        final Object value = said.get(member);
        if (value == null) {
            return null;
        }
        if (value instanceof Boolean flag) {
            return flag;
        }
        throw new IllegalArgumentException("The usage's " + member + " is true or false");
    }

    private static String text(@Nullable Object value, String member) {
        if (value instanceof String text) {
            return text;
        }
        throw new IllegalArgumentException("The usage's " + member + " is text");
    }

    private static @Nullable String optionalText(Map<?, ?> said, String member) {
        final Object value = said.get(member);
        return value == null ? null : text(value, member);
    }

    private static @Nullable Long optionalCount(Map<?, ?> said, String member) {
        final Object value = said.get(member);
        if (value == null) {
            return null;
        }
        final OptionalLong count = VarlinkNumbers.whole(value);
        if (count.isEmpty()) {
            throw new IllegalArgumentException("The usage's " + member + " is a whole number");
        }
        return Long.valueOf(count.getAsLong());
    }

    private static boolean flag(Map<?, ?> said, String member) {
        if (said.get(member) instanceof Boolean value) {
            return value;
        }
        throw new IllegalArgumentException("The usage's " + member + " is true or false");
    }

    private static List<?> list(Map<?, ?> said, String member) {
        if (said.get(member) instanceof List<?> value) {
            return value;
        }
        throw new IllegalArgumentException("The usage's " + member + " is a list");
    }

    private static Map<?, ?> object(Map<?, ?> said, String member) {
        if (said.get(member) instanceof Map<?, ?> value) {
            return value;
        }
        throw new IllegalArgumentException("The usage's " + member + " is an object");
    }
}
