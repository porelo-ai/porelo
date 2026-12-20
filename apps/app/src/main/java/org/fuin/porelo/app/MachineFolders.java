package org.fuin.porelo.app;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.gate.SubtreeHistory;

/**
 * The folders of this machine, for a person who chooses one from afar, read with the account's own
 * rights.
 *
 * <p>A list starts no program: git reads the settings of the folder it is asked about, and those
 * are whoever's the folder is.
 */
public final class MachineFolders {

    /** How many entries one answer holds. */
    private static final int PAGE = 1000;

    private static final Comparator<Path> BY_NAME =
            Comparator.comparing(MachineFolders::name, String.CASE_INSENSITIVE_ORDER)
                    .thenComparing(MachineFolders::name);

    private MachineFolders() {}

    /** Why a folder is not read; the contract's {@code FolderReason}. */
    public enum Reason {
        /** It is not there. */
        NOT_THERE,
        /** It is no folder. */
        NO_FOLDER,
        /** The account cannot open it. */
        NO_ACCESS,
        /** Git takes it for no repository of this account. */
        NO_CHECKOUT
    }

    /** A folder is not read. */
    public static final class Refused extends Exception {

        private static final long serialVersionUID = 1L;

        private final String path;

        private final Reason reason;

        Refused(final Path path, final Reason reason) {
            super(reason.name());
            this.path = path.toString();
            this.reason = reason;
        }

        /**
         * Returns the contract's {@code FolderRefused}.
         *
         * @return Its fields.
         */
        public Map<String, Object> asMap() {
            return Map.of("path", path, "reason", reason.name());
        }
    }

    /**
     * Lists the folders in one folder.
     *
     * @param home The account's home.
     * @param request What is asked.
     * @return The contract's answer to {@code Folder}.
     * @throws Refused When the folder is none the account can open.
     * @throws IOException When the file system fails.
     */
    public static Map<String, Object> list(final Path home, final FolderRequest request)
            throws Refused, IOException {
        final Path folder = request.path() == null ? home : Path.of(request.path());
        requireOpen(folder);
        final List<Path> all = folders(folder, Boolean.TRUE.equals(request.hidden()));
        final int start = request.from() == null ? 0 : Math.min(request.from(), all.size());
        final int end = Math.min(start + PAGE, all.size());

        final Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("path", folder.toString());
        final Path parent = folder.getParent();
        if (parent != null) {
            answer.put("parent", parent.toString());
        }
        answer.put("home", home.toString());
        answer.put("checkout", holdsGit(folder));
        answer.put("entries", all.subList(start, end).stream().map(MachineFolders::entry).toList());
        if (end < all.size()) {
            answer.put("next", end);
        }
        return answer;
    }

    /**
     * Reads the branch and the origin of a checkout, and asks no remote address.
     *
     * @param runner Runs git.
     * @param path The checkout.
     * @return The contract's answer to {@code Checkout}.
     * @throws Refused When it is no checkout this account can read.
     * @throws IOException When the file system fails.
     */
    public static Map<String, Object> checkout(final CommandRunner runner, final Path path)
            throws Refused, IOException {
        requireOpen(path);
        final SubtreeHistory git = new SubtreeHistory(runner, path);
        // Git answers for a checkout further up when this folder's own .git is broken.
        final Path top = holdsGit(path) ? git.top() : null;
        if (top == null || !Files.isSameFile(top, path)) {
            throw new Refused(path, Reason.NO_CHECKOUT);
        }
        return Map.of("path", path.toString(), "branch", git.branch(), "origin", git.origin());
    }

    private static void requireOpen(final Path folder) throws Refused {
        final BasicFileAttributes found;
        try {
            found = Files.readAttributes(folder, BasicFileAttributes.class);
        } catch (final AccessDeniedException ex) {
            throw new Refused(folder, Reason.NO_ACCESS);
        } catch (final IOException ex) {
            // Below a file or in a ring of links as well: nothing is at that path.
            throw new Refused(folder, Reason.NOT_THERE);
        }
        if (!found.isDirectory()) {
            throw new Refused(folder, Reason.NO_FOLDER);
        }
        if (!opens(folder)) {
            throw new Refused(folder, Reason.NO_ACCESS);
        }
    }

    private static List<Path> folders(final Path folder, final boolean hidden) throws IOException {
        final List<Path> all = new ArrayList<>();
        try (DirectoryStream<Path> inside =
                Files.newDirectoryStream(
                        folder,
                        each ->
                                (hidden || !name(each).startsWith("."))
                                        && Files.isDirectory(each))) {
            inside.forEach(all::add);
        } catch (final DirectoryIteratorException ex) {
            throw ex.getCause();
        }
        all.sort(BY_NAME);
        return all;
    }

    private static Map<String, Object> entry(final Path folder) {
        final boolean opens = opens(folder) && foundByItsText(folder);
        return Map.of(
                "name", name(folder),
                "path", folder.toString(),
                "checkout", opens && holdsGit(folder),
                "link", Files.isSymbolicLink(folder),
                "readable", opens);
    }

    private static boolean opens(final Path folder) {
        return Files.isReadable(folder) && Files.isExecutable(folder);
    }

    /** A name that is no text of this machine's encoding leads nowhere once it was written out. */
    private static boolean foundByItsText(final Path folder) {
        try {
            return Path.of(folder.toString()).equals(folder);
        } catch (final InvalidPathException ex) {
            return false;
        }
    }

    private static boolean holdsGit(final Path folder) {
        return Files.exists(folder.resolve(".git"));
    }

    private static String name(final Path folder) {
        return String.valueOf(folder.getFileName());
    }
}
