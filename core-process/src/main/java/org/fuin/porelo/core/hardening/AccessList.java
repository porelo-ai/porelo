package org.fuin.porelo.core.hardening;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * A POSIX access list as values: who has which rights, as the kernel keeps them on a directory.
 *
 * @param entries Its entries, in the kernel's order.
 */
public record AccessList(List<Entry> entries) {

    /** The rights to read, write and enter. */
    public static final int ALL = 7;

    private static final int VERSION = 2;

    private static final int HEADER = Integer.BYTES;

    private static final int ENTRY = 8;

    /** The id the kernel writes where an entry names nobody. */
    private static final long NOBODY = 0xffff_ffffL;

    /** Whom an entry is for, by the kernel's tag. */
    public enum Tag {
        /** The owner. */
        OWNER(0x01),
        /** An account named by its number. */
        USER(0x02),
        /** The owning group. */
        OWNING_GROUP(0x04),
        /** A group named by its number. */
        GROUP(0x08),
        /** The bound of every entry but the owner's and everybody else's. */
        MASK(0x10),
        /** Everybody else. */
        OTHERS(0x20);

        private final int number;

        Tag(final int number) {
            this.number = number;
        }

        private static Tag of(final int number) throws IOException {
            for (final Tag tag : values()) {
                if (tag.number == number) {
                    return tag;
                }
            }
            throw new IOException("An access list holds an entry of the unknown kind " + number);
        }

        /** Whether an entry of this kind is bounded by the mask. */
        private boolean bounded() {
            return this == USER || this == OWNING_GROUP || this == GROUP;
        }
    }

    /**
     * One entry.
     *
     * @param tag Whom it is for.
     * @param id The number of the account or group it names; 0 for a kind that names none.
     * @param rights Its rights, 0 to 7.
     */
    public record Entry(Tag tag, long id, int rights) {

        /**
         * Tells whether both are for the same.
         *
         * @param other The other entry.
         * @return Whether they are.
         */
        public boolean sameAs(final Entry other) {
            return tag == other.tag && id == other.id;
        }
    }

    /** Keeps the kernel's order, by kind and number. */
    public AccessList {
        entries =
                entries.stream()
                        .sorted(Comparator.comparing(Entry::tag).thenComparingLong(Entry::id))
                        .toList();
    }

    /**
     * Returns the list a directory's mode stands for where it has none of its own.
     *
     * @param mode The mode.
     * @return The list.
     */
    public static AccessList of(final Set<PosixFilePermission> mode) {
        return new AccessList(
                List.of(
                        new Entry(
                                Tag.OWNER,
                                0,
                                rights(
                                        mode.contains(PosixFilePermission.OWNER_READ),
                                        mode.contains(PosixFilePermission.OWNER_WRITE),
                                        mode.contains(PosixFilePermission.OWNER_EXECUTE))),
                        new Entry(
                                Tag.OWNING_GROUP,
                                0,
                                rights(
                                        mode.contains(PosixFilePermission.GROUP_READ),
                                        mode.contains(PosixFilePermission.GROUP_WRITE),
                                        mode.contains(PosixFilePermission.GROUP_EXECUTE))),
                        new Entry(
                                Tag.OTHERS,
                                0,
                                rights(
                                        mode.contains(PosixFilePermission.OTHERS_READ),
                                        mode.contains(PosixFilePermission.OTHERS_WRITE),
                                        mode.contains(PosixFilePermission.OTHERS_EXECUTE)))));
    }

    private static int rights(final boolean read, final boolean write, final boolean enter) {
        return (read ? 4 : 0) | (write ? 2 : 0) | (enter ? 1 : 0);
    }

    /**
     * Reads a list as the kernel gives it.
     *
     * @param bytes The attribute's bytes.
     * @return The list.
     * @throws IOException If it is none of the version known here.
     */
    static AccessList read(final byte[] bytes) throws IOException {
        final ByteBuffer from = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        if (bytes.length < HEADER
                || (bytes.length - HEADER) % ENTRY != 0
                || from.getInt() != VERSION) {
            throw new IOException("An access list does not read");
        }
        final List<Entry> entries = new ArrayList<>();
        while (from.hasRemaining()) {
            final Tag tag = Tag.of(Short.toUnsignedInt(from.getShort()));
            final int rights = Short.toUnsignedInt(from.getShort());
            final long id = Integer.toUnsignedLong(from.getInt());
            entries.add(new Entry(tag, tag == Tag.USER || tag == Tag.GROUP ? id : 0, rights & ALL));
        }
        return new AccessList(entries);
    }

    /** Returns the list as the kernel takes it. */
    byte[] bytes() {
        final ByteBuffer to =
                ByteBuffer.allocate(HEADER + entries.size() * ENTRY).order(ByteOrder.LITTLE_ENDIAN);
        to.putInt(VERSION);
        for (final Entry entry : entries) {
            final boolean named = entry.tag == Tag.USER || entry.tag == Tag.GROUP;
            to.putShort((short) entry.tag.number);
            to.putShort((short) entry.rights);
            to.putInt((int) (named ? entry.id : NOBODY));
        }
        return to.array();
    }

    /**
     * Returns the entry for somebody.
     *
     * @param tag The kind.
     * @param id The number, 0 for a kind that names none.
     * @return The entry, or {@code null} when there is none.
     */
    public @Nullable Entry entry(final Tag tag, final long id) {
        return entries.stream()
                .filter(each -> each.tag == tag && each.id == id)
                .findFirst()
                .orElse(null);
    }

    /**
     * Returns the rights an entry has once the mask bounds it.
     *
     * @param entry One of the entries.
     * @return The rights.
     */
    public int effective(final Entry entry) {
        final Entry mask = entry(Tag.MASK, 0);
        return mask == null || !entry.tag.bounded() ? entry.rights : entry.rights & mask.rights;
    }

    /**
     * Returns this list with an entry in place of the one for the same, or beside the others.
     *
     * @param entry The entry.
     * @return The list.
     */
    public AccessList with(final Entry entry) {
        final List<Entry> next = new ArrayList<>(without(entry.tag, entry.id).entries);
        next.add(entry);
        return new AccessList(next);
    }

    /**
     * Returns this list without the entry for somebody.
     *
     * @param tag The kind.
     * @param id The number.
     * @return The list.
     */
    public AccessList without(final Tag tag, final long id) {
        return new AccessList(
                entries.stream().filter(each -> each.tag != tag || each.id != id).toList());
    }

    /**
     * Tells whether the list names an account or a group, and so must have a mask.
     *
     * @return Whether it does.
     */
    public boolean namesAnybody() {
        return entries.stream().anyMatch(each -> each.tag == Tag.USER || each.tag == Tag.GROUP);
    }

    /**
     * Returns the entries the mask bounds.
     *
     * @return Them.
     */
    public List<Entry> bounded() {
        return entries.stream().filter(each -> each.tag.bounded()).toList();
    }
}
