package org.fuin.porelo.core.archive;

import java.nio.charset.StandardCharsets;

/**
 * The head of one entry of an archive. Its texts hold one character for each byte, since a file's
 * name is bytes and need not be text of any encoding.
 *
 * @param name Its name, without a slash at its end.
 * @param kind What it is.
 * @param mode Its rights, the lowest twelve bits alone.
 * @param user The number of its owner.
 * @param group The number of its group.
 * @param size How many bytes of content follow, 0 for all but a file.
 * @param modified When it was changed, in seconds since 1970.
 * @param target Where a link leads, empty for all but a link.
 */
public record TarEntry(
        String name,
        Kind kind,
        int mode,
        long user,
        long group,
        long size,
        long modified,
        String target) {

    /** What an entry is. */
    public enum Kind {
        /** A plain file. */
        FILE,
        /** A folder. */
        FOLDER,
        /** A symbolic link. */
        LINK,
        /** A second name of a file that the archive has already. */
        HARD_LINK,
        /** A device or a fifo. */
        OTHER
    }

    /**
     * Returns the same entry as root's, under another name.
     *
     * @param other The name.
     * @return The entry.
     */
    public TarEntry ofRoot(final String other) {
        return new TarEntry(other, kind, mode, 0, 0, size, modified, target);
    }

    /**
     * Returns a name for a message, cut and without control characters.
     *
     * @param name The name, one character for each byte.
     * @return What is shown of it.
     */
    public static String shown(final String name) {
        final String plain =
                new String(name.getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8)
                        .replaceAll("\\p{Cntrl}", "?");
        return plain.length() > 200 ? plain.substring(0, 200) + "..." : plain;
    }
}
