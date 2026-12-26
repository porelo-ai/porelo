package org.fuin.porelo.containers;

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
record TarEntry(
        String name,
        Kind kind,
        int mode,
        long user,
        long group,
        long size,
        long modified,
        String target) {

    /** What an entry is. */
    enum Kind {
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

    /** The same entry as root's, under another name. */
    TarEntry ofRoot(final String other) {
        return new TarEntry(other, kind, mode, 0, 0, size, modified, target);
    }

    /** A name for a message. */
    static String shown(final String name) {
        return StrictObject.shown(
                new String(name.getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8));
    }
}
