package org.fuin.porelo.gate;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/**
 * A git bundle from another machine, read and measured before git is given it.
 *
 * <p>Every object is unpacked here first into one small buffer and counted, and a bundle past a
 * limit is refused and goes by git.
 *
 * @param head The one commit it holds as its head.
 * @param prerequisites The commits it rests on, which the reader must have.
 * @param format The object format, as {@code git init} takes it.
 */
record ArrivedBundle(String head, List<String> prerequisites, String format) {

    /** The most bytes one object may come to, unpacked. */
    static final long MOST_OBJECT = 64L * 1024 * 1024;

    /** The most bytes all objects may come to, unpacked. */
    static final long MOST_IN_ALL = 1024L * 1024 * 1024;

    private static final String BUNDLE = "bundle";

    private static final Pattern LINE = Pattern.compile("(-?)([0-9a-f]{40}|[0-9a-f]{64})( .*)?");

    private static final int OFFSET_DELTA = 6;

    private static final int NAMED_DELTA = 7;

    ArrivedBundle {
        prerequisites = List.copyOf(prerequisites);
    }

    /**
     * Reads and measures a bundle.
     *
     * @param name The change's name.
     * @param bundle The bundle.
     * @return What it says of itself.
     * @throws MergeRefused.NotTaken When it is no bundle of one head this reads.
     * @throws MergeRefused.TooLarge When it unpacks to more than is taken.
     */
    static ArrivedBundle read(final String name, final byte[] bundle) {
        return read(name, bundle, MOST_OBJECT, MOST_IN_ALL);
    }

    static ArrivedBundle read(
            final String name, final byte[] bundle, final long mostObject, final long mostInAll) {
        final Header header = new Header(bundle);
        new Pack(name, bundle, header.at, header.idBytes(), mostObject, mostInAll).measure();
        if (header.heads.size() != 1) {
            throw unread("it holds " + header.heads.size() + " heads, not one");
        }
        return new ArrivedBundle(header.heads.getFirst(), header.prerequisites, header.format);
    }

    private static MergeRefused.NotTaken unread(final String why) {
        return new MergeRefused.NotTaken(BUNDLE, why);
    }

    /** The lines before the pack. */
    private static final class Header {

        private final byte[] bytes;

        private final List<String> heads = new ArrayList<>();

        private final List<String> prerequisites = new ArrayList<>();

        private String format = "sha1";

        private int at;

        private Header(final byte[] bytes) {
            this.bytes = bytes;
            final String first = line();
            if (!first.equals("# v2 git bundle") && !first.equals("# v3 git bundle")) {
                throw unread("it is no git bundle");
            }
            for (String line = line(); !line.isEmpty(); line = line()) {
                if (line.equals("@object-format=sha1") || line.equals("@object-format=sha256")) {
                    format = line.substring("@object-format=".length());
                    continue;
                }
                final Matcher named = LINE.matcher(line);
                if (!named.matches() || named.group(2).length() != 2 * idBytes()) {
                    // A filter among them: a bundle that leaves objects out cannot be shown whole.
                    throw unread("it has a line this does not read");
                }
                (named.group(1).isEmpty() ? heads : prerequisites).add(named.group(2));
            }
        }

        private int idBytes() {
            return format.equals("sha256") ? 32 : 20;
        }

        private String line() {
            final int start = at;
            while (at < bytes.length && bytes[at] != '\n') {
                at++;
            }
            if (at == bytes.length) {
                throw unread("it ends before its pack");
            }
            return new String(bytes, start, at++ - start, StandardCharsets.ISO_8859_1);
        }
    }

    /** The pack: a header, the objects one after the other, and a checksum git judges. */
    private static final class Pack {

        /** What is handed to the inflater at once: it may copy what it is given. */
        private static final int SLICE = 8 * 1024;

        private final String name;

        private final byte[] bytes;

        private final int end;

        private final int idBytes;

        private final long mostObject;

        private final long mostInAll;

        private final byte[] inflated = new byte[64 * 1024];

        private int at;

        private long total;

        private Pack(
                final String name,
                final byte[] bytes,
                final int at,
                final int idBytes,
                final long mostObject,
                final long mostInAll) {
            this.name = name;
            this.bytes = bytes;
            this.at = at;
            this.end = bytes.length - idBytes;
            this.idBytes = idBytes;
            this.mostObject = mostObject;
            this.mostInAll = mostInAll;
        }

        private void measure() {
            if (next() != 'P' || next() != 'A' || next() != 'C' || next() != 'K') {
                throw unread("it holds no pack");
            }
            final long version = number();
            if (version != 2 && version != 3) {
                throw unread("its pack is of a version this does not read");
            }
            final long objects = number();
            final Inflater inflater = new Inflater();
            try {
                for (long i = 0; i < objects; i++) {
                    object(inflater);
                }
            } catch (final DataFormatException ex) {
                throw unread("an object in it does not unpack");
            } finally {
                inflater.end();
            }
            if (at != end) {
                throw unread("its pack holds more than it says");
            }
        }

        private void object(final Inflater inflater) throws DataFormatException {
            int read = next();
            final int type = (read >> 4) & 7;
            long size = read & 15;
            for (int shift = 4; (read & 0x80) != 0; shift += 7) {
                read = next();
                size = grown(size, read, shift);
            }
            count(size);
            if (type == OFFSET_DELTA) {
                while ((next() & 0x80) != 0) {
                    // Where the base lies is git's to follow.
                }
            } else if (type == NAMED_DELTA) {
                at += idBytes;
            }
            inflater.reset();
            long held = 0;
            boolean first = true;
            while (!inflater.finished()) {
                if (inflater.needsInput()) {
                    final int slice = Math.min(SLICE, end - at);
                    if (slice <= 0) {
                        throw unread("its pack ends within an object");
                    }
                    inflater.setInput(bytes, at, slice);
                    at += slice;
                }
                final int got = inflater.inflate(inflated);
                if (got == 0 && !inflater.finished() && !inflater.needsInput()) {
                    throw unread("an object in it does not unpack");
                }
                if (first && got > 0) {
                    first = false;
                    if (type == OFFSET_DELTA || type == NAMED_DELTA) {
                        count(result(got));
                    }
                }
                held += got;
                if (held > size) {
                    throw unread("an object in it is larger than it says");
                }
            }
            at -= inflater.getRemaining();
            if (held != size) {
                throw unread("an object in it is smaller than it says");
            }
        }

        /** What a delta says it comes to: the second of the two sizes it opens with. */
        private long result(final int got) {
            int from = 0;
            long size = 0;
            for (int which = 0; which < 2; which++) {
                size = 0;
                int read = 0x80;
                for (int shift = 0; (read & 0x80) != 0; shift += 7) {
                    if (from == got) {
                        // Git writes them in the first bytes; a delta that does not is none.
                        throw unread("a delta in it does not say what it comes to");
                    }
                    read = inflated[from++] & 0xFF;
                    size = grown(size, read, shift);
                }
            }
            return size;
        }

        private static long grown(final long size, final int read, final int shift) {
            if (shift > 53) {
                throw unread("an object in it says a size there is none of");
            }
            return size | (long) (read & 0x7F) << shift;
        }

        private void count(final long size) {
            if (size > mostObject) {
                throw new MergeRefused.TooLarge(name, size, mostObject);
            }
            total += size;
            if (total > mostInAll) {
                throw new MergeRefused.TooLarge(name, total, mostInAll);
            }
        }

        private long number() {
            return (long) next() << 24 | next() << 16 | next() << 8 | next();
        }

        private int next() {
            if (at >= end) {
                throw unread("its pack ends early");
            }
            return bytes[at++] & 0xFF;
        }
    }
}
