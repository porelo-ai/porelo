package org.fuin.porelo.organization.gittree;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.fuin.porelo.organization.access.ProjectFiles;
import org.fuin.porelo.organization.access.ProjectFiles.Kind;
import org.fuin.porelo.vault.CardException;

/**
 * Reads what {@code git diff} writes of two texts. A line ends at a line feed alone, and a block is
 * read by the numbers of lines its head names, so no line of a text can pass for a head.
 */
final class TextDifferences {

    /** A block's head; git may write a line of the text after it, whatever that holds. */
    private static final Pattern HEAD =
            Pattern.compile(
                    "@@ -[0-9]{1,8}(?:,(?<removed>[0-9]{1,8}))? \\+(?<line>[0-9]{1,8})(?:,(?<added>[0-9]{1,8}))? @@.*",
                    Pattern.DOTALL);

    private TextDifferences() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Returns the blocks git wrote.
     *
     * @param said What it wrote.
     * @return Them, in its order; none when it wrote none.
     * @throws CardException When a block is not whole or anything stands between two.
     */
    static List<ProjectFiles.Block> read(final String said) {
        final List<String> rows = List.of(said.split("\n", -1));
        // The last is what follows the last line's end: nothing.
        final int end = rows.size() - 1;
        int at = 0;
        while (at < end && !rows.get(at).startsWith("@@ ")) {
            at++;
        }
        final List<ProjectFiles.Block> blocks = new ArrayList<>();
        while (at < end) {
            final Matcher head = HEAD.matcher(rows.get(at++));
            if (!head.matches()) {
                throw notWhole();
            }
            int earlier = number(head.group("removed"));
            int later = number(head.group("added"));
            final List<ProjectFiles.Line> lines = new ArrayList<>();
            while (at < end && (earlier > 0 || later > 0 || rows.get(at).startsWith("\\"))) {
                final String row = rows.get(at++);
                final Kind kind = kind(row);
                if (kind == Kind.KEPT || kind == Kind.REMOVED) {
                    earlier--;
                }
                if (kind == Kind.KEPT || kind == Kind.ADDED) {
                    later--;
                }
                lines.add(new ProjectFiles.Line(kind, kind == Kind.NOTE ? row : row.substring(1)));
            }
            if (earlier != 0 || later != 0) {
                throw notWhole();
            }
            // Git names line 0 where the later text is empty.
            blocks.add(
                    new ProjectFiles.Block(
                            Math.max(1, Integer.parseInt(head.group("line"))), lines));
        }
        return blocks;
    }

    /**
     * Checks that the blocks are the whole difference: put into the earlier text, each at its line,
     * they make the later one.
     *
     * @param earlier The earlier text.
     * @param later The later text.
     * @param blocks What was read of their comparison.
     * @throws CardException When they make another text.
     */
    static void check(
            final String earlier, final String later, final List<ProjectFiles.Block> blocks) {
        // Each with its line end, so a last line without one is another than one with it.
        final Iterator<String> rows = List.of(earlier.split("(?<=\n)")).iterator();
        final StringBuilder made = new StringBuilder();
        int line = 1;
        for (final ProjectFiles.Block block : blocks) {
            for (; line < block.line() && rows.hasNext(); line++) {
                made.append(rows.next());
            }
            if (line != block.line()) {
                throw notWhole();
            }
            for (int at = 0; at < block.lines().size(); at++) {
                final ProjectFiles.Line each = block.lines().get(at);
                if (each.kind() == Kind.NOTE) {
                    continue;
                }
                final boolean unended =
                        at + 1 < block.lines().size()
                                && block.lines().get(at + 1).kind() == Kind.NOTE;
                final String row = unended ? each.text() : each.text() + "\n";
                if (each.kind() != Kind.ADDED && !(rows.hasNext() && rows.next().equals(row))) {
                    throw notWhole();
                }
                if (each.kind() != Kind.REMOVED) {
                    made.append(row);
                    line++;
                }
            }
        }
        rows.forEachRemaining(made::append);
        if (!later.contentEquals(made)) {
            throw notWhole();
        }
    }

    /** How many lines a head names: it leaves out a single one. */
    private static int number(final String named) {
        return named == null ? 1 : Integer.parseInt(named);
    }

    private static Kind kind(final String row) {
        return switch (row.isEmpty() ? '?' : row.charAt(0)) {
            case ' ' -> Kind.KEPT;
            case '-' -> Kind.REMOVED;
            case '+' -> Kind.ADDED;
            case '\\' -> Kind.NOTE;
            default -> throw notWhole();
        };
    }

    private static CardException notWhole() {
        return new CardException("git's comparison of the two texts is not whole");
    }
}
