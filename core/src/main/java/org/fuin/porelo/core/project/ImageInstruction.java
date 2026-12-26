package org.fuin.porelo.core.project;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * One instruction among Containerfile lines: what a check of the lines and a reader of the images
 * they name both go by, so neither takes text a line only prints for an instruction.
 *
 * @param line Index of the line it begins on.
 * @param text The instruction with the lines it continues on, as one line without their comments.
 */
public record ImageInstruction(int line, String text) {

    /** A quoted string that does not name a here-document's end, as {@code echo '<<EOF'} does. */
    private static final Pattern QUOTED = Pattern.compile("(?<!<<)(?<!<<-)(['\"])(?:(?!\\1).)*\\1");

    private static final Pattern HEREDOC = Pattern.compile("<<-?\\s*[\"']?([A-Za-z_][\\w]*)[\"']?");

    /**
     * Reads the instructions of some lines: a comment, an empty line and the text of a {@code
     * RUN}'s here-document are none.
     *
     * @param lines The lines.
     * @return Their instructions, in order.
     */
    public static List<ImageInstruction> of(final List<String> lines) {
        final List<ImageInstruction> found = new ArrayList<>();
        final StringBuilder text = new StringBuilder();
        int start = 0;
        boolean continued = false;
        @Nullable String heredoc = null;
        for (int index = 0; index < lines.size(); index++) {
            final String line = lines.get(index).strip();
            if (heredoc != null) {
                if (line.equals(heredoc)) {
                    heredoc = null;
                }
                continue;
            }
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            if (!continued) {
                if (!text.isEmpty()) {
                    found.add(new ImageInstruction(start, text.toString().strip()));
                    text.setLength(0);
                }
                start = index;
                final Matcher here = HEREDOC.matcher(QUOTED.matcher(line).replaceAll(""));
                if (line.split("\\s+", 2)[0].equalsIgnoreCase("RUN") && here.find()) {
                    heredoc = here.group(1);
                }
            }
            continued = line.endsWith("\\");
            text.append(continued ? line.substring(0, line.length() - 1) : line).append(' ');
        }
        if (!text.isEmpty()) {
            found.add(new ImageInstruction(start, text.toString().strip()));
        }
        return found;
    }
}
