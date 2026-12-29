package org.fuin.porelo.ecosystem.api;

/**
 * One place that asks for a tool, and what it asks.
 *
 * @param value The version or range it asks for, as written where it writes one.
 * @param file Where, as {@link Finding#file} names it.
 * @param line Its line, 0 when the file has no line for it, and always 0 without a file.
 * @param origin Whose file it is.
 */
public record ToolAsk(String value, String file, int line, Finding.Origin origin) {

    /**
     * Constructor.
     *
     * @throws IllegalArgumentException Without a value, or with a file or line no {@link Finding}
     *     may have.
     */
    public ToolAsk {
        if (value.isBlank()) {
            throw new IllegalArgumentException("an ask for a tool needs a value");
        }
        Finding.checkPlace("the ask '" + value + "'", file, line, origin);
    }
}
