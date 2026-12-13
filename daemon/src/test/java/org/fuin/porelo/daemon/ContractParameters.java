package org.fuin.porelo.daemon;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads each method's parameters out of a varlink interface description: name, type text and
 * whether the parameter is optional.
 *
 * <p>Only the parameter list is read; the reply, types and errors are skipped. Comments run from
 * {@code #} to the end of the line anywhere, a parameter list in them included, and are dropped
 * first, so a comment that reads like a method or holds a comma or a parenthesis changes nothing.
 */
final class ContractParameters {

    /** {@code method Name(} at the start of a line, once comments are gone. */
    private static final Pattern METHOD =
            Pattern.compile("(?m)^\\s*method\\s+([A-Za-z][A-Za-z0-9]*)\\s*\\(");

    /** A field name varlink can express. */
    private static final Pattern NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

    private ContractParameters() {}

    /**
     * One parameter of a method.
     *
     * @param name Its name.
     * @param type Its type without a leading {@code ?}, whitespace collapsed: {@code string},
     *     {@code []Thing}, {@code [string]int}, {@code (a, b)}.
     * @param optional Whether the type starts with {@code ?}.
     */
    record Parameter(String name, String type, boolean optional) {}

    /**
     * Reads every method's parameters.
     *
     * @param description The interface description.
     * @return Each method by name, with its parameters in the order written.
     * @throws IllegalArgumentException For a parameter list that cannot be read, naming the method.
     */
    static Map<String, List<Parameter>> read(final String description) {
        final String text = description.replaceAll("#[^\\n]*", "");
        final Map<String, List<Parameter>> methods = new LinkedHashMap<>();
        final Matcher matcher = METHOD.matcher(text);
        while (matcher.find()) {
            final String method = matcher.group(1);
            final int open = matcher.end() - 1;
            final int close = closing(text, open, method);
            if (methods.put(method, parameters(method, text.substring(open + 1, close))) != null) {
                throw new IllegalArgumentException("method " + method + " is declared twice");
            }
        }
        return methods;
    }

    private static int closing(final String text, final int open, final String method) {
        int depth = 0;
        for (int at = open; at < text.length(); at++) {
            final char c = text.charAt(at);
            if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
                if (depth == 0) {
                    return at;
                }
            }
        }
        throw new IllegalArgumentException("method " + method + ": parameter list never closes");
    }

    private static List<Parameter> parameters(final String method, final String list) {
        final List<Parameter> parameters = new ArrayList<>();
        if (list.isBlank()) {
            return parameters;
        }
        for (final String piece : topLevel(list)) {
            final int colon = piece.indexOf(':');
            if (colon < 0) {
                throw new IllegalArgumentException(
                        "method " + method + ": parameter without a type: '" + piece.trim() + "'");
            }
            final String name = piece.substring(0, colon).trim();
            String type = piece.substring(colon + 1).replaceAll("\\s+", " ").trim();
            if (!NAME.matcher(name).matches() || type.isEmpty()) {
                throw new IllegalArgumentException(
                        "method " + method + ": cannot read parameter '" + piece.trim() + "'");
            }
            final boolean optional = type.startsWith("?");
            if (optional) {
                type = type.substring(1).trim();
            }
            parameters.add(new Parameter(name, type, optional));
        }
        return parameters;
    }

    /** Splits a parameter list at the commas outside an inline type's parentheses. */
    private static List<String> topLevel(final String list) {
        final List<String> pieces = new ArrayList<>();
        int depth = 0;
        int start = 0;
        for (int at = 0; at < list.length(); at++) {
            final char c = list.charAt(at);
            if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
            } else if (c == ',' && depth == 0) {
                pieces.add(list.substring(start, at));
                start = at + 1;
            }
        }
        pieces.add(list.substring(start));
        return pieces;
    }
}
