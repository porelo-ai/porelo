package org.fuin.porelo.core.hardening;

import java.io.IOException;
import org.jspecify.annotations.Nullable;

/** Reads and changes the access lists of a directory that is held open, and of no other. */
public interface DirectoryAccess {

    /** The two lists a directory can have. */
    enum Kind {
        /** Who may use the directory itself. */
        ACCESS("system.posix_acl_access"),
        /** What is handed on to whatever is made in it. */
        INHERITED("system.posix_acl_default");

        private final String attribute;

        Kind(final String attribute) {
            this.attribute = attribute;
        }

        String attribute() {
            return attribute;
        }
    }

    /** The file system keeps no access lists. */
    final class Unsupported extends IOException {

        private static final long serialVersionUID = 1L;

        /** Constructor. */
        public Unsupported() {
            super("the file system keeps no access lists");
        }
    }

    /**
     * Reads one list.
     *
     * @param directory The directory.
     * @param kind Which.
     * @return It, or {@code null} when the directory has none of its own.
     * @throws Unsupported If the file system keeps none.
     * @throws IOException If the system does not say.
     */
    @Nullable AccessList read(LinuxReadDescriptor directory, Kind kind) throws IOException;

    /**
     * Writes one list.
     *
     * @param directory The directory.
     * @param kind Which.
     * @param list What it becomes.
     * @throws Unsupported If the file system keeps none.
     * @throws IOException If the system refuses it.
     */
    void write(LinuxReadDescriptor directory, Kind kind, AccessList list) throws IOException;

    /**
     * Takes the inherited list away; none there is no error.
     *
     * @param directory The directory.
     * @throws IOException If the system refuses it.
     */
    void removeInherited(LinuxReadDescriptor directory) throws IOException;

    /**
     * Returns the system's own calls.
     *
     * @return Them.
     */
    static DirectoryAccess ofSystem() {
        return new LinuxDirectoryAccess();
    }
}
