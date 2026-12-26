package org.fuin.porelo.wire;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.ServiceLoader;
import org.jspecify.annotations.Nullable;

/**
 * What only Windows itself answers, each account by its identifier (SID). This module is linked
 * into programs that make no foreign call, so a program that runs on Windows brings the calls,
 * found by {@link ServiceLoader}.
 *
 * <p>Java's own reading of an access list is not used: it leaves out an entry with a condition, and
 * shows no list, which lets everybody in, like an empty one.
 */
public interface WindowsCalls {

    /**
     * An entry of an access list, as Windows keeps it.
     *
     * @param type What it does: 0 allows, 1 denies, any other has a condition or is of no file.
     * @param flags How it is taken over, and whether it holds for the file itself.
     * @param rights The rights, one bit each.
     * @param account Whom it names; empty for a type other than 0 and 1.
     */
    record Entry(int type, int flags, int rights, String account) {}

    /**
     * Who owns a file or folder and who may do what with it.
     *
     * @param owner The owner.
     * @param entries The access list; {@code null} where there is none, which lets everybody in.
     */
    record Security(String owner, @Nullable List<Entry> entries) {}

    /** Every place of a named pipe is taken at the moment, so a later try may be answered. */
    final class Busy extends IOException {

        private static final long serialVersionUID = 1L;

        /**
         * Constructor with what was refused.
         *
         * @param message What Windows refused.
         */
        public Busy(final String message) {
            super(message);
        }
    }

    /**
     * Returns the account this process runs as.
     *
     * @return Its identifier.
     * @throws IOException If Windows does not say.
     */
    String account() throws IOException;

    /**
     * Reads who owns a file or folder and its access list.
     *
     * @param file The file or folder.
     * @return What Windows says.
     * @throws Busy If the file is a named pipe without a free place.
     * @throws IOException If Windows does not let this account read it.
     */
    Security security(Path file) throws IOException;

    /**
     * Returns the folder Windows installed the running program's own package (MSIX) in.
     *
     * @return The folder; empty where the program has no package or Windows does not say.
     * @throws IOException If Windows cannot be asked.
     */
    default Optional<Path> runningPackage() throws IOException {
        return Optional.empty();
    }

    /**
     * Makes a folder that belongs to this account and names it alone in its access list, which what
     * is made in the folder takes over and which takes nothing over from above.
     *
     * @param folder The folder.
     * @throws java.nio.file.FileAlreadyExistsException If something of that name is there.
     * @throws IOException If Windows refuses.
     */
    void createClosed(Path folder) throws IOException;

    /**
     * Makes a file or folder that is there this account's and names it alone in its access list,
     * which takes nothing over from above; what is made in a folder takes the entry over.
     *
     * @param path The file or folder.
     * @throws IOException If Windows refuses, or the running program does not bring this call.
     */
    default void close(final Path path) throws IOException {
        throw new IOException("This program cannot close " + path + " to other accounts");
    }

    /**
     * Holds a running process, and each one it starts from then on, to a bound of memory. What it
     * started is ended when it ends, and all of them when this process does.
     *
     * @param process The process; one that has ended is left alone.
     * @param bytes The most bytes of memory one process may take.
     * @throws IOException If Windows refuses.
     */
    void hold(Process process, long bytes) throws IOException;

    /**
     * Returns the calls the running program brings.
     *
     * @return The calls.
     * @throws IOException If it brings none: what needs them is refused.
     */
    static WindowsCalls brought() throws IOException {
        return ServiceLoader.load(WindowsCalls.class)
                .findFirst()
                .orElseThrow(
                        () ->
                                new IOException(
                                        "this program brings no WindowsCalls, so Windows cannot be"
                                                + " asked for an account or a bound of memory"));
    }
}
