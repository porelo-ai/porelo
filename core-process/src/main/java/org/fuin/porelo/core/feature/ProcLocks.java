package org.fuin.porelo.core.feature;

import java.util.ArrayList;
import java.util.List;

/** The {@code flock} entries of {@code /proc/locks}. */
final class ProcLocks {

    /**
     * One granted {@code flock}.
     *
     * @param pid The process the kernel names; -1 when it names none.
     * @param major The file's device major number.
     * @param minor The file's device minor number.
     * @param inode The file's inode.
     * @param exclusive Whether it is {@code WRITE}, an exclusive lock.
     */
    record Entry(long pid, long major, long minor, long inode, boolean exclusive) {
        boolean on(FeatureFlock.FileIdentity file) {
            return inode == file.inode() && major == file.major() && minor == file.minor();
        }
    }

    private ProcLocks() {}

    /**
     * Reads every granted {@code FLOCK} line; a waiter ({@code ->}) and every other kind are left
     * out.
     *
     * @param text The content of {@code /proc/locks}.
     * @return The entries.
     * @throws IllegalArgumentException When a {@code FLOCK} line has not the kernel's shape.
     */
    static List<Entry> parse(String text) {
        final List<Entry> entries = new ArrayList<>();
        for (final String line : text.split("\n")) {
            final String[] fields = line.trim().split("\\s+");
            if (fields.length < 6 || "->".equals(fields[1]) || !"FLOCK".equals(fields[1])) continue;
            // 1: FLOCK  ADVISORY  WRITE 4242 00:1a:1234 0 EOF
            final String[] file = fields[5].split(":");
            if (file.length != 3)
                throw new IllegalArgumentException("A /proc/locks line names no file: " + line);
            try {
                entries.add(
                        new Entry(
                                Long.parseLong(fields[4]),
                                Long.parseLong(file[0], 16),
                                Long.parseLong(file[1], 16),
                                Long.parseLong(file[2]),
                                "WRITE".equals(fields[3])));
            } catch (NumberFormatException ex) {
                throw new IllegalArgumentException("A /proc/locks line is not read: " + line, ex);
            }
        }
        return entries;
    }
}
