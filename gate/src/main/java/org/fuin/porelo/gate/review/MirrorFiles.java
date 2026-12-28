package org.fuin.porelo.gate.review;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;
import org.fuin.porelo.gate.GitSubprocess;
import org.fuin.porelo.gate.HeldGit;
import org.jspecify.annotations.Nullable;

/**
 * Finds a file of a commit in a mirror by the exact tree, and reads it.
 *
 * <p>The tree is walked one directory at a time by the object ids Git lists, asking for one name at
 * a time as a literal pathspec and comparing each listed name byte for byte, so no pathspec magic,
 * no {@code <commit>:<path>} and no name holding a slash in a crafted tree can lead elsewhere. A
 * link, at the path or at any directory above it, is never followed; its target is never read. A
 * listing is read one entry at a time and never held whole, however wide the tree.
 */
final class MirrorFiles {

    private static final String OBJECT_ID = "[0-9a-f]{40}|[0-9a-f]{64}";

    private static final String REGULAR = "100644";

    private static final String EXECUTABLE = "100755";

    private static final String LINK = "120000";

    private static final String SUBMODULE = "160000";

    private static final String TREE = "040000";

    /**
     * How many bytes an entry of {@code ls-tree -z -l} holds at most before its name: mode, type,
     * object id, size and their separators.
     */
    private static final int ENTRY_BYTES = 128;

    private final Path mirror;

    private final Supplier<GitSubprocess> git;

    /** The encoding a program's arguments are given in. */
    private final Charset arguments;

    /**
     * Constructor.
     *
     * @param mirror The mirror.
     * @param git Answers what runs Git, asked for each run of it.
     * @param arguments The encoding a program's arguments are given in.
     */
    MirrorFiles(final Path mirror, final Supplier<GitSubprocess> git, final Charset arguments) {
        this.mirror = Objects.requireNonNull(mirror, "mirror");
        this.git = Objects.requireNonNull(git, "what runs Git");
        this.arguments = Objects.requireNonNull(arguments, "arguments");
    }

    /** What a commit has at a path. */
    sealed interface Found {}

    /** Nothing. */
    record Absent() implements Found {}

    /**
     * What is no regular file: a link, there or above it, a submodule, a directory, or a name a
     * crafted tree holds twice.
     *
     * @param what What it is.
     */
    record NotRegular(String what) implements Found {}

    /**
     * A regular file.
     *
     * @param object Its object id.
     * @param size Its size in bytes, as the listing gives it.
     */
    record Blob(String object, long size) implements Found {}

    /**
     * Returns the encoding this machine gives a program's arguments in, or US-ASCII when it does
     * not say: a name that encoding cannot carry is never given as an argument.
     */
    static Charset argumentEncoding() {
        final String name = System.getProperty("sun.jnu.encoding");
        if (name == null) {
            return StandardCharsets.US_ASCII;
        }
        try {
            return Charset.forName(name);
        } catch (IllegalArgumentException ex) {
            return StandardCharsets.US_ASCII;
        }
    }

    /**
     * Finds what a commit has at a path.
     *
     * @param commit The commit, in full.
     * @param path The path, its components separated by a slash.
     * @return What is there.
     * @throws CommitNotInMirror When the mirror does not hold the commit.
     * @throws IOException When Git cannot be run, was ended at its limit or cannot be read.
     */
    Found find(final String commit, final String path) throws IOException {
        try {
            return walk(commit, List.of(path.split("/")));
        } catch (DuplicateEntry ex) {
            return new NotRegular("duplicate entry");
        } catch (IOException ex) {
            if (!HeldGit.exceeded(ex) && !holds(commit)) {
                throw new CommitNotInMirror(commit);
            }
            throw ex;
        }
    }

    /**
     * Returns whether the mirror holds a commit of that id, never the id of anything else, whose
     * tree Git would list all the same.
     *
     * @param id The full id.
     * @return False when nothing or no commit has the id.
     * @throws IOException When Git cannot be run, was ended at its limit or cannot be read.
     */
    boolean isCommit(final String id) throws IOException {
        final byte[] answer =
                git.get()
                        .runOrFail(
                                List.of("--git-dir=" + mirror, "cat-file", "--batch-check"),
                                (id + "\n").getBytes(StandardCharsets.US_ASCII));
        return new String(answer, StandardCharsets.US_ASCII).startsWith(id + " commit ");
    }

    private Found walk(final String commit, final List<String> components)
            throws IOException, DuplicateEntry {
        String tree = commit;
        for (int index = 0; index < components.size(); index++) {
            final Entry entry = entry(tree, components.get(index));
            if (entry == null) {
                return new Absent();
            }
            if (entry.mode().equals(LINK)) {
                return new NotRegular("link");
            }
            if (index == components.size() - 1) {
                return switch (entry.mode()) {
                    case REGULAR, EXECUTABLE -> new Blob(entry.object(), entry.size());
                    case SUBMODULE -> new NotRegular("submodule");
                    case TREE -> new NotRegular("directory");
                    default -> new NotRegular("mode");
                };
            }
            if (!entry.mode().equals(TREE)) {
                return new Absent();
            }
            tree = entry.object();
        }
        throw new IllegalArgumentException("a path has at least one component");
    }

    /**
     * Reads a file whole; the caller judged its size first.
     *
     * @param blob The file.
     * @return Its bytes.
     * @throws IOException When Git cannot be run, was ended at its limit, or gives another length
     *     than it listed.
     */
    byte[] read(final Blob blob) throws IOException {
        final ByteArrayOutputStream read = new ByteArrayOutputStream();
        git.get()
                .streamOrFail(
                        List.of(
                                "--literal-pathspecs",
                                "--git-dir=" + mirror,
                                "cat-file",
                                "blob",
                                blob.object()),
                        read);
        final byte[] content = read.toByteArray();
        if (content.length != blob.size()) {
            throw new IOException("A blob's length differs from its listed size");
        }
        return content;
    }

    /**
     * Returns whether the mirror holds the commit, asked only after its tree could not be read: Git
     * answers a missing object as {@code missing}, so a commit the gate never forwarded is told
     * apart from a mirror that cannot be read at all.
     */
    private boolean holds(final String commit) {
        final byte[] answer;
        try {
            answer =
                    git.get()
                            .runOrFail(
                                    List.of("--git-dir=" + mirror, "cat-file", "--batch-check"),
                                    (commit + "^{commit}\n").getBytes(StandardCharsets.US_ASCII));
        } catch (IOException ex) {
            // Git did not answer at all: the mirror is unreadable, not missing a commit.
            return true;
        }
        return !new String(answer, StandardCharsets.US_ASCII).strip().endsWith(" missing");
    }

    /**
     * Returns the entry of one name in one tree, or null: the tree's own entries only, by their
     * object id, each name compared byte for byte.
     *
     * <p>The name is asked for as a literal pathspec, so Git lists only the entries of that name
     * and a wide tree is never listed whole. A name the argument encoding cannot carry unchanged is
     * not given to Git; the whole tree is listed instead. Either way the listing is read one entry
     * at a time and only an entry of the name is kept, so no listing is held in memory.
     */
    private @Nullable Entry entry(final String tree, final String name)
            throws IOException, DuplicateEntry {
        final byte[] wanted = name.getBytes(StandardCharsets.UTF_8);
        final List<String> command =
                new ArrayList<>(
                        List.of(
                                "--literal-pathspecs",
                                "--git-dir=" + mirror,
                                "ls-tree",
                                "-z",
                                "-l",
                                "--full-tree",
                                tree));
        if (Arrays.equals(name.getBytes(arguments), wanted)) {
            command.add("--");
            command.add(name);
        }
        final Lookup lookup = new Lookup(wanted);
        git.get().streamOrFail(command, lookup);
        return lookup.found();
    }

    /**
     * Reads one entry of {@code ls-tree -z -l}: {@code <mode> SP <type> SP <object> SP+ <size> TAB
     * <name>}, the size {@code -} for what is no blob.
     */
    private static Entry entry(final byte[] record, final int length) throws IOException {
        int tab = 0;
        while (tab < length && record[tab] != '\t') {
            tab++;
        }
        if (tab == length) {
            throw new IOException("A tree entry without a name");
        }
        final String[] meta =
                new String(record, 0, tab, StandardCharsets.US_ASCII).trim().split(" +");
        if (meta.length != 4 || !meta[2].matches(OBJECT_ID)) {
            throw new IOException("A tree entry that is not one");
        }
        final long size;
        try {
            size = meta[3].equals("-") ? -1 : Long.parseLong(meta[3]);
        } catch (NumberFormatException ex) {
            throw new IOException("A tree entry's size is no number", ex);
        }
        return new Entry(meta[0], meta[2], size, Arrays.copyOfRange(record, tab + 1, length));
    }

    /**
     * One entry of a tree.
     *
     * @param mode Its mode, six digits.
     * @param object Its object id.
     * @param size Its size in bytes, or -1 for what is no blob.
     * @param name Its name, as Git keeps it.
     */
    private record Entry(String mode, String object, long size, byte[] name) {}

    /**
     * Takes a tree listing as Git writes it and keeps only the entry of one name. An entry is held
     * up to {@link #ENTRY_BYTES} beyond the name; a longer one holds a longer name, since what
     * comes before the name is shorter, and is passed over unkept.
     */
    private static final class Lookup extends OutputStream {

        private final byte[] wanted;

        private final byte[] record;

        private int length;

        private boolean longer;

        private @Nullable Entry found;

        private boolean twice;

        Lookup(final byte[] wanted) {
            this.wanted = wanted;
            this.record = new byte[wanted.length + ENTRY_BYTES];
        }

        @Override
        public void write(final int each) throws IOException {
            take((byte) each);
        }

        @Override
        public void write(final byte[] bytes, final int offset, final int count)
                throws IOException {
            Objects.checkFromIndexSize(offset, count, bytes.length);
            for (int index = offset; index < offset + count; index++) {
                take(bytes[index]);
            }
        }

        private void take(final byte each) throws IOException {
            if (each == 0) {
                if (!longer) {
                    final Entry entry = entry(record, length);
                    if (Arrays.equals(entry.name(), wanted)) {
                        if (found == null) {
                            found = entry;
                        } else {
                            twice = true;
                        }
                    }
                }
                length = 0;
                longer = false;
            } else if (length < record.length) {
                record[length++] = each;
            } else {
                longer = true;
            }
        }

        /** Returns the entry of the name, or null, once Git has written the whole listing. */
        @Nullable Entry found() throws IOException, DuplicateEntry {
            if (length > 0 || longer) {
                throw new IOException("A tree listing that ends inside an entry");
            }
            if (twice) {
                throw new DuplicateEntry();
            }
            return found;
        }
    }

    /** A tree that names one entry twice, which only a crafted tree does. */
    private static final class DuplicateEntry extends Exception {
        private static final long serialVersionUID = 1L;
    }
}
