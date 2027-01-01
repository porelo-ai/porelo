package org.fuin.porelo.organization.gittree;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.DosFileAttributeView;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.process.ReadTimings;
import org.fuin.porelo.core.process.WindowsSsh;
import org.fuin.porelo.organization.OrganizationQuestions;
import org.fuin.porelo.organization.OrganizationQuestions.Refused;
import org.fuin.porelo.organization.OrganizationUnreachable;
import org.fuin.porelo.organization.access.CommitSigning;
import org.fuin.porelo.organization.access.FetchAccess;
import org.fuin.porelo.organization.access.ProjectFiles;
import org.fuin.porelo.vault.CardException;
import org.fuin.porelo.vault.PersonCard;
import org.fuin.porelo.vault.RegistryText;
import org.fuin.porelo.vault.SshSignature;
import org.fuin.porelo.wire.HostSystem;
import org.fuin.porelo.wire.OwnerOnlyFolder;
import org.jspecify.annotations.Nullable;

/**
 * An owned bare clone in a scratch directory: only objects come over, so nothing of a checkout's or
 * the caller's configuration, hooks or environment changes what it reads.
 */
final class TreeRepository implements AutoCloseable {

    /**
     * What git, and the forges behind it, say of a repository that is not there. Anything else that
     * fails is unreachable: never read as no.
     */
    private static final java.util.regex.Pattern NOT_THERE =
            java.util.regex.Pattern.compile(
                    "(?i)repository not found|cannot find repository|repository '[^']*' not found|repository does not exist"
                            + "|does not appear to be a git repository");

    /** Only what fetches an organization's repository; {@code ext::} would run a program. */
    /** What git says of a repository that lacks the branch: it was reached, and holds nothing. */
    private static final Pattern NO_BRANCH = Pattern.compile("couldn't find remote ref");

    /** Where a checkout keeps the commit it was last filled up to. */
    private static final String PLACED = "refs/remotes/origin/main";

    /** What git and ssh-keygen say when a signature could not be made, as against anything else. */
    private static final Pattern NOT_SIGNED =
            Pattern.compile(
                    "(?i)failed to sign|signing failed|agent|public key|couldn't sign|load key|no such"
                            + " identity");

    /** The program every read and write here starts. */
    static final String GIT = "git";

    /** The program git checks and makes signatures with. */
    static final String SSH_KEYGEN = "ssh-keygen";

    private static final String PROTOCOLS = "file:ssh:https";

    private static final String BRANCH = "refs/heads/main";

    static final int LIMIT = 1024 * 1024;

    private static final String CHANGE_ID = "Porelo-Change-Id";

    /**
     * The trailer of a commit that changes no file and signs one anew: it counts as that file's
     * newest change, judged by its signer as any change is.
     */
    private static final String SIGNS_ANEW = "Porelo-Signs-Anew";

    /** A line of {@code rev-list}: a commit, and with {@code --parents} its parents after it. */
    private static final Pattern LISTED =
            Pattern.compile("(?:[0-9a-f]{40}|[0-9a-f]{64})(?: (?:[0-9a-f]{40}|[0-9a-f]{64}))*");

    private final Path scratch;

    private final Path repository;

    private final CommandRunner runner;

    /** The commits, folders and files read, through one git while this repository is open. */
    private final TreeObjects objects;

    /** The keys that verifiably signed the commits asked about; a commit never changes. */
    private final Map<String, String> knownSigners = new java.util.HashMap<>();

    private String branch = BRANCH;

    /** The program Windows' git checks signatures with, once it is found. */
    private @Nullable String keygen;

    /** The git directory of the checkout a borrowing reads, or {@code null} for an own clone. */
    private @Nullable Path borrowed;

    private TreeRepository(final Path scratch, final CommandRunner runner) {
        this(scratch, scratch.resolve("organization.git"), runner);
    }

    private TreeRepository(final Path scratch, final Path repository, final CommandRunner runner) {
        this.scratch = scratch;
        this.repository = repository;
        this.runner = runner;
        this.objects = new TreeObjects(runner, () -> command(Map.of(), "cat-file", "--batch"));
    }

    /**
     * Reads a repository where it stands, with nothing fetched. Closing it leaves the repository;
     * naming the directory to git means it does not mind who owns it.
     *
     * @param repository The git directory.
     * @param runner How git runs.
     * @return The repository to read.
     * @throws IOException When the scratch directory cannot be made.
     */
    static TreeRepository standing(final Path repository, final CommandRunner runner)
            throws IOException {
        return new TreeRepository(scratch(runner), repository, runner);
    }

    /** The folder everything here starts with, made only where the programs it needs are there. */
    private static Path scratch(final CommandRunner runner) throws IOException {
        requirePrograms(runner);
        return OwnerOnlyFolder.create("porelo-organization-");
    }

    /** Refuses a computer without the programs everything here needs. */
    static void requirePrograms(final CommandRunner runner) {
        GitPrograms.require(HostSystem.current(), System::getenv, () -> MacTools.missing(runner));
    }

    /**
     * Returns the git directory a person's checkout keeps its branches and objects in: the
     * checkout's own, or for a {@code git worktree} the one it shares. Read from the files alone,
     * so that nothing of the checkout's configuration runs.
     *
     * @param checkout The checkout's top directory.
     * @return The git directory.
     * @throws Refused {@code usage} when it is no checkout, a shallow one, or another account's.
     * @throws IOException When it cannot be read.
     */
    static Path checkoutDirectory(final Path checkout) throws IOException {
        try {
            final java.nio.file.attribute.UserPrincipal self =
                    checkout.getFileSystem()
                            .getUserPrincipalLookupService()
                            .lookupPrincipalByName(System.getProperty("user.name", ""));
            final Path top = checkout.toRealPath();
            final Path dotGit = top.resolve(".git");
            ours(top, self, checkout);
            ours(dotGit, self, checkout);
            final Path own;
            if (Files.isDirectory(dotGit, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                own = dotGit;
            } else if (Files.isRegularFile(dotGit, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                    && Files.size(dotGit) < 4096) {
                final String line = Files.readString(dotGit, StandardCharsets.UTF_8).strip();
                if (!line.startsWith("gitdir: ")) {
                    throw noCheckout(checkout);
                }
                own = top.resolve(line.substring(8)).toRealPath();
                ours(own, self, checkout);
            } else {
                throw noCheckout(checkout);
            }
            Path common = own;
            final Path named = own.resolve("commondir");
            if (Files.isRegularFile(named, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                    && Files.size(named) < 4096) {
                common =
                        own.resolve(Files.readString(named, StandardCharsets.UTF_8).strip())
                                .toRealPath();
            }
            ours(common, self, checkout);
            if (!Files.isDirectory(
                    common.resolve("objects"), java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                throw noCheckout(checkout);
            }
            if (Files.exists(common.resolve("shallow"), java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                throw new Refused(
                        Refused.USAGE,
                        "the checkout at " + checkout + " is shallow and cannot prove its history",
                        null);
            }
            return common;
        } catch (java.nio.file.InvalidPathException
                | java.nio.charset.MalformedInputException
                | java.nio.file.NoSuchFileException ex) {
            throw noCheckout(checkout);
        }
    }

    /** Refuses what another account owns: a checkout signs only for whoever keeps it. */
    private static void ours(
            final Path path, final java.nio.file.attribute.UserPrincipal self, final Path checkout)
            throws IOException {
        if (!Files.exists(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            throw noCheckout(checkout);
        }
        if (!Files.getOwner(path, java.nio.file.LinkOption.NOFOLLOW_LINKS).equals(self)) {
            throw new Refused(
                    Refused.USAGE,
                    "the checkout at " + checkout + " belongs to another account",
                    null);
        }
    }

    private static Refused noCheckout(final Path checkout) {
        return new Refused(Refused.USAGE, checkout + " is no git checkout", null);
    }

    /**
     * Reads a person's checkout through a scratch repository that borrows its objects and starts at
     * its {@code main}. Git runs on the scratch repository alone, so the checkout's configuration,
     * hooks and address rewrites have no say, and nothing is written into it until {@link
     * #handBack}.
     *
     * @param checkout The checkout's git directory, from {@link #checkoutDirectory}.
     * @param runner How git runs.
     * @return The repository to read.
     * @throws Refused {@code usage} when the checkout is another account's, {@code refused-state}
     *     when it has no main.
     * @throws IOException When the scratch repository cannot be made.
     */
    static TreeRepository borrowing(final Path checkout, final CommandRunner runner)
            throws IOException {
        final TreeRepository clone = new TreeRepository(scratch(runner), runner);
        try {
            final Path template = Files.createDirectory(clone.scratch.resolve("empty-template"));
            if (!clone.git(
                            "init",
                            "-q",
                            "--bare",
                            "--template=" + template,
                            clone.repository.toString())
                    .successful()) {
                throw new IOException("cannot make the scratch repository");
            }
            final Path alternates = clone.repository.resolve("objects/info/alternates");
            Files.createDirectories(alternates.getParent());
            Files.writeString(
                    alternates, checkout.resolve("objects") + "\n", StandardCharsets.UTF_8);
            final CommandResult main =
                    new TreeRepository(clone.scratch, checkout, runner)
                            .git(
                                    "rev-parse",
                                    "--verify",
                                    "-q",
                                    "--end-of-options",
                                    BRANCH + "^{commit}");
            if (!main.successful()) {
                throw new Refused(
                        Refused.REFUSED_STATE,
                        "the checkout at " + checkout + " has no main",
                        null);
            }
            clone.require("update-ref", BRANCH, main.standardOutput().strip());
            clone.borrowed = checkout;
            return clone;
        } catch (IOException | RuntimeException ex) {
            clone.close();
            throw ex;
        }
    }

    /**
     * Returns the address the borrowed checkout's {@code origin} names.
     *
     * @return It, or "" when it names none.
     */
    String origin() {
        final CommandResult named =
                new TreeRepository(scratch, borrowed(), runner)
                        .git("config", "--no-includes", "--get-all", "remote.origin.url");
        // Git fetches from the first of several.
        return named.successful()
                ? named.standardOutput().lines().findFirst().orElse("").strip()
                : "";
    }

    /**
     * Puts a commit made here into the borrowed checkout and moves its {@code main} to it, if main
     * still stands where it was read. Only the one object and the one ref are written.
     *
     * @param commit The commit, made here on the checkout's main.
     * @param read Where the checkout's main stood when it was read.
     * @return Whether the checkout's main moved; it did not when the person moved it meanwhile.
     * @throws IOException When the commit cannot be written.
     */
    boolean handBack(final String commit, final String read) throws IOException {
        final Path object = scratch.resolve("commit");
        Files.writeString(
                object,
                require("cat-file", "commit", "--end-of-options", commit),
                StandardCharsets.UTF_8);
        final TreeRepository there = new TreeRepository(scratch, borrowed(), runner);
        // A checkout moved meanwhile gets nothing, not even the object: a fetch brings it.
        final CommandResult standing = there.git("rev-parse", "--verify", "-q", BRANCH);
        if (!standing.successful() || !standing.standardOutput().strip().equals(read)) {
            return false;
        }
        final String written =
                written(
                                there.git(
                                        "hash-object",
                                        "-t",
                                        "commit",
                                        "-w",
                                        "--no-filters",
                                        "--",
                                        object.toString()))
                        .strip();
        if (!written.equals(commit)) {
            throw new IOException("the signed commit did not come over whole");
        }
        // Its reflog says what moved main, as git's own commands do.
        return there.git("update-ref", "-m", "porelo: signed porelo.yml anew", BRANCH, commit, read)
                .successful();
    }

    /**
     * Returns where a repository's {@code main} stands, without fetching it.
     *
     * @param address The repository.
     * @param access What the question may use.
     * @return Its commit, or "" when it has no main.
     * @throws OrganizationUnreachable When it does not answer.
     */
    String mainAt(final String address, final FetchAccess access) throws IOException {
        try (FetchAccess.Lease lease = access.lend(address)) {
            final List<String> arguments = new ArrayList<>(lease.arguments());
            arguments.addAll(List.of("ls-remote", "--", address, BRANCH));
            final CommandResult asked = ask(access, lease, arguments);
            if (!asked.successful()) {
                throw GitFailures.fromGit(
                        "the repository cannot be reached", asked.standardError(), lease.lent());
            }
            return asked.standardOutput()
                    .lines()
                    .map(line -> line.split("\t", 2)[0])
                    .findFirst()
                    .orElse("");
        }
    }

    /**
     * Returns the commits on this main that a commit does not hold, newest first.
     *
     * @param other The commit.
     * @return Them, or empty when the commit is not here at all.
     */
    Optional<List<String>> onlyHere(final String other) {
        if (!git("cat-file", "-e", "--end-of-options", other + "^{commit}").successful()) {
            return Optional.empty();
        }
        return Optional.of(
                requireLines(true, "rev-list", "--end-of-options", branch, "^" + other, "--"));
    }

    private Path borrowed() {
        final Path checkout = borrowed;
        if (checkout == null) {
            throw new IllegalStateException("no checkout is borrowed");
        }
        return checkout;
    }

    /**
     * Fetches the repository's main branch into a new scratch clone, removed again on failure.
     *
     * @param address Where the repository is.
     * @param runner How git runs.
     * @param access What the fetch may use, lent for its length.
     * @return The clone.
     * @throws IOException When it cannot be fetched.
     */
    static TreeRepository fetch(
            final String address, final CommandRunner runner, final FetchAccess access)
            throws IOException {
        return ReadTimings.measure(
                ReadTimings.Phase.FETCH, () -> fetched(address, runner, access, false));
    }

    /** As {@link #fetch}, right after the repository's host answered another question. */
    static TreeRepository fetchAnswered(
            final String address, final CommandRunner runner, final FetchAccess access)
            throws IOException {
        return ReadTimings.measure(
                ReadTimings.Phase.FETCH, () -> fetched(address, runner, access, true));
    }

    private static TreeRepository fetched(
            final String address,
            final CommandRunner runner,
            final FetchAccess access,
            final boolean answered)
            throws IOException {
        final TreeRepository clone = new TreeRepository(scratch(runner), runner);
        try {
            clone.fill(address, access, answered);
            return clone;
        } catch (IOException | RuntimeException ex) {
            if (!Thread.currentThread().isInterrupted())
                ReadTimings.result(ReadTimings.Result.UNREACHABLE);
            clone.close();
            throw ex;
        }
    }

    /** Fetches the repository's declared default branch, rather than the organization's main. */
    static TreeRepository fetchDefault(
            final String address, final CommandRunner runner, final FetchAccess access)
            throws IOException {
        return ReadTimings.measure(
                ReadTimings.Phase.FETCH, () -> fetchedDefault(address, runner, access));
    }

    private static TreeRepository fetchedDefault(
            final String address, final CommandRunner runner, final FetchAccess access)
            throws IOException {
        final TreeRepository clone = new TreeRepository(scratch(runner), runner);
        try {
            try (FetchAccess.Lease lease = access.lend(address)) {
                final List<String> arguments = new ArrayList<>(lease.arguments());
                arguments.addAll(List.of("ls-remote", "--symref", "--", address, "HEAD"));
                final CommandResult head = clone.ask(access, lease, arguments);
                final String ref =
                        head.standardOutput()
                                .lines()
                                .filter(
                                        line ->
                                                line.startsWith("ref: refs/heads/")
                                                        && line.endsWith("\tHEAD"))
                                .map(line -> line.substring(5, line.length() - 5))
                                .findFirst()
                                .orElse("");
                if (!head.successful()
                        || ref.isEmpty()
                        || !clone.git("check-ref-format", ref).successful()) {
                    throw new OrganizationUnreachable(
                            "the repository cannot name its default branch");
                }
                clone.branch = ref;
            }
            clone.fill(address, access, true);
            return clone;
        } catch (IOException | RuntimeException ex) {
            if (!Thread.currentThread().isInterrupted())
                ReadTimings.result(ReadTimings.Result.UNREACHABLE);
            clone.close();
            throw ex;
        }
    }

    /**
     * Makes a scratch clone holding nothing, for the founding commit of an empty repository, or
     * says that the repository holds its branch already.
     *
     * @param address Where the repository is.
     * @param runner How git runs.
     * @param access What the asking may use, lent for its length.
     * @return The clone, or empty when the repository holds anything.
     * @throws IOException When the repository cannot be asked.
     */
    static Optional<TreeRepository> founding(
            final String address, final CommandRunner runner, final FetchAccess access)
            throws IOException {
        final TreeRepository clone = new TreeRepository(scratch(runner), runner);
        try {
            final Path template = Files.createDirectory(clone.scratch.resolve("empty-template"));
            if (!clone.git(
                            "init",
                            "-q",
                            "--bare",
                            "--template=" + template,
                            clone.repository.toString())
                    .successful()) {
                throw new IOException("cannot make the organization's clone");
            }
            try (FetchAccess.Lease lease = access.lend(address)) {
                final List<String> arguments = new ArrayList<>(lease.arguments());
                arguments.addAll(List.of("ls-remote", "--", address));
                final CommandResult asked = clone.ask(access, lease, arguments);
                if (notThere(asked.standardError())) {
                    throw new Refused(
                            Refused.NO_REPOSITORY,
                            "the organization's repository does not exist: make it on the forge"
                                    + " first, empty",
                            null);
                }
                if (!asked.successful()) {
                    throw GitFailures.fromGit(
                            "cannot read the organization's repository",
                            asked.standardError(),
                            lease.lent());
                }
                if (!asked.standardOutput().isBlank()) {
                    clone.close();
                    return Optional.empty();
                }
            }
            return Optional.of(clone);
        } catch (IOException | RuntimeException ex) {
            clone.close();
            throw ex;
        }
    }

    private void fill(final String address, final FetchAccess access, final boolean answered)
            throws IOException {
        final Path template = Files.createDirectory(scratch.resolve("empty-template"));
        final CommandResult init =
                git("init", "-q", "--bare", "--template=" + template, repository.toString());
        if (!init.successful()) {
            throw new IOException("cannot make the organization's clone");
        }
        try (FetchAccess.Lease lease = access.lend(address)) {
            if (!answered) {
                final CommandResult asked = greeted(address, access, lease);
                if (!asked.successful()) {
                    throw GitFailures.fromGit(
                            "cannot read the organization's repository",
                            asked.standardError(),
                            lease.lent());
                }
            }
            final List<String> arguments = new ArrayList<>(lease.arguments());
            arguments.addAll(
                    List.of(
                            "fetch",
                            "-q",
                            "--no-tags",
                            "--no-recurse-submodules",
                            "--update-shallow",
                            "--",
                            address,
                            branch + ":" + branch));
            final CommandResult fetched = read(lease, arguments);
            if (!fetched.successful() && NO_BRANCH.matcher(fetched.standardError()).find()) {
                throw new OrganizationUnreachable.Empty(
                        "the organization's repository holds nothing yet");
            }
            if (!fetched.successful()) {
                throw GitFailures.fromGit(
                        "cannot read the organization's repository",
                        fetched.standardError(),
                        lease.lent());
            }
        }
    }

    /**
     * Transfers main into an initialized checkout using a self-contained bundle: no configuration,
     * alternates or hard links come over. FETCH_HEAD keeps the upstream's address rather than the
     * scratch directory's temporary name.
     */
    void copyTo(final Path checkout) throws IOException {
        final Path metadata = checkout.toAbsolutePath().resolve(".git");
        if (!Files.isDirectory(metadata)) {
            // Git would look for a repository around the scratch directory instead.
            throw new IOException("not an initialized checkout: " + checkout);
        }
        final TreeRepository destination = new TreeRepository(scratch, metadata, runner);
        // Only what is new, as a fetch brings it: the whole history each time would pile up.
        if (!moved(destination, checkout, destination.placed())
                && !moved(destination, checkout, null)) {
            throw new IOException("the revision judged cannot be copied into " + checkout);
        }
        if (!destination.git("update-ref", PLACED, tip()).successful()) {
            throw new IOException("the revision judged cannot be named in " + checkout);
        }
        Files.copy(
                repository.resolve("FETCH_HEAD"),
                metadata.resolve("FETCH_HEAD"),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }

    private @Nullable String placed() {
        final CommandResult at = git("rev-parse", "--verify", "-q", PLACED + "^{commit}");
        return at.successful() ? at.standardOutput().strip() : null;
    }

    private boolean moved(
            final TreeRepository destination, final Path checkout, final @Nullable String since)
            throws IOException {
        if (tip().equals(since)) {
            return true;
        }
        final Path bundle = scratch.resolve("checkout.bundle");
        final List<String> arguments =
                new ArrayList<>(List.of("bundle", "create", bundle.toString(), BRANCH));
        if (since != null) {
            if (!git("cat-file", "-e", "--end-of-options", since + "^{commit}").successful()) {
                return false;
            }
            arguments.add("^" + since);
        }
        if (!git(arguments.toArray(String[]::new)).successful()) {
            if (since != null) {
                return false;
            }
            throw new IOException("the revision judged cannot be bundled for " + checkout);
        }
        return destination.git("bundle", "unbundle", bundle.toString()).successful();
    }

    /** Whether what git wrote says the repository is not there, in any forge's words. */
    static boolean notThere(final String said) {
        return NOT_THERE.matcher(said).find();
    }

    /**
     * Leaves out what the forge said through git: it was just lent a token and can say it back.
     *
     * @param said What git wrote on its standard error.
     * @return Git's own lines.
     */
    static String gitsOwnWords(final String said) {
        // Nothing after a line of the server's error is git's: what follows may be the rest of what
        // the forge said, wrapped.
        final List<String> own = new ArrayList<>();
        for (final String line : said.lines().toList()) {
            if (line.contains("remote error:")) {
                break;
            }
            // Git quotes what the server answered, and a forge may answer with what it was sent.
            if (!line.stripLeading().startsWith("remote:")
                    && !line.contains("invalid server response")) {
                own.add(line);
            }
        }
        return String.join("\n", own).strip();
    }

    /**
     * Returns the first-parent line, oldest first, each with its parent.
     *
     * @param revision Where the line ends, or {@code null} for the branch's tip.
     * @return Each commit and its first parent, "" for the founding one.
     * @throws CardException When the history is shallow, and so proves nothing, or the revision is
     *     not on the line.
     */
    List<Map.Entry<String, String>> line(final @Nullable String revision) {
        return line(branch, revision, null);
    }

    /**
     * Returns the first-parent line of the given branch after a commit, oldest first.
     *
     * @param branch Where the line ends, a branch or its resolved tip.
     * @param since The commit whose history is excluded, or {@code null} for the whole line.
     * @return Each commit and its first parent, "" for the founding one.
     * @throws CardException When the history is shallow and so proves nothing.
     */
    List<Map.Entry<String, String>> lineAfter(final String branch, final @Nullable String since) {
        return line(branch, null, since);
    }

    private List<Map.Entry<String, String>> line(
            final String branch, final @Nullable String revision, final @Nullable String since) {
        if (!require("rev-parse", "--is-shallow-repository").strip().equals("false")) {
            throw new CardException("a shallow organization cannot prove its history");
        }
        final List<String> arguments =
                new ArrayList<>(
                        List.of(
                                "rev-list",
                                "--parents",
                                "--first-parent",
                                "--reverse",
                                "--end-of-options",
                                branch));
        if (since != null) {
            arguments.add("^" + since);
        }
        arguments.add("--");
        final List<Map.Entry<String, String>> line = new ArrayList<>();
        for (final String entry : requireLines(true, arguments.toArray(String[]::new))) {
            final String[] ancestry = entry.split(" ");
            line.add(Map.entry(ancestry[0], ancestry.length > 1 ? ancestry[1] : ""));
            if (ancestry[0].equals(revision)) {
                return List.copyOf(line);
            }
        }
        if (revision != null) {
            throw new CardException("the revision asked for is not on the organization's line");
        }
        return List.copyOf(line);
    }

    /**
     * Returns the paths a commit changed against its first parent.
     *
     * @param commit The commit.
     * @param parent Its first parent, or "" for the founding one.
     * @return The paths.
     */
    List<String> changed(final String commit, final String parent) {
        final List<String> diff =
                new ArrayList<>(
                        List.of(
                                "diff-tree",
                                "--no-commit-id",
                                "--no-renames",
                                "--name-only",
                                "-r",
                                "-z"));
        if (parent.isEmpty()) {
            diff.add("--root");
        }
        diff.add("--end-of-options");
        if (!parent.isEmpty()) {
            diff.add(parent);
        }
        diff.add(commit);
        // Splitting nothing answers one empty name, which is no file changed.
        return java.util.Arrays.stream(require(diff.toArray(String[]::new)).split("\u0000"))
                .filter(name -> !name.isEmpty())
                .toList();
    }

    /**
     * Returns the paths each commit of a line changed against its first parent, asked of one git
     * for the whole line.
     *
     * @param line The line, from {@link #line}.
     * @param wanted Which paths are kept.
     * @return Each commit's wanted paths.
     * @throws Refused {@code cannot-say} when git's answer is not whole or not of this line.
     */
    Map<String, List<String>> changed(
            final List<Map.Entry<String, String>> line, final Predicate<String> wanted) {
        if (line.isEmpty()) {
            return Map.of();
        }
        return TreeObjects.changed(
                runner,
                command(
                        Map.of(),
                        "log",
                        "--first-parent",
                        "--reverse",
                        "--diff-merges=first-parent",
                        "--root",
                        "--no-renames",
                        "--name-only",
                        "-z",
                        TreeObjects.FORMAT,
                        "--end-of-options",
                        line.getLast().getKey(),
                        "--"),
                line,
                wanted);
    }

    /**
     * Returns a commit's date, as its signer wrote it.
     *
     * @param commit The commit.
     * @return The date, ISO 8601.
     */
    String dated(final String commit) {
        return require("show", "-s", "--format=%cI", "--end-of-options", commit).strip();
    }

    /**
     * Returns a commit's subject.
     *
     * @param commit The commit.
     * @return Its first line.
     */
    String subject(final String commit) {
        return require("show", "-s", "--format=%s", "--end-of-options", commit).strip();
    }

    /**
     * Returns a commit's subject that names what was asked, so that an id asked again with anything
     * else is seen. A card or another long text goes in by its digest.
     *
     * @param subject What the change does.
     * @param asked What it was asked with.
     * @return The subject.
     */
    static String asked(final String subject, final @Nullable String... asked) {
        final StringBuilder named = new StringBuilder(subject).append(':');
        for (final String each : asked) {
            named.append(' ')
                    .append(
                            each != null && each.matches("[\\x21-\\x7e]{1,64}")
                                    ? each
                                    : digest(String.valueOf(each)));
        }
        return named.toString();
    }

    static String digest(final String text) {
        try {
            return java.util.HexFormat.of()
                    .formatHex(
                            java.security.MessageDigest.getInstance("SHA-256")
                                    .digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is not available", ex);
        }
    }

    /**
     * Returns the blob a regular file at this path is.
     *
     * @param commit The commit.
     * @param path The path.
     * @return The blob, or empty when the commit has no such path.
     * @throws CardException When the path holds anything but a regular file.
     */
    Optional<String> object(final String commit, final String path) {
        return objects.at(commit, path);
    }

    /**
     * Returns a blob's text.
     *
     * @param object The blob.
     * @return Its text.
     * @throws CardException When it is too large, or no UTF-8 text.
     */
    String text(final String object) {
        return ReadTimings.measure(ReadTimings.Phase.READ, () -> readText(object));
    }

    /**
     * Compares a file's text at two commits, whole text against whole text: the two blobs are all
     * git is given, and nothing of a repository can have a line left out.
     *
     * @param before The earlier commit.
     * @param after The later commit.
     * @param path The file, which both hold.
     * @return The changed lines with three unchanged ones around each change; none when the text is
     *     the same.
     * @throws CardException When either text cannot be read, or git's answer does not hold the
     *     difference.
     */
    List<ProjectFiles.Block> differences(
            final String before, final String after, final String path) {
        final String earlier = blob(before, path);
        final String later = blob(after, path);
        // Read for their bounds: what is no text, or too long, is refused and not compared.
        final String earlierText = text(earlier);
        final String laterText = text(later);
        if (earlier.equals(later)) {
            return List.of();
        }
        final List<ProjectFiles.Block> blocks =
                TextDifferences.read(
                        require(
                                "diff",
                                "--text",
                                "--no-ext-diff",
                                "--no-textconv",
                                "--no-renames",
                                "--no-color",
                                "--unified=3",
                                "--inter-hunk-context=0",
                                "--end-of-options",
                                earlier,
                                later));
        TextDifferences.check(earlierText, laterText, blocks);
        return blocks;
    }

    private String blob(final String commit, final String path) {
        return object(commit, path)
                .orElseThrow(() -> new CardException(commit + " holds no " + path));
    }

    private String readText(final String object) {
        final String text =
                new String(
                        objects.file(object, LIMIT)
                                .orElseThrow(() -> new CardException("the file exceeds 1 MiB")),
                        StandardCharsets.UTF_8);
        if (text.indexOf('�') >= 0) {
            throw new CardException("the file is not UTF-8 text");
        }
        return text;
    }

    /**
     * Returns the key that verifiably signed a commit.
     *
     * @param commit The commit.
     * @return The key, {@code ssh-ed25519 AAAA...}.
     * @throws CardException When it carries no signature that verifies against the key it names.
     * @throws IOException When the allowed-signers file cannot be written.
     */
    String signer(final String commit) throws IOException {
        final String known = knownSigners.get(commit);
        if (known != null) {
            return known;
        }
        final String key = claimedKey(new String(objects.commit(commit), StandardCharsets.UTF_8));
        final Path signers = scratch.resolve("allowed-signers");
        Files.writeString(
                signers, "signer namespaces=\"git\" " + key + "\n", StandardCharsets.UTF_8);
        final boolean verified =
                git(
                                "-c",
                                "gpg.ssh.allowedSignersFile=" + signers,
                                "verify-commit",
                                "--end-of-options",
                                commit)
                        .successful();
        if (!verified) {
            throw new CardException(
                    "the commit's signature does not verify against "
                            + PersonCard.fingerprint(key));
        }
        knownSigners.put(commit, key);
        return key;
    }

    private static String claimedKey(final String raw) {
        final StringBuilder signature = new StringBuilder();
        boolean collecting = false;
        for (final String line : raw.lines().toList()) {
            if (line.isEmpty()) {
                break;
            }
            if (line.startsWith("gpgsig ")) {
                collecting = true;
                signature.append(line.substring(7)).append('\n');
            } else if (collecting && line.startsWith(" ")) {
                signature.append(line.substring(1)).append('\n');
            } else {
                collecting = false;
            }
        }
        final byte[] blob = SshSignature.signerOf(signature.toString());
        if (blob == null) {
            throw new CardException("the commit has no readable SSH signature");
        }
        final String key = "ssh-ed25519 " + Base64.getEncoder().encodeToString(blob);
        PersonCard.fingerprint(key);
        return key;
    }

    /**
     * Returns the commit on the first-parent line that a person's key signed under this id.
     *
     * <p>Only the acting key counts: anybody with write access can write the words of an id into a
     * commit, and a change asked for again must not be answered by theirs.
     *
     * @param id The change's id.
     * @param fingerprint The acting key's fingerprint.
     * @return The commit, or empty when this key made no change under the id.
     * @throws IOException When a signature cannot be read.
     */
    Optional<String> changeNamed(final String id, final String fingerprint) throws IOException {
        // A change of two commits carries its id on both: it stands at the newer one.
        String newest = null;
        for (final String row :
                requireLines(
                        false,
                        "log",
                        "--first-parent",
                        "--format=%H %(trailers:key=" + CHANGE_ID + ",valueonly,separator=%x00)",
                        branch)) {
            final String[] fields = row.split(" ", 2);
            if (fields.length < 2 || !List.of(fields[1].split("\u0000")).contains(id)) {
                newest = null;
                continue;
            }
            if (newest == null) {
                newest = fields[0];
            }
            if (signedBy(fields[0], fingerprint)) {
                return Optional.of(newest);
            }
        }
        return Optional.empty();
    }

    /**
     * Returns the commits on the first-parent line that sign a file anew. A trailer anyone can
     * write: it only says which signature to judge, never that one is good.
     *
     * @param path The file.
     * @return The commits whose trailer names it.
     */
    java.util.Set<String> signingAnew(final String path) {
        return signingAnew(branch, path);
    }

    /**
     * Returns the commits on the given branch's first-parent line that sign a file anew.
     *
     * @param branch The branch or its resolved tip.
     * @param path The file.
     * @return The commits whose trailer names it; their signatures are still to be judged.
     */
    java.util.Set<String> signingAnew(final String branch, final String path) {
        // Each value framed by a NUL, which no trailer holds: a ',' in git's format ends the option
        // and leaves no separator, so two values ran together and a comma of a value's own split
        // it.
        final java.util.Set<String> commits = new java.util.HashSet<>();
        for (final String row :
                requireLines(
                        false,
                        "log",
                        "--first-parent",
                        "--format=%H %(trailers:key=" + SIGNS_ANEW + ",valueonly,separator=%x00)",
                        "--end-of-options",
                        branch,
                        "--")) {
            final String[] fields = row.split(" ", 2);
            if (fields.length == 2 && List.of(fields[1].split("\u0000")).contains(path)) {
                commits.add(fields[0]);
            }
        }
        return commits;
    }

    boolean signedBy(final String commit, final String fingerprint) throws IOException {
        try {
            return PersonCard.fingerprint(signer(commit)).equals(fingerprint);
        } catch (CardException ex) {
            return false;
        }
    }

    /**
     * Makes a signed commit on the branch's tip, in this clone alone.
     *
     * @param parent The tip, or "" for the founding commit.
     * @param files What changes: a path and its new text, or {@code null} to remove it.
     * @param subject The commit's subject.
     * @param id The change's id.
     * @param signing Whose agent signs.
     * @param key The key that signs.
     * @param login Who it is written as: the signature, not this, is what a reader checks.
     * @return The commit, which the branch now names.
     * @throws IOException When a file cannot be handed to git.
     * @throws CardException When git cannot make it, an agent refusing to sign among the causes.
     */
    String commit(
            final String parent,
            final Map<String, @Nullable String> files,
            final String subject,
            final String id,
            final CommitSigning signing,
            final String key,
            final String login)
            throws IOException {
        return commit(parent, files, subject, id, signing, key, login, null);
    }

    /**
     * Makes a signed commit as {@link #commit(String, Map, String, String, CommitSigning, String,
     * String)} does, and with no file changed, one that signs a file anew.
     *
     * @param parent The tip.
     * @param files What changes; empty to sign anew.
     * @param subject The commit's subject.
     * @param id The change's id.
     * @param signing Whose agent signs.
     * @param key The key that signs.
     * @param login Who it is written as.
     * @param signsAnew The file this commit signs anew, or {@code null}.
     * @return The commit, which the branch now names.
     * @throws IOException When a file cannot be handed to git.
     * @throws CardException When git cannot make it.
     */
    String commit(
            final String parent,
            final Map<String, @Nullable String> files,
            final String subject,
            final String id,
            final CommitSigning signing,
            final String key,
            final String login,
            final @Nullable String signsAnew)
            throws IOException {
        final Map<String, String> index =
                Map.of("GIT_INDEX_FILE", scratch.resolve("index").toString());
        if (!parent.isEmpty()) {
            written(git(index, "read-tree", parent));
        }
        final Path text = scratch.resolve("file");
        for (final Map.Entry<String, @Nullable String> file : files.entrySet()) {
            if (file.getValue() == null) {
                // Git asks for a work tree here though it touches none; this one stays empty.
                final Map<String, String> removing = new java.util.HashMap<>(index);
                removing.put("GIT_WORK_TREE", scratch.toString());
                written(git(removing, "update-index", "--force-remove", "--", file.getKey()));
                continue;
            }
            Files.writeString(text, file.getValue(), StandardCharsets.UTF_8);
            final String blob =
                    written(git("hash-object", "-w", "--no-filters", "--", text.toString()))
                            .strip();
            written(
                    git(
                            index,
                            "update-index",
                            "--add",
                            "--cacheinfo",
                            "100644," + blob + "," + file.getKey()));
        }
        final String tree = written(git(index, "write-tree")).strip();
        final Map<String, String> identity = new java.util.HashMap<>(signing.environment());
        final String email = login + "@users.noreply.invalid";
        identity.put("GIT_AUTHOR_NAME", login);
        identity.put("GIT_AUTHOR_EMAIL", email);
        identity.put("GIT_COMMITTER_NAME", login);
        identity.put("GIT_COMMITTER_EMAIL", email);
        final List<String> arguments =
                new ArrayList<>(List.of("-c", "user.signingkey=" + signingKey(signing, key)));
        if (HostSystem.current() == HostSystem.WINDOWS) {
            // Git's own does not reach Windows' agent, and this one checks no signature for git.
            arguments.addAll(List.of("-c", "gpg.ssh.program=" + WindowsSsh.ofSystem("ssh-keygen")));
        } else if (HostSystem.current() == HostSystem.MACOS) {
            // The system's own, which asks a key file's passphrase as the one that made it did.
            arguments.addAll(List.of("-c", "gpg.ssh.program=/usr/bin/ssh-keygen"));
        }
        arguments.addAll(List.of("commit-tree", "-S"));
        if (!parent.isEmpty()) {
            arguments.addAll(List.of("-p", parent));
        }
        arguments.addAll(
                List.of(
                        "-m",
                        subject
                                + "\n\n"
                                + CHANGE_ID
                                + ": "
                                + id
                                + "\n"
                                + (signsAnew == null ? "" : SIGNS_ANEW + ": " + signsAnew + "\n"),
                        tree));
        final CommandResult made = git(identity, arguments.toArray(String[]::new));
        if (!made.successful() && NOT_SIGNED.matcher(made.standardError()).find()) {
            throw new Refused(
                    Refused.NO_KEY,
                    "the ssh-agent did not sign with " + PersonCard.fingerprint(key),
                    null);
        }
        final String commit = written(made).strip();
        if (parent.isEmpty()) {
            written(git("update-ref", branch, commit));
        } else {
            written(git("update-ref", branch, commit, parent));
        }
        return commit;
    }

    /** What git is told to sign with: the key's own file, or the key itself through the agent. */
    private static String signingKey(final CommitSigning signing, final String key) {
        final Path file = signing.keyFiles().get(key);
        return file == null ? "key::" + key : file.toAbsolutePath().toString();
    }

    /**
     * Pushes the branch to the repository, as a plain step forward: never forced.
     *
     * @param address Where the repository is.
     * @param access What the push may use, lent for its length.
     * @return Whether it took it. Why not is not told: git's words may carry the address's secrets.
     * @throws IOException When the access cannot be lent.
     */
    boolean push(final String address, final FetchAccess access) throws IOException {
        return push(address, access, null);
    }

    /** Pushes only while the remote still stands at the base read, including across a rewind. */
    boolean push(final String address, final FetchAccess access, final @Nullable String base)
            throws IOException {
        try (FetchAccess.Lease lease = access.lend(address)) {
            final List<String> arguments = new ArrayList<>(lease.arguments());
            arguments.addAll(List.of("push", "-q", "--no-verify"));
            if (base != null) {
                arguments.add("--force-with-lease=" + branch + ":" + base);
            }
            arguments.addAll(List.of("--", address, branch + ":" + branch));
            return git(lease, arguments).successful();
        }
    }

    /**
     * Fetches the ref the organization's forge keeps a pull request's head at, never a URL supplied
     * by a pull request.
     */
    String proposal(final String address, final String ref, final FetchAccess access)
            throws IOException {
        try (FetchAccess.Lease lease = access.lend(address)) {
            final List<String> arguments = new ArrayList<>(lease.arguments());
            arguments.addAll(
                    List.of(
                            "fetch",
                            "-q",
                            "--no-tags",
                            "--",
                            address,
                            "+" + ref + ":refs/porelo/proposal"));
            if (!greeted(address, access, lease).successful()
                    || !read(lease, arguments).successful()) {
                throw new OrganizationUnreachable("the proposal's commit cannot be fetched");
            }
        }
        return tip("refs/porelo/proposal");
    }

    /** The full set of parents, so a merge can never masquerade as a person's single commit. */
    List<String> parents(final String commit) {
        final String text =
                require("show", "-s", "--format=%P", "--end-of-options", commit, "--").strip();
        return text.isEmpty() ? List.of() : List.of(text.split(" "));
    }

    /** Counts every commit the proposed head adds to main, including second-parent history. */
    long commitsBeyond(final String commit, final String main) {
        return Long.parseLong(
                require("rev-list", "--count", "--end-of-options", commit, "^" + main, "--")
                        .strip());
    }

    /** Points only this owned scratch clone at the commit a reader must judge. */
    void pointAt(final String commit) {
        require("update-ref", branch, commit);
    }

    /**
     * Reads a remote branch before a conditional update; absence and an unreachable forge differ.
     */
    String remoteTip(final String address, final String ref, final FetchAccess access)
            throws IOException {
        try (FetchAccess.Lease lease = access.lend(address)) {
            final List<String> arguments = new ArrayList<>(lease.arguments());
            arguments.addAll(List.of("ls-remote", "--", address, ref));
            final CommandResult result = ask(access, lease, arguments);
            if (!result.successful())
                throw new OrganizationUnreachable("the remote branch cannot be read");
            return result.standardOutput()
                    .lines()
                    .map(line -> line.split("\t", 2)[0])
                    .findFirst()
                    .orElse("");
        }
    }

    /**
     * Pushes the exact object only while the target still names the judged object (or is absent).
     */
    boolean pushLeased(
            final String address,
            final String commit,
            final String ref,
            final String expected,
            final FetchAccess access)
            throws IOException {
        try (FetchAccess.Lease lease = access.lend(address)) {
            final List<String> arguments = new ArrayList<>(lease.arguments());
            arguments.addAll(
                    List.of(
                            "push",
                            "-q",
                            "--no-verify",
                            "--force-with-lease=" + ref + ":" + expected,
                            "--",
                            address,
                            commit + ":" + ref));
            return git(lease, arguments).successful();
        }
    }

    /**
     * Returns the branch's tip.
     *
     * @return The commit.
     */
    String tip() {
        return tip(branch);
    }

    /**
     * Returns the given branch's tip.
     *
     * @param branch The branch.
     * @return The commit.
     */
    String tip(final String branch) {
        return require("rev-parse", "--verify", "--end-of-options", branch).strip();
    }

    /**
     * Whether a commit's history contains another commit, through any parent, including itself.
     *
     * @param commit The tip whose history is read.
     * @param ancestor The commit to find, which may no longer be held in the repository.
     * @return Whether it is an ancestor.
     */
    boolean hasAncestor(final String commit, final String ancestor) {
        return requireLines(true, "rev-list", "--end-of-options", commit, "--").contains(ancestor);
    }

    private static String written(final CommandResult result) {
        if (!result.successful()) {
            throw new CardException(
                    "cannot make the change: "
                            + RegistryText.printable(result.standardError().strip()));
        }
        return result.standardOutput();
    }

    private String require(final String... arguments) {
        final CommandResult result = git(arguments);
        if (!result.successful()) {
            throw new CardException(
                    "cannot read the organization's history: "
                            + RegistryText.printable(result.standardError().strip()));
        }
        if (result.standardOutputCut()) {
            // Past 16 MiB of a command's output its start is gone: paths or commits would go
            // unjudged, and the marker would be read as a commit.
            throw new OrganizationQuestions.Refused(
                    OrganizationQuestions.Refused.CANNOT_SAY,
                    "the organization's history is too long to read whole",
                    null);
        }
        return result.standardOutput();
    }

    /**
     * Reads an output that grows with the organization's history line by line, as a result keeps
     * only the end of a long one.
     *
     * @param commits Whether each line names commits, as {@code rev-list} writes them; one that
     *     does not is refused, never read as one.
     * @param arguments What git is asked.
     * @return Every line, in git's order.
     */
    private List<String> requireLines(final boolean commits, final String... arguments) {
        final List<String> lines = new ArrayList<>();
        final CommandResult result =
                runner.streamOutput(
                        command(Map.of(), arguments),
                        line -> {
                            if (commits && !LISTED.matcher(line).matches()) {
                                throw new OrganizationQuestions.Refused(
                                        OrganizationQuestions.Refused.CANNOT_SAY,
                                        "git listed a line of the organization's history that"
                                                + " names no commit",
                                        null);
                            }
                            lines.add(line);
                        });
        if (!result.successful()) {
            throw new CardException(
                    "cannot read the organization's history: "
                            + RegistryText.printable(result.standardError().strip()));
        }
        return lines;
    }

    private CommandResult git(final String... arguments) {
        return git(Map.of(), arguments);
    }

    /**
     * Runs git with what a lease lends. A run that timed out keeps what git had said, which may
     * hold a lent value: it is taken out of what is thrown.
     */
    private CommandResult git(final FetchAccess.Lease lease, final List<String> arguments) {
        try {
            return git(lease.environment(), arguments.toArray(String[]::new));
        } catch (final CommandException ex) {
            throw ex.withStandardError(GitFailures.without(ex.standardError(), lease.lent()));
        }
    }

    /**
     * Puts a first question to a repository's host before a fetch, which may take long and so has
     * no short limit of its own.
     */
    private CommandResult greeted(
            final String address, final FetchAccess access, final FetchAccess.Lease lease)
            throws OrganizationUnreachable {
        final List<String> arguments = new ArrayList<>(lease.arguments());
        arguments.addAll(List.of("ls-remote", "--", address, "HEAD"));
        return ask(access, lease, arguments);
    }

    /** Asks a repository's host, waiting only as long as a first answer may take. */
    private CommandResult ask(
            final FetchAccess access, final FetchAccess.Lease lease, final List<String> arguments)
            throws OrganizationUnreachable {
        return read(
                lease,
                command(lease.environment(), arguments.toArray(String[]::new))
                        .withLimitInstead(access.firstAnswer()));
    }

    private CommandResult read(final FetchAccess.Lease lease, final List<String> arguments)
            throws OrganizationUnreachable {
        return read(lease, command(lease.environment(), arguments.toArray(String[]::new)));
    }

    /** Runs git against the repository's host; one that ends at its limit was not reached. */
    private CommandResult read(final FetchAccess.Lease lease, final Command command)
            throws OrganizationUnreachable {
        try {
            return runner.run(command);
        } catch (final CommandException ex) {
            final CommandException cleaned =
                    ex.withStandardError(GitFailures.without(ex.standardError(), lease.lent()));
            if (cleaned.timedOut()) {
                throw GitFailures.ofRun(cleaned);
            }
            throw cleaned;
        }
    }

    private CommandResult git(final Map<String, String> variables, final String... arguments) {
        return runner.run(command(variables, arguments));
    }

    private Command command(final Map<String, String> variables, final String... arguments) {
        final List<String> all =
                new ArrayList<>(
                        List.of(
                                "git",
                                "--no-replace-objects",
                                "-c",
                                "core.hooksPath=/dev/null",
                                "-c",
                                "core.fsmonitor=false",
                                "-c",
                                "core.sshCommand=ssh",
                                "-c",
                                "credential.helper=",
                                "-c",
                                "http.followRedirects=false",
                                "-c",
                                "gpg.format=ssh",
                                "-c",
                                "gpg.ssh.program=" + verifier(),
                                "-c",
                                "gpg.ssh.revocationFile=/dev/null"));
        if (Files.isDirectory(repository)) {
            all.add("--git-dir=" + repository);
        }
        all.addAll(List.of(arguments));
        return Command.of(all)
                .in(scratch)
                .withEnvironment(variables)
                .withChosenEnvironment(environment(HostSystem.current(), System::getenv, scratch));
    }

    /** The program git checks a signature with: on Windows git's own, by its whole path. */
    private String verifier() {
        if (HostSystem.current() != HostSystem.WINDOWS) {
            return "ssh-keygen";
        }
        String found = keygen;
        if (found == null) {
            found =
                    WindowsSsh.ofGit(
                            "ssh-keygen",
                            runner.runOrFail(
                                            Command.of("git", "--exec-path")
                                                    .in(scratch)
                                                    .withChosenEnvironment(
                                                            environment(
                                                                    HostSystem.current(),
                                                                    System::getenv,
                                                                    scratch)))
                                    .trimmedOutput());
            GitPrograms.requireOfWindows(Path.of(found));
            keygen = found;
        }
        return found;
    }

    /**
     * Everything git is told of the machine. Asked by name, since Windows calls the path {@code
     * Path} and finds it by any spelling only so.
     */
    static Map<String, String> environment(
            final HostSystem system,
            final Function<String, @Nullable String> machine,
            final Path scratch) {
        final Map<String, String> chosen = new java.util.HashMap<>();
        final String path = machine.apply("PATH");
        chosen.put("PATH", path == null ? "/usr/bin:/bin" : path);
        chosen.put("LC_ALL", "C");
        chosen.put("GIT_CONFIG_NOSYSTEM", "1");
        chosen.put("GIT_CONFIG_GLOBAL", "/dev/null");
        chosen.put("GIT_ATTR_NOSYSTEM", "1");
        chosen.put("GIT_NO_REPLACE_OBJECTS", "1");
        chosen.put("GIT_NO_LAZY_FETCH", "1");
        chosen.put("GIT_ALLOW_PROTOCOL", PROTOCOLS);
        chosen.put("GIT_TERMINAL_PROMPT", "0");
        if (system == HostSystem.WINDOWS) {
            // Git keeps a signature in a file while it is made or checked, and Windows has no
            // /tmp to fall back to.
            final String temporary = scratch.toString().replace('\\', '/');
            chosen.put("TMPDIR", temporary);
            chosen.put("TEMP", temporary);
            // Without these two Windows' own ssh programs end at once and say nothing.
            for (final String name : List.of("SystemRoot", "ProgramData")) {
                final String value = machine.apply(name);
                if (value != null) {
                    chosen.put(name, value);
                }
            }
        }
        return Map.copyOf(chosen);
    }

    /** Git writes its objects read-only, and Windows deletes no read-only file. */
    private static void writable(final Path path) throws IOException {
        if (HostSystem.current() != HostSystem.WINDOWS) {
            return;
        }
        final DosFileAttributeView view =
                Files.getFileAttributeView(
                        path, DosFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
        if (view != null && view.readAttributes().isReadOnly()) {
            view.setReadOnly(false);
        }
    }

    @Override
    public void close() throws IOException {
        // First, since Windows deletes no folder a program still runs in.
        try {
            objects.close();
        } finally {
            try (Stream<Path> paths = Files.walk(scratch)) {
                for (final Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                    writable(path);
                    Files.deleteIfExists(path);
                }
            }
        }
    }
}
