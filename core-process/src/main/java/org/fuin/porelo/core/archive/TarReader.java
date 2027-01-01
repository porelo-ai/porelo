package org.fuin.porelo.core.archive;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Reads an archive as a stream, one entry after the other, and takes it only in one meaning: what
 * it does not know, or what says the same thing twice, is refused. It opens nothing and keeps no
 * more than the head of one entry.
 */
public final class TarReader {

    /** How many bytes an archive is made of at a time. */
    public static final int BLOCK = 512;

    /** The most bytes the long names and extensions of one entry may take together. */
    private static final int LARGEST_HEAD = 1 << 20;

    /** The most bytes that may follow the archive's end, which fill up its last record. */
    private static final int LONGEST_FILLING = 1 << 20;

    private static final Pattern NUMBER = Pattern.compile("[0-9]{1,18}");

    private static final Pattern TIME = Pattern.compile("-?[0-9]{1,18}(\\.[0-9]*)?");

    /** Says nothing of an entry that is passed on: other times, and an owner, which is given. */
    private static final Set<String> DROPPED =
            Set.of(
                    "atime",
                    "ctime",
                    "uid",
                    "gid",
                    "uname",
                    "gname",
                    "comment",
                    "LIBARCHIVE.creationtime");

    private static final Map<String, String> COMPRESSED =
            Map.of("1f8b", "gzip", "425a68", "bzip2", "fd377a58", "xz", "28b52ffd", "zstd");

    private final InputStream in;

    private final byte[] block = new byte[BLOCK];

    private boolean first = true;

    /** How much of the entry's content is not read yet, and how much fills its last block. */
    private long left;

    private int filling;

    /** What stands before an entry and is about it. */
    private static final class Before {

        private int read;

        private @Nullable String name;

        private @Nullable String target;

        private @Nullable Long size;

        private @Nullable Long modified;

        private boolean any;
    }

    /** Whether what a file has beside its content is passed over, as nothing is made of it. */
    private final boolean contentAlone;

    /** The most bytes one long name or one block of extensions may take. */
    private final int largestExtension;

    /** The kind of the last entry, as the archive says it. */
    private char type;

    /**
     * Constructor for an archive whose every entry is taken with all that is said of it.
     *
     * @param in The archive.
     */
    public TarReader(final InputStream in) {
        this(in, false);
    }

    /**
     * Constructor with all data.
     *
     * @param in The archive.
     * @param contentAlone Whether the attributes a file system keeps beside a file are passed over
     *     rather than refused: only for who takes the content and nothing else.
     */
    public TarReader(final InputStream in, final boolean contentAlone) {
        this(in, contentAlone, LARGEST_HEAD);
    }

    /**
     * Constructor with a smaller bound of what may stand before an entry.
     *
     * @param in The archive.
     * @param largestExtension The most bytes one long name or one block of extensions may take.
     */
    public TarReader(final InputStream in, final int largestExtension) {
        this(in, false, largestExtension);
    }

    private TarReader(
            final InputStream in, final boolean contentAlone, final int largestExtension) {
        this.in = in;
        this.contentAlone = contentAlone;
        this.largestExtension = largestExtension;
    }

    /**
     * Tells whether the last entry is a pipe.
     *
     * @return Whether it is.
     */
    public boolean pipe() {
        return type == '6';
    }

    private static ArchiveRefused refused(final String why) {
        return ArchiveRefused.of(why);
    }

    /**
     * Goes on to the next entry, past what is unread of the last one.
     *
     * @return It, or {@code null} after the last one.
     * @throws ArchiveRefused When the archive is not one this reads.
     * @throws IOException When it does not arrive.
     */
    public @Nullable TarEntry next() throws IOException {
        pass(left + filling);
        left = 0;
        filling = 0;
        final Before before = new Before();
        while (true) {
            block();
            if (empty()) {
                if (before.any) {
                    throw refused("it ends within an entry");
                }
                end();
                return null;
            }
            requireHead();
            type = (char) (block[156] & 0xff);
            final long size = number(124, 12, "size");
            switch (type) {
                case 'L' -> before.name = once(before.name, plain(content(size, before)));
                case 'K' -> before.target = once(before.target, plain(content(size, before)));
                case 'x' -> extended(content(size, before), before);
                case 'g' -> extended(content(size, before), null);
                default -> {
                    return entry(type, size, before);
                }
            }
            before.any = true;
        }
    }

    private TarEntry entry(final char type, final long size, final Before before) {
        String name = before.name == null ? named() : before.name;
        final TarEntry.Kind kind =
                switch (type) {
                    case '0', '\0' ->
                            // The oldest archives tell a folder by its name alone.
                            name.endsWith("/") ? TarEntry.Kind.FOLDER : TarEntry.Kind.FILE;
                    case '5' -> TarEntry.Kind.FOLDER;
                    case '2' -> TarEntry.Kind.LINK;
                    case '1' -> TarEntry.Kind.HARD_LINK;
                    case '3', '4', '6' -> TarEntry.Kind.OTHER;
                    default ->
                            throw ArchiveRefused.naming(
                                    TarEntry.shown(name) + " is of a kind that is not read here",
                                    "an entry is of a kind that is not read here");
                };
        while (name.length() > 1 && name.endsWith("/")) {
            name = name.substring(0, name.length() - 1);
        }
        final boolean link = kind == TarEntry.Kind.LINK || kind == TarEntry.Kind.HARD_LINK;
        // A link's size is its file's, and nothing follows it.
        final long content = link ? 0 : before.size == null ? size : before.size;
        if (content < 0 || kind != TarEntry.Kind.FILE && content != 0) {
            throw ArchiveRefused.naming(
                    TarEntry.shown(name) + " has a size it cannot have",
                    "an entry has a size it cannot have");
        }
        left = content;
        filling = filling(content);
        return new TarEntry(
                name,
                kind,
                (int) (number(100, 8, "mode") & 07777),
                Math.max(0, number(108, 8, "owner")),
                Math.max(0, number(116, 8, "group")),
                content,
                Math.max(0, before.modified == null ? number(136, 12, "time") : before.modified),
                !link ? "" : before.target == null ? text(157, 100) : before.target);
    }

    private static int filling(final long size) {
        return (int) ((BLOCK - size % BLOCK) % BLOCK);
    }

    /**
     * Reads of the content of the entry.
     *
     * @param buffer Takes them.
     * @return How many bytes, or -1 at its end.
     * @throws ArchiveRefused When the archive ends within it.
     * @throws IOException When it does not arrive.
     */
    public int read(final byte[] buffer) throws IOException {
        if (left == 0) {
            return -1;
        }
        final int read = in.read(buffer, 0, (int) Math.min(left, buffer.length));
        if (read < 0) {
            throw early();
        }
        left -= read;
        return read;
    }

    private static ArchiveRefused early() {
        return ArchiveRefused.early();
    }

    private void block() throws IOException {
        final int read = in.readNBytes(block, 0, BLOCK);
        if (first) {
            first = false;
            requirePlain();
        }
        if (read < BLOCK) {
            throw early();
        }
    }

    private void requirePlain() {
        final String begin = HexFormat.of().formatHex(block, 0, 4);
        COMPRESSED.forEach(
                (magic, name) -> {
                    if (begin.startsWith(magic)) {
                        throw refused(
                                "it is compressed with " + name + ", and only a plain one is read");
                    }
                });
    }

    private boolean empty() {
        for (final byte each : block) {
            if (each != 0) {
                return false;
            }
        }
        return true;
    }

    private void requireHead() {
        long sum = 0;
        for (int i = 0; i < BLOCK; i++) {
            sum += i >= 148 && i < 156 ? ' ' : block[i] & 0xff;
        }
        if (sum != number(148, 8, "sum")) {
            throw refused("the head of an entry is damaged");
        }
        final String form = bytes(257, 8);
        if (!"ustar\00000".equals(form) && !"ustar  \0".equals(form)) {
            throw refused("it is of a form that is not read here");
        }
    }

    /** The archive ends with one empty block, and only empty ones may follow. */
    private void end() throws IOException {
        final byte[] buffer = new byte[4096];
        int all = 0;
        int read;
        while ((read = in.read(buffer)) >= 0) {
            all += read;
            if (all > LONGEST_FILLING) {
                throw refused("too much follows its end");
            }
            for (int i = 0; i < read; i++) {
                if (buffer[i] != 0) {
                    throw refused("something follows its end");
                }
            }
        }
    }

    private void pass(final long length) throws IOException {
        try {
            in.skipNBytes(length);
        } catch (java.io.EOFException ex) {
            throw early();
        }
    }

    private byte[] content(final long size, final Before before) throws IOException {
        // Its own head and what fills it up count too, so that empty ones do not go on for ever.
        final long all = BLOCK + size + filling(size);
        if (size < 0 || size > LARGEST_HEAD || all > LARGEST_HEAD - before.read) {
            throw refused("the head of an entry is larger than " + LARGEST_HEAD + " bytes");
        }
        if (size > largestExtension) {
            throw refused("the head of an entry is larger than " + largestExtension + " bytes");
        }
        before.read += (int) all;
        final byte[] content = in.readNBytes((int) size);
        if (content.length < size) {
            throw early();
        }
        pass(filling(size));
        return content;
    }

    private static String once(final @Nullable String before, final String now) {
        if (before != null) {
            throw refused("an entry is named twice");
        }
        return now;
    }

    private static String plain(final byte[] content) {
        final String text = new String(content, StandardCharsets.ISO_8859_1);
        return requirePlain(text.endsWith("\0") ? text.substring(0, text.length() - 1) : text);
    }

    private static String requirePlain(final String name) {
        if (name.isEmpty() || name.indexOf('\0') >= 0) {
            throw refused("an entry has no name, or one with a NUL");
        }
        return name;
    }

    /** Reads the extensions of one entry, or of all that follow, which may change none. */
    private void extended(final byte[] content, final @Nullable Before before) {
        final Map<String, String> found = new HashMap<>();
        final String text = new String(content, StandardCharsets.ISO_8859_1);
        int at = 0;
        while (at < text.length()) {
            final int space = text.indexOf(' ', at);
            final String length = space < 0 ? "" : text.substring(at, space);
            final long end = NUMBER.matcher(length).matches() ? at + Long.parseLong(length) : -1;
            final int equals = text.indexOf('=', Math.max(space, 0));
            if (end > text.length()
                    || equals < 0
                    || equals >= end - 1
                    || text.charAt((int) end - 1) != '\n') {
                throw refused("an extension cannot be read");
            }
            final String key = text.substring(space + 1, equals);
            if (found.put(key, text.substring(equals + 1, (int) end - 1)) != null) {
                throw ArchiveRefused.naming(
                        "the extension " + TarEntry.shown(key) + " is given twice",
                        "an extension is given twice");
            }
            at = (int) end;
        }
        found.keySet().removeAll(DROPPED);
        if (contentAlone) {
            found.keySet().removeIf(key -> key.startsWith("SCHILY.xattr."));
        }
        found.forEach((key, value) -> taken(key, value, before));
    }

    private static void taken(final String key, final String value, final @Nullable Before before) {
        if (before != null) {
            switch (key) {
                case "path" -> {
                    before.name = once(before.name, requirePlain(value));
                    return;
                }
                case "linkpath" -> {
                    before.target = once(before.target, requirePlain(value));
                    return;
                }
                case "size" -> {
                    if (before.size != null || !NUMBER.matcher(value).matches()) {
                        throw refused("the size of an entry is no number, or given twice");
                    }
                    before.size = Long.valueOf(value);
                    return;
                }
                case "mtime" -> {
                    if (!TIME.matcher(value).matches()) {
                        throw refused("the time of an entry is no number");
                    }
                    before.modified = Long.valueOf(value.split("\\.", 2)[0]);
                    return;
                }
                default -> {
                    // Refused below.
                }
            }
        }
        throw ArchiveRefused.naming(
                "the extension " + TarEntry.shown(key) + " is not taken",
                "an entry has an extension that is not taken");
    }

    private String named() {
        final String name = text(0, 100);
        // The older form has something else where the newer has the name's beginning.
        final String prefix = bytes(257, 8).startsWith("ustar\0") ? text(345, 155) : "";
        return requirePlain(prefix.isEmpty() ? name : prefix + "/" + name);
    }

    private String bytes(final int from, final int length) {
        return new String(block, from, length, StandardCharsets.ISO_8859_1);
    }

    private String text(final int from, final int length) {
        final String text = bytes(from, length);
        final int end = text.indexOf('\0');
        return end < 0 ? text : text.substring(0, end);
    }

    /** Reads a number in digits of 8, or in bytes, as larger ones are written; -1 below 0. */
    private long number(final int from, final int length, final String what) {
        if ((block[from] & 0x80) != 0) {
            if ((block[from] & 0x40) != 0) {
                return -1;
            }
            long number = block[from] & 0x3f;
            for (int i = from + 1; i < from + length; i++) {
                if (number >= 1L << 54) {
                    throw refused("the " + what + " of an entry is too large");
                }
                number = number << 8 | block[i] & 0xff;
            }
            return number;
        }
        final String digits = text(from, length).strip();
        long number = 0;
        for (int i = 0; i < digits.length(); i++) {
            final int digit = digits.charAt(i) - '0';
            if (digit < 0 || digit > 7) {
                throw refused("the " + what + " of an entry is no number");
            }
            number = number * 8 + digit;
        }
        return number;
    }
}
