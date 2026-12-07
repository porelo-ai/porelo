package org.fuin.porelo.app.task;

import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * One issue and one phase of the project's own workflow a task was started to work on, named by
 * whoever started it and kept as given; a task's whole work is a {@link TaskWorkList}.
 *
 * @param issue The issue, such as {@code ISSUE-1} or a tracker's reference such as {@code
 *     owner/repo#123}; it stands as it is in the trailer a trailer each of the task's commits
 *     carries, in the task's guide and as an option of its gate's process.
 * @param phase A working state of the project's workflow, such as {@code Implementing}; Porelo does
 *     not know the set.
 */
public record TaskWork(String issue, String phase) {

    /** The most characters of a phase. */
    public static final int MOST = 64;

    /** The key of the trailer a task given work has its commits carry. */
    static final String TRAILER_KEY = "Porelo-Issue";

    /** The most characters of an issue. */
    public static final int ISSUE_MOST = org.fuin.porelo.gate.CommitTrailers.MOST;

    /**
     * Reads {@code --work <issue>:<phase>}.
     *
     * @param given The option's value.
     * @return The work, split at its first colon; a value without one has an empty phase, which
     *     {@link #refusal()} refuses.
     */
    public static TaskWork parse(final String given) {
        final int colon = given.indexOf(':');
        return colon < 0
                ? new TaskWork(given, "")
                : new TaskWork(given.substring(0, colon), given.substring(colon + 1));
    }

    /**
     * Says why this work cannot be kept with a task, or {@code null}.
     *
     * @return The refusal, a usage error; {@code null} when both are one line of 1 to {@value
     *     #MOST} characters.
     */
    public @Nullable String refusal() {
        final String issue = issueRefusal(this.issue);
        return issue != null ? issue : refused("phase", phase);
    }

    /**
     * Says why text cannot be a work's issue, or {@code null}: 1 to {@value #ISSUE_MOST} characters
     * of printable ASCII without a space, a colon or a backtick, and not led by {@code -}. It
     * stands as it is in a commit's trailer, a markdown code span and a process's option, where
     * each of those would change what it says.
     *
     * @param issue The issue.
     * @return The refusal, a usage error, or {@code null}.
     */
    public static @Nullable String issueRefusal(final String issue) {
        if (issue.isEmpty()) {
            return "the work's issue is missing; it takes <issue>:<phase>";
        }
        if (issue.length() > ISSUE_MOST) {
            return "the work's issue has " + issue.length() + " characters, at most " + ISSUE_MOST;
        }
        if (issue.chars().anyMatch(c -> c <= ' ' || c > '~' || c == ':' || c == '`')
                || issue.startsWith("-")) {
            return "the work's issue is printable ASCII without a space, ':' or '`', and does not"
                    + " start with '-', such as owner/repo#123";
        }
        return null;
    }

    /**
     * Returns the trailer a task's gate holds its commits to for this work.
     *
     * @return The trailer line.
     */
    public String trailer() {
        return TRAILER_KEY + ": " + issue;
    }

    private static @Nullable String refused(final String what, final String value) {
        if (value.isBlank()) {
            return "the work's " + what + " is missing; it takes <issue>:<phase>";
        }
        if (value.length() > MOST) {
            return "the work's " + what + " has " + value.length() + " characters, at most " + MOST;
        }
        if (value.chars().anyMatch(Character::isISOControl)) {
            return "the work's " + what + " is one line, without control characters";
        }
        return null;
    }

    /**
     * Returns it as it crosses the wire and is stored.
     *
     * @return {@code issue} and {@code phase}.
     */
    public Map<String, Object> asMap() {
        final Map<String, Object> map = new LinkedHashMap<>();
        map.put("issue", issue);
        map.put("phase", phase);
        return map;
    }
}
