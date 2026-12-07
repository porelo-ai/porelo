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
 */
public record UsageDeclaration(List<String> paths, List<UsageRewrite> rewrite) {

    /** The most path suffixes one declaration holds. */
    public static final int MOST_PATHS = 32;

    /** The longest path suffix. */
    public static final int MOST_PATH_LENGTH = 256;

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
        paths = List.copyOf(paths);
        rewrite = List.copyOf(rewrite);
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
