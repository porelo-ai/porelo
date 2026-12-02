package org.fuin.porelo.runtime;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The package mirrors a task image falls back to: the lists this repository's own builds fetch
 * through, taken into the jar as they stand.
 *
 * <p>Public mirrors only, never a server of Porelo's: a task image is built on a person's machine.
 */
final class MirrorLists {

    private static final Pattern LINE =
            Pattern.compile("(https?://[A-Za-z0-9._~:/+-]+)(?:\\s+priority:([0-9]{1,4}))?");

    private MirrorLists() {}

    /**
     * Returns Ubuntu's mirrors.
     *
     * @return The addresses, in the order of their priority.
     */
    static List<String> ubuntu() {
        return read(
                "mirrors/ubuntu.list",
                MirrorLists.class.getResourceAsStream("mirrors/ubuntu.list"));
    }

    /**
     * Returns Debian's mirrors.
     *
     * @return The addresses, in the order of their priority.
     */
    static List<String> debian() {
        return read(
                "mirrors/debian.list",
                MirrorLists.class.getResourceAsStream("mirrors/debian.list"));
    }

    /**
     * Returns the mirrors of Debian's security archive.
     *
     * @return The addresses, in the order of their priority.
     */
    static List<String> debianSecurity() {
        return read(
                "mirrors/debian-security.list",
                MirrorLists.class.getResourceAsStream("mirrors/debian-security.list"));
    }

    /**
     * Reads a list.
     *
     * @param name What it is called, for the message.
     * @param in Its bytes, or {@code null} when there is none.
     * @return The addresses, a line without a priority last.
     */
    static List<String> read(
            String name, java.io.@org.jspecify.annotations.Nullable InputStream in) {
        if (in == null) {
            throw new IllegalStateException(
                    "the mirror list " + name + " is missing from this build");
        }
        final List<Entry> entries = new ArrayList<>();
        try (in) {
            for (final String line :
                    new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().toList()) {
                if (line.isBlank() || line.strip().startsWith("#")) {
                    continue;
                }
                final Matcher matcher = LINE.matcher(line.strip());
                if (!matcher.matches()) {
                    throw new IllegalStateException(
                            "the mirror list "
                                    + name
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
        } catch (final IOException ex) {
            throw new UncheckedIOException("the mirror list " + name + " cannot be read", ex);
        }
        if (entries.isEmpty()) {
            throw new IllegalStateException("the mirror list " + name + " names no mirror");
        }
        return entries.stream()
                .sorted(Comparator.comparingInt(Entry::priority))
                .map(Entry::address)
                .toList();
    }

    private record Entry(String address, int priority) {}
}
