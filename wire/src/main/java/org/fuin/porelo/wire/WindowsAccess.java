package org.fuin.porelo.wire;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * Who may write a file or folder of Windows, by its owner and its access list.
 *
 * @param windows Reads both.
 * @param trusted The accounts that may, by identifier.
 * @param packaged Whether the file lies in the running program's own package, where an entry with a
 *     condition is taken as long as it gives no right to write.
 */
record WindowsAccess(WindowsCalls windows, Set<String> trusted, boolean packaged)
        implements ProgramWriters.Access {

    /** The system, the administrators and Windows' installer, the same on every computer. */
    private static final List<String> WINDOWS_OWN =
            List.of(
                    "S-1-5-18",
                    "S-1-5-32-544",
                    "S-1-5-80-956008885-3418522649-1831038044-1853292631-2271478464");

    private static final int ALLOWS = 0;

    private static final int DENIES = 1;

    /**
     * An entry that allows under a condition. In a package Windows lets the package's own programs
     * read by one; which condition it is does not matter while it gives no right to write.
     */
    private static final int ALLOWS_IF = 9;

    /** An entry that holds for what is made in the folder and not for the folder itself. */
    private static final int INHERIT_ONLY = 0x8;

    /** To make a new folder in a folder, or to add to a file. */
    private static final int ADD_FOLDER = 0x4;

    /** To write or add a file, its attributes, to delete it or what lies in it. */
    private static final int WRITES = 0x2 | ADD_FOLDER | 0x10 | 0x40 | 0x100 | 0x10000;

    /** To change the access list or the owner, and the rights that hold any of these. */
    private static final int TAKES = 0x40000 | 0x80000 | 0x02000000 | 0x10000000 | 0x40000000;

    static WindowsAccess of(final WindowsCalls windows) throws IOException {
        final Set<String> trusted = new java.util.HashSet<>(WINDOWS_OWN);
        trusted.add(windows.account());
        return new WindowsAccess(windows, Set.copyOf(trusted), false);
    }

    /** Returns the rule for a file in the running program's own package. */
    WindowsAccess inPackage() {
        return new WindowsAccess(windows, trusted, true);
    }

    @Override
    public @Nullable String fault(final Path step, final ProgramWriters.Place place)
            throws IOException {
        final WindowsCalls.Security read = windows.security(step);
        if (!trusted.contains(read.owner())) {
            return "it belongs to the account " + read.owner();
        }
        final List<WindowsCalls.Entry> entries = read.entries();
        if (entries == null || entries.isEmpty()) {
            return entries == null ? "it has no access list" : "its access list is empty";
        }
        // Windows lets every account make new folders at the top of a drive, which changes none
        // that is there.
        final int writing =
                (WRITES | TAKES) & ~(place == ProgramWriters.Place.TOP ? ADD_FOLDER : 0);
        for (final WindowsCalls.Entry entry : entries) {
            final boolean conditional = packaged && entry.type() == ALLOWS_IF;
            if (entry.type() != ALLOWS && entry.type() != DENIES && !conditional) {
                return "its access list has an entry of the kind "
                        + entry.type()
                        + ", which is not judged";
            }
            if (entry.type() == DENIES
                    || (entry.flags() & INHERIT_ONLY) != 0
                    || (entry.rights() & writing) == 0) {
                continue;
            }
            if (conditional) {
                return "an entry of its access list lets others write it under a condition";
            }
            if (!trusted.contains(entry.account())) {
                return "the account or group " + entry.account() + " may write it";
            }
        }
        return null;
    }
}
