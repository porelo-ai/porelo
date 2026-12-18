package org.fuin.porelo.gate;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.UnaryOperator;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.jspecify.annotations.Nullable;

/**
 * Asks and reaches the repository a task's source comes from, with the person's credential.
 *
 * <p><strong>Never in a repository that holds anyone's work.</strong> A checkout's own settings can
 * rewrite an address or name a program after the credential was chosen for the address, so every
 * command here runs in a fresh repository that only Porelo wrote, and speaks only the address's own
 * protocol. The person's account settings hold, as they do where the gate clones.
 *
 * <p>What git and the other side said is returned as it came, for a caller to sort: it can hold
 * anything, so it is never shown.
 */
public final class SourceRemote {

    private static final String HEADS = "refs/heads/";

    /** The reference a scratch repository offers a source's files by. */
    private static final String FILES = "refs/porelo/files";

    private final CommandRunner runner;

    private final GitCredentials lending;

    private final UnaryOperator<Map<String, String>> bounding;

    private final Duration limit;

    /**
     * Creates it.
     *
     * @param runner Runs git, without ever asking a person.
     * @param lending Lends what an address needs.
     * @param bounding Adds to a command's environment what keeps it from waiting for a connection.
     * @param limit How long one command may take.
     */
    public SourceRemote(
            final CommandRunner runner,
            final GitCredentials lending,
            final UnaryOperator<Map<String, String>> bounding,
            final Duration limit) {
        this.runner = runner;
        this.lending = lending;
        this.bounding = bounding;
        this.limit = limit;
    }

    /**
     * What one question came to.
     *
     * @param answered Whether git succeeded.
     * @param output What it wrote, when it did.
     * @param said What git and the other side said when it did not; never shown.
     * @param late Whether the time ran out.
     */
    public record Reply(boolean answered, String output, String said, boolean late) {

        /** Never the other side's words. */
        @Override
        public String toString() {
            return "Reply[answered=" + answered + ", late=" + late + "]";
        }
    }

    /**
     * A repository's branches.
     *
     * @param reply How the question ended.
     * @param commits Each branch's commit, by its name without {@code refs/heads/}.
     * @param defaultBranch The branch its {@code HEAD} names, or {@code null}.
     */
    public record Branches(
            Reply reply, Map<String, String> commits, @Nullable String defaultBranch) {

        /** Constructor. */
        public Branches {
            commits = Map.copyOf(commits);
        }
    }

    /** How bringing a branch's files ended. */
    public enum Bringing {
        /** They are in the repository asked for. */
        BROUGHT,
        /** The address could not be read. */
        UNREAD,
        /** They hold a submodule or its settings, and were left where they are. */
        SUBMODULE,
        /** They are more than a checkout takes, and were left where they are. */
        TOO_LARGE,
        /** They were read, and the repository did not take them. */
        NOT_TAKEN
    }

    /**
     * A branch's files.
     *
     * @param state How it ended.
     * @param reply What the address answered.
     * @param commit The branch's commit, or "" when it was not read.
     * @param tree The commit's tree, or "" when it was not read.
     */
    public record Brought(Bringing state, Reply reply, String commit, String tree) {}

    /** Whether a repository holds a commit. */
    public enum Holding {
        /** It does. */
        HOLDS,
        /** It answered, and does not. */
        LACKS,
        /** It could not be asked. */
        UNASKED
    }

    /**
     * Asks for branches.
     *
     * @param address The address, judged by {@link SourceInputs#address}.
     * @param branches The branches asked for; none for all of them.
     * @return What it answered; a name git takes for no branch is left out.
     */
    public Branches branches(final String address, final List<String> branches) {
        final List<String> asked = new ArrayList<>(List.of("ls-remote", "--symref"));
        asked.addAll(List.of("--end-of-options", address, "HEAD"));
        if (branches.isEmpty()) {
            asked.add(HEADS + "*");
        } else {
            branches.forEach(branch -> asked.add(SourceInputs.branch(branch)));
        }
        try (Scratch scratch = new Scratch()) {
            final Reply reply = reach(scratch, address, false, asked);
            final Map<String, String> commits = new TreeMap<>();
            String named = null;
            for (final String line : reply.output().lines().toList()) {
                final int tab = line.indexOf('\t');
                if (tab < 0) {
                    continue;
                }
                final String value = line.substring(0, tab);
                final String ref = line.substring(tab + 1);
                if (ref.equals("HEAD") && value.startsWith("ref: " + HEADS)) {
                    named = taken(value.substring("ref: ".length()));
                } else if (value.matches("[0-9a-f]{40}|[0-9a-f]{64}")) {
                    final String branch = taken(ref);
                    if (branch != null) {
                        commits.put(branch, value);
                    }
                }
            }
            return new Branches(reply, commits, named);
        }
    }

    /** A branch's name from its reference, or {@code null} for what is none. */
    private static @Nullable String taken(final String ref) {
        if (!ref.startsWith(HEADS)) {
            return null;
        }
        final String name = ref.substring(HEADS.length());
        try {
            SourceInputs.branch(name);
            return name;
        } catch (final SourceInputs.NotAllowed ex) {
            return null;
        }
    }

    /**
     * Asks whether a repository holds a commit in its history.
     *
     * @param address The address, judged by {@link SourceInputs#address}.
     * @param branch The branch the commit should be on, or {@code null} for any.
     * @param commit The commit.
     * @return Whether it does.
     */
    public Holding holds(final String address, final @Nullable String branch, final String commit) {
        SourceInputs.commit(commit);
        final Branches tips = branches(address, branch == null ? List.of() : List.of(branch));
        if (!tips.reply().answered()) {
            return Holding.UNASKED;
        }
        if (tips.commits().containsValue(commit)) {
            return Holding.HOLDS;
        }
        if (tips.commits().isEmpty()) {
            return Holding.LACKS;
        }
        try (Scratch scratch = new Scratch()) {
            // The commits alone: the question is about the history, not about files.
            final List<String> fetch =
                    new ArrayList<>(
                            List.of(
                                    "fetch",
                                    "--quiet",
                                    "--no-tags",
                                    "--no-write-fetch-head",
                                    "--filter=tree:0",
                                    "--end-of-options",
                                    address));
            if (branch == null) {
                fetch.add("+" + HEADS + "*:refs/source/*");
            } else {
                fetch.add("+" + SourceInputs.branch(branch) + ":refs/source/branch");
            }
            if (!reach(scratch, address, false, fetch).answered()) {
                return Holding.UNASKED;
            }
            final CommandResult holding =
                    runner.run(
                            scratch.git(
                                    "for-each-ref",
                                    "--count=1",
                                    "--contains=" + commit,
                                    "--format=%(refname)",
                                    "refs/source/"));
            return holding.successful() && !holding.standardOutput().isBlank()
                    ? Holding.HOLDS
                    : Holding.LACKS;
        }
    }

    /**
     * Brings the files of a branch into a repository on this machine, and none of its commits: what
     * they say stays at the source. The repository gets the tree alone, which no reference names,
     * and nothing in it names the address.
     *
     * @param address The address, judged by {@link SourceInputs#address}.
     * @param branch The branch.
     * @param into The repository.
     * @return How it ended.
     */
    public Brought bring(final String address, final String branch, final Path into) {
        try (Scratch scratch = new Scratch()) {
            final boolean[] large = new boolean[1];
            final Reply reply =
                    BoundedFetch.run(
                            scratch.directory(),
                            SubtreeCheckout.MOST_BYTES,
                            large,
                            () ->
                                    reach(
                                            scratch,
                                            address,
                                            false,
                                            List.of(
                                                    "fetch",
                                                    "--quiet",
                                                    "--no-tags",
                                                    "--no-write-fetch-head",
                                                    "--recurse-submodules=no",
                                                    "--depth=1",
                                                    "--end-of-options",
                                                    address,
                                                    "+"
                                                            + SourceInputs.branch(branch)
                                                            + ":refs/source/branch")));
            if (large[0] || BoundedFetch.size(scratch.directory()) > SubtreeCheckout.MOST_BYTES) {
                return new Brought(Bringing.TOO_LARGE, new Reply(false, "", "", false), "", "");
            }
            if (reply == null) {
                throw new GateException("git could not fetch the source's files");
            }
            if (!reply.answered()) {
                return new Brought(Bringing.UNREAD, reply, "", "");
            }
            final List<String> ids =
                    runner.runOrFail(
                                    scratch.git(
                                            "rev-parse",
                                            "refs/source/branch^{commit}",
                                            "refs/source/branch^{tree}"))
                            .standardOutput()
                            .lines()
                            .toList();
            final String commit = ids.getFirst();
            final String tree = ids.getLast();
            final List<String> submodules = new ArrayList<>();
            runner.streamOutput(
                            scratch.git("ls-tree", "-r", "--full-tree", tree),
                            line -> {
                                // A name git quotes ends with the quote.
                                final String path =
                                        line.endsWith("\"")
                                                ? line.substring(0, line.length() - 1)
                                                : line;
                                if (line.startsWith("160000 ")
                                        || path.endsWith("\t.gitmodules")
                                        || path.endsWith("/.gitmodules")) {
                                    submodules.add(line);
                                }
                            })
                    .orFail();
            if (!submodules.isEmpty()) {
                return new Brought(Bringing.SUBMODULE, reply, commit, tree);
            }
            // The tree alone is offered: no commit is left that a reference names, and no cut
            // history that would have to be brought along.
            runner.runOrFail(scratch.git("update-ref", FILES, tree));
            runner.runOrFail(scratch.git("update-ref", "-d", "refs/source/branch"));
            scratch.uncut();
            final boolean taken =
                    runner.run(taking(scratch, into)).successful()
                            && runner.run(
                                            Command.of(
                                                    "git",
                                                    "-C",
                                                    into.toString(),
                                                    "cat-file",
                                                    "-e",
                                                    tree + "^{tree}"))
                                    .successful();
            return new Brought(taken ? Bringing.BROUGHT : Bringing.NOT_TAKEN, reply, commit, tree);
        }
    }

    /** Takes the offered tree from the scratch repository, by its path alone. */
    private static Command taking(final Scratch scratch, final Path into) {
        final List<String> all = new ArrayList<>(List.of("git"));
        all.addAll(SourceInputs.OPTIONS);
        all.addAll(
                List.of(
                        "-c",
                        "core.hooksPath=/dev/null",
                        "-c",
                        "gc.auto=0",
                        "-c",
                        "maintenance.auto=false",
                        "-c",
                        "fetch.negotiationAlgorithm=noop",
                        "-C",
                        into.toString(),
                        "fetch",
                        "--quiet",
                        "--no-tags",
                        "--no-write-fetch-head",
                        "--recurse-submodules=no",
                        "--end-of-options",
                        scratch.directory.toString(),
                        FILES));
        return Command.of(all)
                .withEnvironment(SourceInputs.environment(scratch.directory.toString()));
    }

    /**
     * Asks whether a repository takes a push from the person, by one that sends nothing.
     *
     * <p>It shows what the other side answers when a push begins: whether it lets this person push
     * at all. A hook or a protected branch judges only a push that is sent.
     *
     * @param address The address, judged by {@link SourceInputs#address}.
     * @param branch A branch that is not there yet.
     * @return How it ended.
     */
    public Reply pushOffered(final String address, final String branch) {
        final String ref = SourceInputs.branch(branch);
        try (Scratch scratch = new Scratch()) {
            final String tree =
                    runner.runOrFail(scratch.git("mktree").withInput("")).standardOutput().strip();
            final String commit =
                    runner.runOrFail(
                                    scratch.git("commit-tree", tree, "-m", "check")
                                            .withEnvironment(
                                                    Map.of(
                                                            "GIT_AUTHOR_NAME", "porelo",
                                                            "GIT_AUTHOR_EMAIL", "porelo@localhost",
                                                            "GIT_COMMITTER_NAME", "porelo",
                                                            "GIT_COMMITTER_EMAIL",
                                                                    "porelo@localhost")))
                            .standardOutput()
                            .strip();
            return reach(
                    scratch,
                    address,
                    true,
                    List.of(
                            "push",
                            "--dry-run",
                            "--quiet",
                            "--no-verify",
                            "--no-signed",
                            "--recurse-submodules=no",
                            "--end-of-options",
                            address,
                            commit + ":" + ref));
        }
    }

    /** Runs one command that reaches the address, with what is lent for exactly that address. */
    Reply reach(
            final Scratch scratch,
            final String address,
            final boolean push,
            final List<String> arguments) {
        try (GitCredentials.Lease lease =
                push ? lending.forPush(address) : lending.forUrl(address)) {
            final Map<String, String> environment =
                    new LinkedHashMap<>(bounding.apply(lease.environment()));
            environment.putAll(SourceInputs.environment(address));
            final CommandResult result =
                    runner.run(
                            scratch.git(lease.arguments(), arguments)
                                    .withEnvironment(environment)
                                    .withTimeout(limit));
            return new Reply(
                    result.successful(),
                    result.successful() ? result.standardOutput() : "",
                    result.successful()
                            ? ""
                            : result.standardError() + "\n" + result.standardOutput(),
                    false);
        } catch (final CommandException ex) {
            if (ex.limit() != null) {
                return new Reply(false, "", "", true);
            }
            throw ex;
        }
    }

    /** A bare repository only Porelo wrote, removed with what it fetched. */
    final class Scratch implements AutoCloseable {

        private final Path directory;

        Scratch() {
            try {
                // Made for its owner alone.
                directory = Files.createTempDirectory("porelo-source-");
            } catch (final IOException ex) {
                throw new UncheckedIOException("Cannot make a folder to ask a source from", ex);
            }
            try {
                runner.runOrFail(git("init", "--quiet", "--bare", "--template="));
            } catch (final RuntimeException ex) {
                close();
                throw ex;
            }
        }

        Path directory() {
            return directory;
        }

        Command git(final String... arguments) {
            return git(List.of(), List.of(arguments));
        }

        Command git(final List<String> lent, final List<String> arguments) {
            final List<String> all = new ArrayList<>(List.of("git"));
            all.addAll(SourceInputs.OPTIONS);
            all.addAll(
                    List.of(
                            "-c",
                            "http.followRedirects=false",
                            "-c",
                            "core.hooksPath=/dev/null",
                            "-c",
                            "core.alternateRefsPrefixes=refs/none/",
                            "-c",
                            "gc.auto=0",
                            "-c",
                            "maintenance.auto=false"));
            all.addAll(lent);
            all.addAll(List.of("--git-dir", directory.toString()));
            all.addAll(arguments);
            return Command.of(all).in(directory);
        }

        /** A command that reaches nobody, read by no one's settings: what it makes is the same. */
        Command own(final String... arguments) {
            return git(arguments)
                    .withEnvironment(
                            Map.of(
                                    "GIT_CONFIG_NOSYSTEM", "1",
                                    "GIT_CONFIG_GLOBAL", "/dev/null",
                                    "GIT_NO_REPLACE_OBJECTS", "1",
                                    "GIT_NO_LAZY_FETCH", "1"));
        }

        /** Lets this repository read another's objects; nothing of it is sent by that. */
        void reading(final Path repository) {
            try {
                Files.writeString(
                        directory.resolve("objects/info/alternates"),
                        repository.toAbsolutePath().resolve("objects") + "\n");
            } catch (final IOException ex) {
                throw new UncheckedIOException("Cannot read the mirror from " + directory, ex);
            }
        }

        /** Forgets that the fetched history was cut, once no reference names a commit of it. */
        void uncut() {
            try {
                Files.deleteIfExists(directory.resolve("shallow"));
            } catch (final IOException ex) {
                throw new UncheckedIOException("Cannot prepare a source's files", ex);
            }
        }

        @Override
        public void close() {
            try {
                Files.walkFileTree(
                        directory,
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
                throw new UncheckedIOException("Cannot remove " + directory, ex);
            }
        }
    }
}
