package org.fuin.porelo.gate;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.project.AddressCredential;
import org.fuin.porelo.core.project.BranchScheme;
import org.fuin.porelo.wire.Directories;
import org.jspecify.annotations.Nullable;

/** Creates, refreshes and removes the mirror, and says which branches it holds. */
final class MirrorRepository {

    private final MirrorAccess access;

    private final CommandRunner runner;

    private final Path mirror;

    private final GateMode mode;

    private final @Nullable String upstreamUrl;

    private final @Nullable String seedUrl;

    private final Supplier<GitCredentials> lending;

    private final Supplier<BranchScheme> taskBranches;

    private final Supplier<GitGate.@Nullable HostPushLock> refreshLock;

    private static final String HEADS = "refs/heads/";

    private static final String TAGS = "refs/tags/";

    /** Held inside the mirror while one refresh asks, fetches and prunes. */
    private static final String REFRESH_LOCK = "porelo-refresh.lock";

    private static final String NO_MAIN = "the upstream did not say which branch is its main one";

    /**
     * Why the mirror's main branch may not be the upstream's, in Porelo's own words, or {@code
     * null} once it is.
     */
    private volatile @Nullable String notNewest = "its upstream was not asked";

    MirrorRepository(
            MirrorAccess access,
            GateMode mode,
            @Nullable String upstreamUrl,
            @Nullable String seedUrl,
            Supplier<GitCredentials> lending,
            Supplier<BranchScheme> taskBranches,
            Supplier<GitGate.@Nullable HostPushLock> refreshLock) {
        this.access = access;
        this.runner = access.runner();
        this.mirror = access.mirror();
        this.mode = mode;
        this.upstreamUrl = upstreamUrl;
        this.seedUrl = seedUrl;
        this.lending = lending;
        this.taskBranches = taskBranches;
        this.refreshLock = refreshLock;
    }

    /**
     * Creates the bare mirror if it is not there, cloning the seed when one is configured.
     *
     * @param copying Runs the copy, once the seed's host has answered: a caller that makes copies
     *     one after another waits for its turn only then.
     */
    void initialize(final Consumer<Runnable> copying) {
        if (Files.isDirectory(mirror.resolve("objects"))) {
            return;
        }
        if (seedUrl != null && !onThisMachine(seedUrl)) {
            // A copy has no short limit, since it may be large: a silent host is met here.
            try (GitCredentials.Lease lease = lending.get().forUrl(seedUrl)) {
                access.askOutside(lease, "ls-remote", "--end-of-options", seedUrl, "HEAD");
            }
        }
        copying.accept(this::copy);
    }

    /** Tells an address git reads from this machine's disk, as git itself does. */
    private static boolean onThisMachine(final String address) {
        if (address.contains("://")) {
            return address.startsWith("file://");
        }
        final int colon = address.indexOf(':');
        final int slash = address.indexOf('/');
        // A path of Windows begins with its drive, one letter.
        return colon < 0 || colon == 1 || slash >= 0 && slash < colon;
    }

    private void copy() {
        if (Files.isDirectory(mirror.resolve("objects"))) {
            // Made by another start while this one waited for its turn.
            return;
        }
        // Made beside it, then moved in whole: a failure never removes another start's mirror.
        final Path sibling = sibling();
        try {
            try {
                Directories.create(sibling);
            } catch (java.io.IOException ex) {
                throw new GateException("Cannot create " + sibling, ex);
            }
            new MirrorRepository(
                            access.withMirror(sibling),
                            mode,
                            upstreamUrl,
                            seedUrl,
                            lending,
                            taskBranches,
                            refreshLock)
                    .make();
            try {
                Files.move(sibling, mirror, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            } catch (java.io.IOException ex) {
                if (!Files.isDirectory(mirror.resolve("objects"))) {
                    throw new GateException("Cannot put the mirror in place at " + mirror, ex);
                }
                // Another start's mirror came first and serves the same repository.
            }
        } finally {
            if (Files.exists(sibling)) {
                new MirrorRepository(
                                access.withMirror(sibling),
                                mode,
                                upstreamUrl,
                                seedUrl,
                                lending,
                                taskBranches,
                                refreshLock)
                        .deleteMirror();
            }
        }
    }

    /**
     * Returns this repository's settings at a sibling, as a restore makes one: the project's branch
     * scheme, and never a credential, since a restore reaches no remote.
     */
    MirrorRepository restoringAt(final Path sibling) {
        return new MirrorRepository(
                access.withMirror(sibling),
                mode,
                upstreamUrl,
                seedUrl,
                () -> GitCredentials.NONE,
                taskBranches,
                refreshLock);
    }

    /** Returns a fresh place beside the mirror, where a whole one is made before it is moved in. */
    Path sibling() {
        return mirror.toAbsolutePath()
                .resolveSibling(
                        "."
                                + mirror.getFileName()
                                + ".new-"
                                + java.util.UUID.randomUUID().toString().substring(0, 8));
    }

    /** Makes a mirror where this gate points, which nothing serves from yet. */
    private void make() {
        if (seedUrl == null) {
            access.git("init", "--bare", "--initial-branch=main", mirror.toString());
        } else {
            // Through the lending, as every later call to the upstream is: an ssh seed needs the
            // machine's host-key policy and its own known hosts. A bare 'git clone' had neither, so
            // a host this machine had vouched for failed as "Host key verification failed" and the
            // task started with no gate.
            try (GitCredentials.Lease lease = lending.get().forUrl(seedUrl)) {
                final List<String> all = new ArrayList<>(List.of("git"));
                all.addAll(lease.arguments());
                // Copies, not hard links of a local seed: its objects would be the person's own
                // files under a second name, at their mode, whatever the umask says here.
                all.addAll(
                        List.of(
                                "clone",
                                "--bare",
                                "--no-hardlinks",
                                "--end-of-options",
                                seedUrl,
                                mirror.toString()));
                runner.runOrFail(Command.of(all).withEnvironment(lease.environment()));
            } catch (CommandException ex) {
                throw new GateException(
                        ex.getMessage() == null ? "git failed" : ex.getMessage(), ex);
            }
            // A clone of a shallow checkout is shallow for good, and git lets no task fetch from
            // it, wherever approved work goes.
            if (Files.isDirectory(Path.of(seedUrl))
                    && !"false"
                            .equals(
                                    access.gitIn("rev-parse", "--is-shallow-repository")
                                            .standardOutput()
                                            .strip())) {
                throw new GateException.ShallowSeed(seedUrl);
            }
        }
        dropApprovedBranches();
        headOnABranch();
        // The agent pushes over HTTP, and git refuses that on a bare repository unless told the
        // repository is meant to be served.
        access.gitIn("config", "http.receivepack", "true");
        access.gitIn("config", "receive.denyCurrentBranch", "ignore");
    }

    /** Brings the mirror's branches up to the upstream's, before a task starts from them. */
    String refresh() {
        try {
            refresh(false);
            return "";
        } catch (GateException ex) {
            return "the mirror could not be brought up to the upstream's branches, so this task starts from what it"
                    + " holds, which may be behind: "
                    + ex.getMessage();
        }
    }

    /**
     * Brings the mirror's branches up to the upstream's, where it follows one.
     *
     * @throws GateException When the upstream could not be asked, for its main branch too; the
     *     mirror keeps what it held.
     */
    void refreshOrFail() {
        refresh(true);
    }

    /** Refreshes; {@code strict} fails where the upstream did not say which branch is its main. */
    private void refresh(final boolean strict) {
        if (mode == GateMode.OFFLINE) {
            notNewest = "the project is offline, so its upstream is never asked";
            return;
        }
        final String upstream = upstreamUrl;
        if (upstream == null) {
            notNewest = "the repository has no upstream to ask";
            return;
        }
        if (!upstream.equals(seedUrl) || !Files.isDirectory(mirror.resolve("objects"))) {
            notNewest = "the mirror does not follow its upstream";
            return;
        }
        notNewest = "the upstream could not be asked";
        final GitGate.HostPushLock lock = refreshLock.get();
        if (lock == null) {
            follow(upstream, strict);
            return;
        }
        try {
            // From before the question: a second refresh would prune what this one just fetched.
            lock.holding(mirror.resolve(REFRESH_LOCK), () -> follow(upstream, strict));
        } catch (java.io.IOException ex) {
            throw new GateException(
                    "the lock on the mirror could not be taken: " + ex.getMessage(), ex);
        }
    }

    private void follow(final String upstream, final boolean strict) {
        try (GitCredentials.Lease lease = lending.get().forUrl(upstream)) {
            final CommandResult asked =
                    access.ask(
                            lease,
                            "ls-remote",
                            "--symref",
                            "--end-of-options",
                            upstream,
                            "HEAD",
                            HEADS + "*",
                            TAGS + "*");
            final Advertised advertised = Advertised.of(asked);
            if (advertised == null) {
                fetchUnasked(lease, upstream);
                dropApprovedBranches();
                notNewest = refreshHead(lease, upstream, strict);
                return;
            }
            final Map<String, String> wanted = new HashMap<>(advertised.heads());
            wanted.keySet().removeIf(this::taskBranch);
            final List<String> tags = newTagsHeld(advertised.tags());
            if (!tags.isEmpty() || !wanted.equals(refs(listed(HEADS), HEADS))) {
                if (taskBranches.get().equals(BranchScheme.DEFAULT)) {
                    fetchAll(lease, upstream, tags);
                } else {
                    fetchOnly(lease, upstream, wanted.keySet(), tags);
                }
            }
            dropApprovedBranches();
            notNewest = takeHead(asked.standardOutput());
        }
    }

    /** Fetches without comparing first, where the upstream's answer could not be read whole. */
    private void fetchUnasked(final GitCredentials.Lease lease, final String upstream) {
        // Not fetched at all under today's names; under a project's own scheme, whose pattern a
        // refspec cannot say, each branch is fetched by name.
        if (taskBranches.get().equals(BranchScheme.DEFAULT)) {
            fetchAll(lease, upstream, List.of());
        } else {
            fetchOnlyOthers(lease, upstream);
        }
    }

    private void fetchAll(
            final GitCredentials.Lease lease, final String upstream, final List<String> tags) {
        final List<String> fetch = new ArrayList<>(List.of("fetch", "--quiet", "--prune"));
        if (!tags.isEmpty()) {
            fetch.add("--stdin");
        }
        fetch.addAll(
                List.of(
                        "--end-of-options",
                        upstream,
                        "+refs/heads/*:refs/heads/*",
                        "^" + GitGate.APPROVED + "*"));
        final String[] arguments = fetch.toArray(String[]::new);
        if (tags.isEmpty()) {
            access.gitWith(lease, arguments);
        } else {
            access.gitWithInput(lease, refspecs(tags, ""), arguments);
        }
    }

    /** One refspec to a line, each ref to its own name. */
    private static String refspecs(final Collection<String> refs, final String force) {
        final StringBuilder lines = new StringBuilder();
        refs.forEach(ref -> lines.append(force).append(ref).append(':').append(ref).append('\n'));
        return lines.toString();
    }

    private CommandResult listed(final String under) {
        return access.gitIn("for-each-ref", "--format=%(objectname) %(refname)", under);
    }

    /** The refs of a listing under a prefix, each with its object. */
    private static Map<String, String> refs(final CommandResult listed, final String under) {
        final Map<String, String> held = new HashMap<>();
        listed.standardOutput()
                .lines()
                .forEach(
                        line -> {
                            final int space = line.indexOf(' ');
                            // A listing that was cut begins with a line that says so.
                            if (space > 0 && line.startsWith(under, space + 1)) {
                                held.put(line.substring(space + 1), line.substring(0, space));
                            }
                        });
        return held;
    }

    /**
     * The upstream's tags the mirror lacks though it holds what they name: one on work the mirror
     * does not hold follows no branch, so a fetch never brings it.
     */
    private List<String> newTagsHeld(final Map<String, String> upstreams) {
        if (upstreams.isEmpty()) {
            return List.of();
        }
        // Asked by name: the mirror may hold far more tags than the upstream still has.
        final Set<String> lacking = lacking(upstreams.keySet());
        final Map<String, String> missing = new TreeMap<>(upstreams);
        missing.keySet().retainAll(lacking);
        if (missing.isEmpty()) {
            return List.of();
        }
        final Set<String> away = lacking(missing.values());
        return missing.entrySet().stream()
                .filter(tag -> !away.contains(tag.getValue()))
                .map(Map.Entry::getKey)
                .toList();
    }

    /** Those of these refs or objects the mirror does not hold. */
    private Set<String> lacking(final Collection<String> names) {
        final CommandResult checked =
                access.gitWithInput(
                        GitCredentials.Lease.EMPTY,
                        String.join("\n", names) + "\n",
                        "cat-file",
                        "--batch-check=%(objectname)");
        if (checked.standardOutputCut()) {
            throw new GateException("the mirror's answer about its tags is too long to be read");
        }
        final Set<String> lacking = new HashSet<>();
        for (final String line : checked.standardOutput().split("\n")) {
            if (line.endsWith(MISSING)) {
                lacking.add(line.substring(0, line.length() - MISSING.length()));
            }
        }
        return lacking;
    }

    /** How git ends its line about an object that is not there. */
    private static final String MISSING = " missing";

    /**
     * What an upstream said of its refs.
     *
     * @param heads Each branch's full ref and its commit.
     * @param tags Each tag's full ref and the object it leads to, past the tag's own.
     */
    private record Advertised(Map<String, String> heads, Map<String, String> tags) {

        private static final Pattern LINE = Pattern.compile("([0-9a-f]{40}|[0-9a-f]{64})\t(.+)");

        private static final String PEELED = "^{}";

        /** Reads an answer, or returns {@code null} for one that is cut off or does not read. */
        static @Nullable Advertised of(final CommandResult answer) {
            if (answer.standardOutputCut()) {
                return null;
            }
            final Map<String, String> heads = new HashMap<>();
            final Map<String, String> tags = new HashMap<>();
            final Map<String, String> peeled = new HashMap<>();
            // As git ends its lines: a ref name may hold what lines() takes for an end.
            for (final String line : answer.standardOutput().split("\n")) {
                if (line.isEmpty() || line.startsWith("ref: ")) {
                    continue;
                }
                final Matcher parts = LINE.matcher(line);
                if (!parts.matches()) {
                    return null;
                }
                final String ref = parts.group(2);
                final boolean ofTag = ref.startsWith(TAGS) && ref.endsWith(PEELED);
                final String plain = ofTag ? ref.substring(0, ref.length() - PEELED.length()) : ref;
                if (!"HEAD".equals(plain)
                        && !(plain.startsWith("refs/") && BranchScheme.refFormat(plain))) {
                    return null;
                }
                if (ofTag) {
                    peeled.put(plain, parts.group(1));
                } else if (plain.startsWith(TAGS)) {
                    tags.put(plain, parts.group(1));
                } else if (plain.startsWith(HEADS)) {
                    heads.put(plain, parts.group(1));
                }
            }
            tags.putAll(peeled);
            return new Advertised(heads, tags);
        }
    }

    /**
     * Brings one branch of a mirror the person's checkout seeded up to the checkout's, when a task
     * starts from that checkout.
     */
    String followCheckout(final Path checkout, final String branch) {
        if (upstreamUrl != null || !Files.isDirectory(mirror.resolve("objects"))) {
            return "";
        }
        final String ref = "refs/heads/" + branch;
        if (taskBranch(ref)) {
            return "your checkout is on '"
                    + branch
                    + "', a task's branch, which the mirror never holds; this task starts from"
                    + " the mirror's, if it has one - name another with --from";
        }
        // No '+': git refuses to move a branch other than forward.
        final CommandResult fetched =
                runner.run(
                        Command.of(
                                List.of(
                                        "git",
                                        "--git-dir",
                                        mirror.toString(),
                                        "fetch",
                                        "--quiet",
                                        "--no-tags",
                                        "--end-of-options",
                                        checkout.toString(),
                                        ref + ":" + ref)));
        if (fetched.successful()) {
            return "";
        }
        final String here = commit(List.of("git", "--git-dir", mirror.toString()), ref);
        final String there = commit(List.of("git", "-C", checkout.toString()), ref);
        final String reason = fetched.standardError().strip();
        if (here.isEmpty()
                || there.isEmpty()
                // Quiet, git says nothing of a refused update and exits 1; anything else is fatal.
                || fetched.exitCode() != 1) {
            final String last =
                    reason.isEmpty() ? "" : reason.lines().reduce((a, b) -> b).orElse("");
            return "the mirror could not be brought to your checkout's "
                    + branch
                    + (last.isEmpty() ? "" : " (" + last + ")")
                    + ", so this task starts from the mirror's, which may be behind";
        }
        return "the mirror's "
                + branch
                + " is not your checkout's: "
                + here
                + " in the mirror, "
                + there
                + " in your checkout, and it is not moved back or over; this task starts from the"
                + " mirror's";
    }

    /** The first twelve characters of a ref's commit, or "" when it does not resolve. */
    private String commit(final List<String> git, final String ref) {
        final List<String> all = new ArrayList<>(git);
        all.addAll(List.of("rev-parse", "--verify", "--quiet", ref + "^{commit}"));
        final CommandResult result = runner.run(Command.of(all));
        final String commit = result.standardOutput().strip();
        return result.successful() && commit.length() >= 12 ? commit.substring(0, 12) : "";
    }

    /**
     * Says why an online task may not pass its work on as a branch: the upstream holds it already,
     * so a push with force would replace someone else's work, or the project's pattern matches the
     * upstream's default branch, so the mirror would hide it from every task.
     */
    @Nullable String taken(final String branch, final boolean goesOnFromIt) {
        if (upstreamUrl == null) {
            return null;
        }
        final String answer;
        try (GitCredentials.Lease lease = lending.get().forUrl(upstreamUrl)) {
            answer =
                    access.ask(
                                    lease,
                                    "ls-remote",
                                    "--symref",
                                    "--end-of-options",
                                    upstreamUrl,
                                    "HEAD",
                                    "refs/heads/" + branch)
                            .standardOutput();
        } catch (GateException ex) {
            return "the upstream could not be asked whether the branch '"
                    + branch
                    + "' is free, so no work is passed on to it: "
                    + ex.getMessage();
        }
        for (final String line : answer.lines().toList()) {
            if (line.startsWith("ref: refs/heads/") && line.endsWith("\tHEAD")) {
                final String main =
                        line.substring(
                                "ref: refs/heads/".length(), line.length() - "\tHEAD".length());
                if (taskBranches.get().accepts(main)) {
                    return "the project's branch.pattern "
                            + taskBranches.get().pattern()
                            + " matches the upstream's default branch '"
                            + main
                            + "', which the gate would then keep from every task; narrow the pattern";
                }
            }
        }
        for (final String line : answer.lines().toList()) {
            if (!goesOnFromIt && line.endsWith("\trefs/heads/" + branch)) {
                return "the branch '"
                        + branch
                        + "' exists at the upstream already, with work this task did not start from;"
                        + " name another with --branch or other values";
            }
        }
        return null;
    }

    /**
     * Fetches the upstream's branches but the task branches the project's scheme names: asked for
     * by name, so none of them is ever in the mirror, not even between a fetch and its removal,
     * while another task's gate serves a fetch from it. Branches gone from the upstream go here
     * too.
     */
    private void fetchOnlyOthers(final GitCredentials.Lease lease, final String upstream) {
        final CommandResult asked =
                access.ask(lease, "ls-remote", "--heads", "--end-of-options", upstream);
        if (asked.standardOutputCut()) {
            // A branch missing from half a list is not gone.
            throw new GateException("the upstream's list of branches is too long to be read whole");
        }
        final Set<String> wanted = new HashSet<>();
        for (final String line : asked.standardOutput().lines().toList()) {
            final int tab = line.indexOf('\t');
            if (tab > 0) {
                // As git prints it: a ref name may end in a character strip() would take.
                final String ref = line.substring(tab + 1);
                if (ref.startsWith(HEADS) && !taskBranch(ref)) {
                    wanted.add(ref);
                }
            }
        }
        fetchOnly(lease, upstream, wanted, List.of());
    }

    /** Fetches these branches and tags by name, and drops every other branch the mirror holds. */
    private void fetchOnly(
            final GitCredentials.Lease lease,
            final String upstream,
            final Set<String> wanted,
            final List<String> tags) {
        if (!wanted.isEmpty() || !tags.isEmpty()) {
            // On standard input: an upstream with thousands of branches would exceed a command
            // line.
            access.gitWithInput(
                    lease,
                    refspecs(wanted, "+") + refspecs(tags, ""),
                    "fetch",
                    "--quiet",
                    "--stdin",
                    "--end-of-options",
                    upstream);
        }
        // Only once the fetch has brought what replaces them: a refresh that fails keeps what the
        // mirror held.
        for (final String ref : refs(listed(HEADS), HEADS).keySet()) {
            if (!wanted.contains(ref)) {
                access.gitIn("update-ref", "-d", ref);
            }
        }
    }

    /**
     * Points the mirror's HEAD at a branch it holds when the one it names was a task's or is not
     * there: {@code main} when there is one, else its only branch, else {@code main} unborn, which
     * a start then refuses naming the branches there are rather than guessing one.
     */
    void headOnABranch() {
        final CommandResult symbolic =
                runner.run(
                        Command.of(
                                "git",
                                "--git-dir",
                                mirror.toString(),
                                "symbolic-ref",
                                "--quiet",
                                "HEAD"));
        if (!symbolic.successful()) {
            // A detached HEAD: the default branch is the start's to refuse, not this to repair.
            return;
        }
        final String current = symbolic.standardOutput().strip();
        final List<String> heads =
                access.gitIn("for-each-ref", "--format=%(refname)", "refs/heads/")
                        .standardOutput()
                        .lines()
                        .filter(line -> !line.isEmpty())
                        .toList();
        if (!taskBranch(current) && (heads.contains(current) || heads.isEmpty())) {
            return;
        }
        access.gitIn(
                "symbolic-ref",
                "HEAD",
                heads.contains("refs/heads/main") || heads.size() != 1
                        ? "refs/heads/main"
                        : heads.getFirst());
    }

    /** Says how many commits the main branch holds that a commit lacks, once it is the newest. */
    GitGate.Behind behind(final String commit) {
        final String unknown = notNewest;
        if (unknown != null) {
            return new GitGate.Behind(null, unknown);
        }
        try {
            return new GitGate.Behind(
                    Integer.valueOf(
                            access.gitIn("rev-list", "--count", "HEAD", "^" + commit, "--")
                                    .standardOutput()
                                    .strip()),
                    null);
        } catch (GateException | NumberFormatException ex) {
            return new GitGate.Behind(null, "the main branch could not be compared");
        }
    }

    /** Asks the upstream for its HEAD alone, and takes it as {@link #takeHead} does. */
    private @Nullable String refreshHead(
            final GitCredentials.Lease lease, final String upstream, final boolean strict) {
        try {
            return takeHead(
                    access.ask(lease, "ls-remote", "--symref", "--end-of-options", upstream, "HEAD")
                            .standardOutput());
        } catch (GateException ex) {
            if (strict) {
                throw ex;
            }
            // An unavailable upstream HEAD must not undo a successful fetch.
            return NO_MAIN;
        }
    }

    /**
     * Points the mirror's HEAD where the upstream's points.
     *
     * @param answer What the upstream answered, its HEAD among it.
     * @return Why the main branch may not be the upstream's newest, or {@code null} when it is.
     */
    private @Nullable String takeHead(final String answer) {
        try {
            for (final String line : answer.lines().toList()) {
                if (!line.startsWith("ref: refs/heads/") || !line.endsWith("\tHEAD")) {
                    continue;
                }
                final String ref =
                        line.substring("ref: ".length(), line.length() - "\tHEAD".length());
                if (taskBranch(ref) || ref.substring(HEADS.length()).startsWith("-")) {
                    return NO_MAIN;
                }
                access.gitIn("check-ref-format", ref);
                final String held =
                        access.gitIn("rev-parse", "--verify", "--quiet", ref + "^{commit}")
                                .standardOutput()
                                .strip();
                access.gitIn("symbolic-ref", "HEAD", ref);
                // It may have moved while it was fetched: a count against another commit is no
                // answer.
                return answer.lines().anyMatch((held + "\tHEAD")::equals)
                        ? null
                        : "the upstream's main branch moved while it was asked";
            }
        } catch (GateException ex) {
            // An unusable upstream HEAD must not undo a successful fetch.
        }
        return NO_MAIN;
    }

    /** Returns where the mirror was cloned from. */
    java.util.Map<String, String> branches() {
        final java.util.Map<String, String> branches = new java.util.LinkedHashMap<>();
        if (!Files.isDirectory(mirror.resolve("objects"))) {
            return branches;
        }
        for (final String line :
                access.gitIn(
                                "for-each-ref",
                                "--format=%(refname:short) %(objectname)",
                                "refs/heads")
                        .standardOutput()
                        .lines()
                        .toList()) {
            final int space = line.indexOf(' ');
            if (space > 0) {
                branches.put(line.substring(0, space), line.substring(space + 1).strip());
            }
        }
        return branches;
    }

    /**
     * Removes the task branches the mirror holds: work approved into a source, and work another
     * task passed on to the forge under the project's scheme. Brought back, a task saw its own
     * approved work again as {@code porelo/porelo/<task>}, and every other task's.
     */
    void dropApprovedBranches() {
        for (final String ref :
                access.gitIn("for-each-ref", "--format=%(refname)", "refs/heads/")
                        .standardOutput()
                        .lines()
                        .map(String::strip)
                        .filter(line -> !line.isEmpty())
                        .filter(this::taskBranch)
                        .toList()) {
            access.gitIn("update-ref", "-d", ref);
        }
    }

    /**
     * Says whether a branch is a task's: under {@code porelo/}, or named by the project's scheme.
     *
     * @param ref A full ref.
     * @return {@code true} for a task's branch, never read by or handed to a task.
     */
    boolean taskBranch(final String ref) {
        return ref.startsWith(GitGate.APPROVED)
                || ref.startsWith("refs/heads/")
                        && taskBranches.get().accepts(ref.substring("refs/heads/".length()));
    }

    /** Where the mirror was cloned from, without a credential, or {@code null}. */
    @Nullable String seededFrom() {
        final CommandResult result =
                runner.run(
                        Command.of(
                                List.of(
                                        "git",
                                        "--git-dir",
                                        mirror.toString(),
                                        "config",
                                        "--get",
                                        "remote.origin.url")));
        if (!result.successful()) {
            return null;
        }
        final String url = result.standardOutput().strip();
        if (url.isEmpty()) {
            return null;
        }
        // A mirror made earlier may keep a credential in it, and this is printed.
        return Objects.requireNonNullElse(
                AddressCredential.without(url), "an address that may hold a password");
    }

    /** Removes the mirror, so a restore has somewhere to write. */
    void deleteMirror() {
        // The half-made repository would otherwise sit there and make the next restore refuse,
        // telling the operator a mirror exists when what exists is the wreckage of this attempt.
        try (var paths = Files.walk(mirror)) {
            paths.sorted(java.util.Comparator.reverseOrder())
                    .forEach(
                            path -> {
                                try {
                                    Files.deleteIfExists(path);
                                } catch (java.io.IOException ex) {
                                    // Best effort on a cleanup path.
                                }
                            });
        } catch (java.io.IOException ex) {
            // Best effort on a cleanup path.
        }
    }
}
