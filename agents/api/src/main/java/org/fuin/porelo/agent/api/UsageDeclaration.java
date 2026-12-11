package org.fuin.porelo.agent.api;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Which requests porelo observes and reads whole, and the rewrites that ask a stream for its usage.
 *
 * <p>Declared statically in the agent's definition and read once at the task's start: the rewrite
 * happens on the request path, where no call to the adapter fits. What an answer's usage is stays
 * the adapter's, through {@link Agent#readUsage}.
 *
 * @param paths Path suffixes, compared with the request target's path, its query left out; each
 *     starts with {@code /} or {@code :}, at most {@value #MOST_PATHS}, no duplicate.
 * @param rewrite The rewrites; empty for none. Each names one of {@code paths}.
 * @param headers The response headers {@link Agent#readUsage} receives, by name, kept in lower
 *     case; empty for none. At most {@value #MOST_HEADERS}, each a header name (letters, digits and
 *     {@code !#$%&'*+-.^_`|~}, at most {@value #MOST_HEADER_NAME} characters), no duplicate. A name
 *     that can carry a credential or a session is refused: {@code authorization}, {@code
 *     proxy-authorization}, {@code cookie}, {@code set-cookie}, {@code x-api-key} and any name
 *     ending in {@code -key} or {@code -token}, so a limit's status or reset is all an agent can
 *     declare.
 */
public record UsageDeclaration(
        List<String> paths, List<UsageRewrite> rewrite, List<String> headers) {

    /** The most path suffixes one declaration holds. */
    public static final int MOST_PATHS = 32;

    /** The longest path suffix. */
    public static final int MOST_PATH_LENGTH = 256;

    /** The most response headers one declaration names. */
    public static final int MOST_HEADERS = 16;

    /** The longest header name. */
    public static final int MOST_HEADER_NAME = 128;

    /** The header names that can carry a credential or a session, which no agent declares. */
    public static final List<String> REFUSED_HEADERS =
            List.of("authorization", "proxy-authorization", "cookie", "set-cookie", "x-api-key");

    private static final java.util.regex.Pattern HEADER_NAME =
            java.util.regex.Pattern.compile("[A-Za-z0-9!#$%&'*+.^_`|~-]+");

    /**
     * Checks the declaration and keeps its own copies of the lists.
     *
     * @throws AgentException When a path or a rewrite is out of the shape above.
     */
    public UsageDeclaration {
        if (paths.size() > MOST_PATHS) {
            throw new AgentException("A usage declaration holds at most " + MOST_PATHS + " paths");
        }
        final Set<String> seen = new HashSet<>();
        for (final String path : paths) {
            requirePathSuffix(path);
            if (!seen.add(path)) {
                throw new AgentException("A usage declaration names the path '" + path + "' twice");
            }
        }
        for (final UsageRewrite each : rewrite) {
            if (!seen.contains(each.pathSuffix())) {
                throw new AgentException(
                        "A usage rewrite names '"
                                + each.pathSuffix()
                                + "', which is none of the declared paths");
            }
        }
        if (headers.size() > MOST_HEADERS) {
            throw new AgentException(
                    "A usage declaration names at most " + MOST_HEADERS + " headers");
        }
        final List<String> names = new java.util.ArrayList<>();
        for (final String header : headers) {
            final String name = header.toLowerCase(java.util.Locale.ROOT);
            requireHeader(name);
            if (names.contains(name)) {
                throw new AgentException(
                        "A usage declaration names the header '" + name + "' twice");
            }
            names.add(name);
        }
        paths = List.copyOf(paths);
        rewrite = List.copyOf(rewrite);
        headers = List.copyOf(names);
    }

    /**
     * Checks one header name, already in lower case.
     *
     * @param name The name.
     * @throws AgentException When it is no header name, is too long, or can carry a credential or a
     *     session.
     */
    static void requireHeader(String name) {
        if (name.length() > MOST_HEADER_NAME || !HEADER_NAME.matcher(name).matches()) {
            throw new AgentException(
                    "A usage header is a header name of 1 to " + MOST_HEADER_NAME + " characters");
        }
        if (REFUSED_HEADERS.contains(name) || name.endsWith("-key") || name.endsWith("-token")) {
            throw new AgentException(
                    "A usage declaration cannot name the header '"
                            + name
                            + "': it can carry a credential or a session");
        }
    }

    /**
     * Checks one path suffix.
     *
     * @param suffix The suffix.
     * @throws AgentException When it does not start with {@code /} or {@code :}, is longer than
     *     {@value #MOST_PATH_LENGTH}, or holds a blank, a control character, {@code ?} or {@code
     *     #}.
     */
    static void requirePathSuffix(String suffix) {
        if (suffix.isEmpty()
                || suffix.length() > MOST_PATH_LENGTH
                || suffix.charAt(0) != '/' && suffix.charAt(0) != ':'
                || suffix.chars().anyMatch(c -> c <= 0x20 || c == 0x7f || c == '?' || c == '#')) {
            throw new AgentException(
                    "A usage path suffix starts with '/' or ':', holds no blank, control character,"
                            + " '?' or '#', and is 1 to "
                            + MOST_PATH_LENGTH
                            + " characters long");
        }
    }
}
