package org.fuin.porelo.packagecheck;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The package mirrors the checks may use, read from the lists this repository shares with its other
 * workflows, so no mirror is named in code.
 *
 * @param ubuntu the Ubuntu archives, best first
 * @param debian the Debian archives, best first
 * @param debianSecurity the Debian security archives, best first
 */
record Mirrors(List<String> ubuntu, List<String> debian, List<String> debianSecurity) {

    /** Where the lists lie, under the repository root. */
    static final String DIRECTORY = ".github/actions/porelo-fetch/mirrors";

    private static final Pattern LINE =
            Pattern.compile("(https?://[A-Za-z0-9._~:/+-]+)(?:\\s+priority:(\\d{1,9}))?");

    /**
     * Reads the three lists for this machine, whose architecture podman's containers have too.
     *
     * @param root the repository root
     * @return the mirrors
     * @throws IllegalStateException naming the file that is missing, empty or malformed
     */
    static Mirrors read(final Path root) {
        return read(root, System.getProperty("os.arch"));
    }

    /**
     * Reads the three lists for an architecture. Ubuntu keeps arm64 in an archive of its own, which
     * its list for x86-64 does not name; Debian's archives hold both.
     *
     * @param root the repository root
     * @param architecture the architecture, as Java names it
     * @return the mirrors
     * @throws IllegalStateException naming the architecture no list serves, or the file that is
     *     missing, empty or malformed
     */
    static Mirrors read(final Path root, final String architecture) {
        final Path directory = root.resolve(DIRECTORY);
        final String ubuntu =
                switch (architecture) {
                    case "amd64", "x86_64" -> "ubuntu.list";
                    case "aarch64" -> "ubuntu-arm64.list";
                    default ->
                            throw new IllegalStateException(
                                    "no mirror list serves the architecture " + architecture);
                };
        return new Mirrors(
                list(directory.resolve(ubuntu)),
                list(directory.resolve("debian.list")),
                list(directory.resolve("debian-security.list")));
    }

    /**
     * Reads one list: an address, a tab and {@code priority:<n>} per line, lowest number first.
     *
     * @param file the list
     * @return its addresses in priority order; lines of equal priority keep the file's order
     */
    static List<String> list(final Path file) {
        final List<String> lines;
        try {
            lines = Files.readAllLines(file);
        } catch (IOException ex) {
            throw new UncheckedIOException(
                    "the mirror list " + file.getFileName() + " cannot be read: " + ex.getMessage(),
                    ex);
        }
        final List<Entry> entries = new ArrayList<>();
        for (final String line : lines) {
            if (line.isBlank() || line.strip().startsWith("#")) {
                continue;
            }
            final Matcher matcher = LINE.matcher(line.strip());
            if (!matcher.matches()) {
                throw new IllegalStateException(
                        "the mirror list "
                                + file.getFileName()
                                + " has a line that is no http(s) address: '"
                                + line
                                + "'");
            }
            final String priority = matcher.group(2);
            entries.add(
                    new Entry(
                            matcher.group(1),
                            priority == null ? Integer.MAX_VALUE : Integer.parseInt(priority)));
        }
        if (entries.isEmpty()) {
            throw new IllegalStateException(
                    "the mirror list " + file.getFileName() + " names no mirror");
        }
        return entries.stream()
                .sorted(Comparator.comparingInt(Entry::priority))
                .map(Entry::address)
                .toList();
    }

    /**
     * The security mirror that goes with the Debian mirror at a position.
     *
     * @param index the position in {@link #debian()}
     * @return the security mirror at that position, or the last one when the list is shorter
     */
    String security(final int index) {
        return debianSecurity.get(Math.min(index, debianSecurity.size() - 1));
    }

    private record Entry(String address, int priority) {}
}
