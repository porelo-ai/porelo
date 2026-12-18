package org.fuin.porelo.gate;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandRunner;
import org.jspecify.annotations.Nullable;

/**
 * Makes a checkout of several repositories, each a directory of its own as {@code git subtree add
 * --squash} leaves it.
 *
 * <p><strong>No address and no foreign history ever reaches the checkout.</strong> A source is
 * fetched into a repository beside it, the newest commit alone, judged there, and only a commit
 * without parents that holds its files goes over. So nothing has to be cleaned out afterwards, and
 * a source that is too large or holds a submodule is found before the checkout knows of it.
 *
 * <p>Every command runs without the person's git settings: they could sign a commit, run a hook or
 * send a fetch elsewhere.
 */
public final class SubtreeCheckout {

    /** The branch a made checkout starts with. */
    public static final String BRANCH = "main";

    /** The most one source may bring, packed: a checkout is made for work on its text. */
    static final long MOST_BYTES = 2L * 1024 * 1024 * 1024;

    private static final Map<String, String> PLAIN =
            Map.of(
                    "GIT_CONFIG_NOSYSTEM", "1",
                    "GIT_CONFIG_GLOBAL", "/dev/null",
                    "GIT_AUTHOR_NAME", "Porelo",
                    "GIT_AUTHOR_EMAIL", "porelo@localhost",
                    "GIT_COMMITTER_NAME", "Porelo",
                    "GIT_COMMITTER_EMAIL", "porelo@localhost");

    private final CommandRunner runner;

    private final SourceRemote remote;

    private final long most;

    /**
     * Creates it.
     *
     * @param runner Runs git.
     * @param remote Reaches the sources.
     */
    public SubtreeCheckout(final CommandRunner runner, final SourceRemote remote) {
        this(runner, remote, MOST_BYTES);
    }

    SubtreeCheckout(final CommandRunner runner, final SourceRemote remote, final long most) {
        this.runner = runner;
        this.remote = remote;
        this.most = most;
    }

    /**
     * One repository to add.
     *
     * @param directory Its directory.
     * @param address Its address.
     * @param branch Its branch.
     */
    public record Source(String directory, String address, String branch) {

        /** Judges each value. */
        public Source {
            SourceInputs.directory(directory);
            SourceInputs.address(address, true);
            SourceInputs.branch(branch);
        }

        /** Never the address, which can name a private repository. */
        @Override
        public String toString() {
            return "Source[" + directory + "]";
        }
    }

    /** Why one source cannot be added. */
    public enum Reason {
        /** It holds a submodule. */
        SUBMODULE,
        /** It could not be fetched, or is too large. */
        UNREADABLE
    }

    /** One source cannot be added; nothing made is left. */
    public static final class NotAdded extends GateException {

        private static final long serialVersionUID = 1L;

        private final String directory;

        private final Reason reason;

        /**
         * Creates it.
         *
         * @param directory The source's directory.
         * @param reason Why it cannot be added.
         * @param message The same for a person, without an address.
         */
        public NotAdded(final String directory, final Reason reason, final String message) {
            super(message);
            this.directory = directory;
            this.reason = reason;
        }

        /**
         * Returns the source's directory.
         *
         * @return The directory.
         */
        public String directory() {
            return directory;
        }

        /**
         * Returns why.
         *
         * @return The reason.
         */
        public Reason reason() {
            return reason;
        }
    }

    /** Told of each source as it is fetched and added. */
    public interface Progress {

        /**
         * It is being fetched.
         *
         * @param directory Its directory.
         */
        void started(String directory);

        /**
         * It is in the checkout.
         *
         * @param directory Its directory.
         */
        void done(String directory);
    }

    /**
     * Makes the checkout.
     *
     * @param place Where; made here, so nothing may be there yet.
     * @param sources The repositories, in the order they are added.
     * @param progress Told of each.
     * @throws java.nio.file.FileAlreadyExistsException Something is there; it is untouched.
     * @throws IOException The place cannot be made.
     * @throws NotAdded A source cannot be added; the place is as it was.
     */
    public void make(final Path place, final List<Source> sources, final Progress progress)
            throws IOException {
        // Fails where anything stands, a link included, and is nobody else's to look into.
        Files.createDirectory(
                place,
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        boolean made = false;
        try {
            git(place, "init", "--quiet", "--template=", "--initial-branch=" + BRANCH);
            git(place, "commit", "--quiet", "--allow-empty", "-m", "Empty");
            for (final Source source : sources) {
                progress.started(source.directory());
                add(place, source);
                progress.done(source.directory());
            }
            git(place, "reset", "--quiet", "--hard", "HEAD");
            made = true;
        } finally {
            if (!made) {
                remove(place);
            }
        }
    }

    private void add(final Path place, final Source source) {
        try (SourceRemote.Scratch scratch = remote.new Scratch()) {
            final String commit = fetched(scratch, source);
            refuseSubmodule(scratch, source, commit);
            final String squash =
                    runner.runOrFail(
                                    scratch.own(
                                                    "commit-tree",
                                                    commit + "^{tree}",
                                                    "-m",
                                                    "Squashed '"
                                                            + source.directory()
                                                            + "/' content from commit "
                                                            + commit.substring(0, 12),
                                                    "-m",
                                                    "git-subtree-dir: "
                                                            + source.directory()
                                                            + "\ngit-subtree-split: "
                                                            + commit)
                                            .withEnvironment(PLAIN))
                            .standardOutput()
                            .strip();
            runner.runOrFail(scratch.own("update-ref", "refs/heads/squash", squash));
            // From the folder beside: no address is ever written here.
            git(
                    place,
                    "fetch",
                    "--quiet",
                    "--no-tags",
                    "--no-write-fetch-head",
                    "--end-of-options",
                    scratch.directory().toString(),
                    "refs/heads/squash");
            git(place, "read-tree", "--prefix=" + source.directory() + "/", squash);
            final String tree = git(place, "write-tree");
            final String merge =
                    git(
                            place,
                            "commit-tree",
                            tree,
                            "-p",
                            "HEAD",
                            "-p",
                            squash,
                            "-m",
                            "Merge commit '" + squash + "' as '" + source.directory() + "'");
            git(place, "update-ref", "HEAD", merge);
        }
    }

    /** The branch's newest commit, alone, in a repository beside the checkout. */
    private String fetched(final SourceRemote.Scratch scratch, final Source source) {
        final boolean[] large = new boolean[1];
        final SourceRemote.Reply reply =
                bounded(
                        scratch.directory(),
                        large,
                        () ->
                                remote.reach(
                                        scratch,
                                        source.address(),
                                        false,
                                        List.of(
                                                "fetch",
                                                "--quiet",
                                                "--no-tags",
                                                "--no-write-fetch-head",
                                                "--depth=1",
                                                "--end-of-options",
                                                source.address(),
                                                "+"
                                                        + SourceInputs.branch(source.branch())
                                                        + ":refs/source/branch")));
        if (large[0] || size(scratch.directory()) > most) {
            throw new NotAdded(
                    source.directory(),
                    Reason.UNREADABLE,
                    "it is larger than " + most / (1024 * 1024) + " MB, which no checkout takes");
        }
        if (reply == null || !reply.answered()) {
            throw new NotAdded(
                    source.directory(),
                    Reason.UNREADABLE,
                    reply != null && reply.late()
                            ? "it did not arrive in time"
                            : "its branch '"
                                    + SourceInputs.shown(source.branch())
                                    + "' could not be fetched");
        }
        return runner.runOrFail(scratch.own("rev-parse", "--verify", "refs/source/branch^{commit}"))
                .standardOutput()
                .strip();
    }

    /** Runs a fetch and calls it off when its folder grows past the bound. */
    private SourceRemote.@Nullable Reply bounded(
            final Path folder,
            final boolean[] large,
            final java.util.function.Supplier<SourceRemote.Reply> fetch) {
        final List<SourceRemote.Reply> reply = new ArrayList<>();
        final List<RuntimeException> failed = new ArrayList<>();
        final Thread fetching =
                Thread.ofVirtual()
                        .name("source-fetch")
                        .start(
                                () -> {
                                    try {
                                        reply.add(fetch.get());
                                    } catch (final RuntimeException ex) {
                                        failed.add(ex);
                                    }
                                });
        try {
            while (!fetching.join(java.time.Duration.ofMillis(500))) {
                if (!large[0] && size(folder) > most) {
                    large[0] = true;
                    fetching.interrupt();
                }
            }
        } catch (final InterruptedException ex) {
            fetching.interrupt();
            Thread.currentThread().interrupt();
            throw new GateException("the fetch was called off", ex);
        }
        if (!large[0] && !failed.isEmpty()) {
            // A command that failed to run names its arguments, the address among them.
            if (failed.getFirst() instanceof CommandException) {
                return null;
            }
            throw failed.getFirst();
        }
        return reply.isEmpty() ? null : reply.getFirst();
    }

    private static long size(final Path folder) {
        final long[] bytes = new long[1];
        walk(
                folder,
                file -> {
                    try {
                        bytes[0] += Files.size(file);
                    } catch (final IOException ex) {
                        // Git moves its files while they are counted.
                    }
                });
        return bytes[0];
    }

    private static void walk(final Path folder, final Consumer<Path> files) {
        try {
            Files.walkFileTree(
                    folder,
                    new SimpleFileVisitor<>() {
                        @Override
                        public FileVisitResult visitFile(
                                final Path file, final BasicFileAttributes attributes) {
                            files.accept(file);
                            return FileVisitResult.CONTINUE;
                        }

                        @Override
                        public FileVisitResult visitFileFailed(
                                final Path file, final IOException failed) {
                            return FileVisitResult.CONTINUE;
                        }

                        @Override
                        public FileVisitResult postVisitDirectory(
                                final Path directory, final @Nullable IOException failed) {
                            return FileVisitResult.CONTINUE;
                        }
                    });
        } catch (final IOException ex) {
            throw new UncheckedIOException("Cannot look into " + folder, ex);
        }
    }

    private void refuseSubmodule(
            final SourceRemote.Scratch scratch, final Source source, final String commit) {
        final String[] entries =
                runner.runOrFail(scratch.own("ls-tree", "-r", "-z", "--full-tree", commit))
                        .standardOutput()
                        .split("\0");
        for (final String entry : entries) {
            final String path = entry.substring(entry.indexOf('\t') + 1);
            if (entry.startsWith("160000 ")
                    || path.substring(path.lastIndexOf('/') + 1).equalsIgnoreCase(".gitmodules")) {
                throw new NotAdded(
                        source.directory(),
                        Reason.SUBMODULE,
                        "it holds a submodule, '"
                                + SourceInputs.shown(path)
                                + "', whose files no task would get");
            }
        }
    }

    private String git(final Path place, final String... arguments) {
        final List<String> all = new ArrayList<>(List.of("git"));
        all.addAll(SourceInputs.OPTIONS);
        all.addAll(
                List.of(
                        "-c",
                        "core.hooksPath=/dev/null",
                        "-c",
                        "commit.gpgsign=false",
                        "-c",
                        "gc.auto=0",
                        "-C",
                        place.toString()));
        all.addAll(List.of(arguments));
        try {
            return runner.runOrFail(Command.of(all).withEnvironment(PLAIN))
                    .standardOutput()
                    .strip();
        } catch (final CommandException ex) {
            throw new GateException("git could not make the checkout: " + arguments[0], ex);
        }
    }

    /**
     * Removes a checkout made here, and what is in it; a link in it is removed, never followed.
     *
     * @param place Where it was made.
     */
    public static void remove(final Path place) {
        if (!Files.isDirectory(place, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try {
            Files.walkFileTree(
                    place,
                    new SimpleFileVisitor<>() {
                        @Override
                        public FileVisitResult visitFile(
                                final Path file, final BasicFileAttributes attributes)
                                throws IOException {
                            Files.delete(file);
                            return FileVisitResult.CONTINUE;
                        }

                        @Override
                        public FileVisitResult postVisitDirectory(
                                final Path folder, final @Nullable IOException failed)
                                throws IOException {
                            Files.delete(folder);
                            return FileVisitResult.CONTINUE;
                        }
                    });
        } catch (final IOException ex) {
            throw new UncheckedIOException("Cannot remove " + place, ex);
        }
    }
}
