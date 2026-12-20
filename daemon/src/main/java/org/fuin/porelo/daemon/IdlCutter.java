package org.fuin.porelo.daemon;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Cuts an interface description down to the methods a caller may be told about. */
final class IdlCutter {

    private IdlCutter() {}

    /**
     * Returns an interface description with only some of its methods: each other method is dropped
     * with the comment above it, and every type and error is kept, so the rest parses as a whole
     * interface and an error a kept method raises is declared.
     *
     * @param idl The interface description.
     * @param keep The methods to keep, by name without the interface.
     * @return The description cut down.
     */
    static String cut(final String idl, final Set<String> keep) {
        final List<String> lines = idl.lines().toList();
        final StringBuilder kept = new StringBuilder();
        final List<String> comment = new ArrayList<>();
        int i = 0;
        while (i < lines.size()) {
            final String line = lines.get(i);
            if (line.startsWith("#")) {
                comment.add(line);
                i++;
                continue;
            }
            final java.util.regex.Matcher method =
                    java.util.regex.Pattern.compile("^method\\s+([A-Za-z][A-Za-z0-9]*)\\s*\\(")
                            .matcher(line);
            if (method.find()) {
                final int end = endOfMethod(lines, i);
                if (keep.contains(method.group(1))) {
                    comment.forEach(each -> kept.append(each).append('\n'));
                    for (int j = i; j <= end; j++) {
                        kept.append(lines.get(j)).append('\n');
                    }
                }
                comment.clear();
                i = end + 1;
                continue;
            }
            comment.forEach(each -> kept.append(each).append('\n'));
            comment.clear();
            kept.append(line).append('\n');
            i++;
        }
        comment.forEach(each -> kept.append(each).append('\n'));
        // With the comment above each: none is offered through a task's start, so a task is not
        // told of them.
        return kept.toString()
                .replaceAll(
                        "(?m)(?:^  #.*\\R)*^ "
                                + " (?:waitForSignIn|allRepositories|readOnly|stopOnExit|endWithAgent):"
                                + " \\?bool,\\R",
                        "")
                .replaceAll("(?m)(?:^  #.*\\R)*^  given: \\?\\[string\\]string,\\R", "")
                .replaceAll("(?m)(?:^  #.*\\R)*^  conversation: \\?string,\\R", "");
    }

    /**
     * Returns the last line of the method that starts at a line: where its parameters and then its
     * reply have closed, skipping comments, which may hold a bracket of their own.
     */
    private static int endOfMethod(final List<String> lines, final int start) {
        int depth = 0;
        int closed = 0;
        for (int i = start; i < lines.size(); i++) {
            final String line = lines.get(i);
            for (int c = 0; c < line.length(); c++) {
                final char ch = line.charAt(c);
                if (ch == '#') {
                    break;
                }
                if (ch == '(') {
                    depth++;
                } else if (ch == ')') {
                    depth--;
                    if (depth == 0) {
                        closed++;
                    }
                }
            }
            if (closed >= 2 && depth == 0) {
                return i;
            }
        }
        throw new IllegalStateException(
                "The interface description ends inside a method: " + lines.get(start));
    }
}
