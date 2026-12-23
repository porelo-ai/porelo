package org.fuin.porelo.gate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.wire.LimitFactors;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * A change another machine holds is merged only as it was shown, signed only by the key chosen, and
 * nothing it brings runs here or hides what it does.
 */
class IncomingMergeTest extends GitGateFixture {

    private static final long MOST = 4L * 1024 * 1024;

    private static final String SECRET = "s3cret-token";

    private Path upstream;

    private Path folder;

    private String base;

    private @Nullable Process agent;

    private Path socket;

    /** What stands before the runner; a test puts itself between. */
    private UnaryOperator<CommandRunner> between = plain -> plain;

    /** Whether the repository answers for its branches. */
    private boolean answering = true;

    /** What one git may take: no test here may take a machine's memory. */
    private long memory = BoundedGit.Limit.MEMORY;

    private Duration time = Duration.ofMinutes(2);

    private long mostShown = MOST;

    private Path prlimit = BoundedGit.Limit.PRLIMIT;

    @BeforeEach
    void repositories() throws IOException {
        upstream = root.resolve("upstream.git");
        folder = Files.createDirectory(root.resolve("folder"));
        socket = root.resolve("agent");
        git(root, "init", "-q", "--bare", "-b", "main", upstream.toString());
        git(root, "init", "-q", "-b", "main", work.toString());
        makeCommit("project.yml", "name: shop\n");
        makeCommit("other", "one\n");
        git(work, "push", "-q", upstream.toString(), "main");
        git(work, "checkout", "-q", "-b", "change");
        makeCommit("project.yml", "name: shop\nclass: online\n");
        git(work, "checkout", "-q", "main");
        makeCommit("later", "later\n");
        git(work, "push", "-q", upstream.toString(), "main");
        base = at("main");
    }

    @AfterEach
    void endAgent() throws InterruptedException {
        final Process running = agent;
        if (running != null) {
            running.destroyForcibly().waitFor();
        }
    }

    private String at(final String revision) {
        return git(work, "rev-parse", revision).trimmedOutput();
    }

    private String upstreamMain() {
        return git(upstream, "rev-parse", "main").trimmedOutput();
    }

    private byte[] bundle(final String... revisions) throws IOException {
        final Path file = root.resolve("change.bundle");
        final List<String> all = new ArrayList<>(List.of("bundle", "create", "-q"));
        all.add(file.toString());
        all.addAll(List.of(revisions));
        git(work, all.toArray(String[]::new));
        return Files.readAllBytes(file);
    }

    private final IncomingMerge.Target target =
            new IncomingMerge.Target() {
                @Override
                public String address() {
                    return upstream.toString();
                }

                @Override
                public GitCredentials lending() {
                    return url ->
                            new GitCredentials.Lease() {
                                @Override
                                public Map<String, String> environment() {
                                    return Map.of("LENT", SECRET);
                                }

                                @Override
                                public List<String> arguments() {
                                    return List.of();
                                }

                                @Override
                                public void close() {
                                    // Nothing was taken out.
                                }
                            };
                }

                @Override
                public Map<String, String> bounded(final Map<String, String> lent) {
                    return lent;
                }

                @Override
                public RemoteBranches.Answer branches() {
                    if (!answering) {
                        throw unread("");
                    }
                    final CommandResult listed =
                            git(
                                    upstream,
                                    "for-each-ref",
                                    "--format=%(objectname) %(refname:lstrip=2)",
                                    "refs/heads/");
                    return new RemoteBranches.Answer(
                            listed,
                            listed.standardOutput()
                                    .lines()
                                    .map(line -> line.split(" ", 2))
                                    .map(each -> new RemoteBranches.Branch(each[1], each[0]))
                                    .toList(),
                            "main");
                }

                @Override
                public MergeRefused.Unreadable unread(final String said) {
                    return new MergeRefused.Unreadable("UNREADABLE", "it cannot be read", "");
                }
            };

    private IncomingMerge prepared(final byte[] bundle, final String commit) {
        return IncomingMerge.prepare(
                command -> between.apply(runner).run(command),
                LimitFactors.DEFAULT,
                folder,
                target,
                new IncomingMerge.Asked("task-1", commit, bundle, null),
                mostShown,
                new BoundedGit.Limit(memory, time, prlimit));
    }

    private IncomingMerge prepared() throws IOException {
        return prepared(bundle("change", "^main"), at("change"));
    }

    /** Starts an agent of this test's own that serves one new key, and returns its public half. */
    private String served() throws IOException, InterruptedException {
        final Path key = root.resolve("key");
        runner.runOrFail(
                Command.of("ssh-keygen", "-q", "-t", "ed25519", "-N", "", "-f", key.toString()));
        agent =
                new ProcessBuilder("ssh-agent", "-D", "-a", socket.toString())
                        .redirectErrorStream(true)
                        .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                        .start();
        for (int i = 0; i < 250 && !accepts(); i++) {
            Thread.sleep(20);
        }
        runner.runOrFail(
                Command.of("ssh-add", "-q", key.toString())
                        .withEnvironment(Map.of("SSH_AUTH_SOCK", socket.toString())));
        return line(key);
    }

    private static String line(final Path key) throws IOException {
        final String[] fields = Files.readString(Path.of(key + ".pub")).split(" ");
        return fields[0] + " " + fields[1];
    }

    private boolean accepts() {
        try (SocketChannel channel = SocketChannel.open(StandardProtocolFamily.UNIX)) {
            return Files.exists(socket) && channel.connect(UnixDomainSocketAddress.of(socket));
        } catch (final IOException ex) {
            return false;
        }
    }

    private IncomingMerge.Signer signer(final String key) {
        return new IncomingMerge.Signer("A Person", "person@example.org", key, socket.toString());
    }

    /** Judges as git does, against the one key. */
    private @Nullable String judged(final byte[] commit, final String key) {
        try {
            final Path signers = root.resolve("signers");
            Files.writeString(signers, "person " + key + "\n");
            final Path object = Files.write(root.resolve("object"), commit);
            final String id =
                    git(work, "hash-object", "-w", "-t", "commit", object.toString())
                            .trimmedOutput();
            final CommandResult verified =
                    runner.run(
                            Command.of(
                                    "git",
                                    "-C",
                                    work.toString(),
                                    "-c",
                                    "gpg.ssh.allowedSignersFile=" + signers,
                                    "verify-commit",
                                    id));
            return verified.successful() ? null : "another key signed";
        } catch (final IOException ex) {
            throw new AssertionError(ex);
        }
    }

    @Test
    void theMergeMadeHasTheParentsAndTheDiffShownAndThePersonsSignature() throws Exception {
        final List<List<String>> ran = new ArrayList<>();
        between =
                plain ->
                        command -> {
                            ran.add(command.arguments());
                            return plain.run(command);
                        };
        final IncomingMerge merge = prepared();
        final IncomingMerge.Shown shown = merge.shown();
        assertThat(shown.branch()).isEqualTo("main");
        assertThat(shown.branchCommit()).isEqualTo(base);
        assertThat(shown.commits()).extracting(GitGate.Made::commit).containsExactly(at("change"));
        assertThat(shown.review().files())
                .extracting(ReviewRanking.File::path)
                .containsExactly("project.yml");
        assertThat(upstreamMain()).as("preparing pushes nothing").isEqualTo(base);

        final String made = merge.make(signer(served()), this::judged);

        assertThat(upstreamMain()).isEqualTo(made);
        assertThat(ran)
                .as("every git is held to its memory")
                .isNotEmpty()
                .allMatch(each -> each.get(1).equals("--data=" + memory));
        for (final String reaching : List.of("fetch", "push")) {
            assertThat(ran.stream().filter(each -> each.contains(reaching)))
                    .as(reaching + ": the credential goes to the repository named, nowhere else")
                    .isNotEmpty()
                    .allMatch(
                            each ->
                                    String.join(" ", each)
                                            .contains("-c http.followRedirects=false"));
        }
        assertThat(git(upstream, "log", "-1", "--format=%P|%an <%ae>|%cn|%s", made).trimmedOutput())
                .isEqualTo(
                        base
                                + " "
                                + at("change")
                                + "|A Person <person@example.org>|A Person|"
                                + shown.message());
        assertThat(git(upstream, "diff", base, made).standardOutput())
                .as("a person signs what they saw")
                .isEqualTo(shown.review().patch());
    }

    @Test
    void aBundleThatHoldsAnotherCommitIsRefused() throws IOException {
        final byte[] bundle = bundle("change", "^main");
        assertThatThrownBy(() -> prepared(bundle, base))
                .isInstanceOfSatisfying(
                        MergeRefused.Moved.class,
                        ex -> assertThat(ex.now()).isEqualTo(at("change")));
    }

    @Test
    void aBranchThatMovedAfterItWasShownIsLeftAsItIs() throws Exception {
        final IncomingMerge merge = prepared();
        final String key = served();
        makeCommit("another", "somebody else's\n");
        git(work, "push", "-q", upstream.toString(), "main");
        final String now = at("main");

        assertThatThrownBy(() -> merge.make(signer(key), this::judged))
                .isInstanceOfSatisfying(
                        MergeRefused.BranchMoved.class, ex -> assertThat(ex.now()).isEqualTo(now));
        assertThat(upstreamMain()).isEqualTo(now);
    }

    @Test
    void aBranchThatMovesOrIsSetBackBetweenTheCheckAndThePushIsLeftAsItIs() throws Exception {
        final String key = served();
        makeCommit("another", "somebody else's\n");
        git(work, "push", "-q", upstream.toString(), "main:kept");
        // The second of the two would be a fast-forward, which a plain push takes.
        for (final String elsewhere : List.of(at("main"), at("main~2"))) {
            folder = Files.createDirectory(root.resolve("folder-" + elsewhere));
            final IncomingMerge merge = prepared();
            between =
                    plain ->
                            command -> {
                                if (command.arguments().contains("push")) {
                                    git(upstream, "update-ref", "refs/heads/main", elsewhere);
                                }
                                return plain.run(command);
                            };
            assertThatThrownBy(() -> merge.make(signer(key), this::judged))
                    .isInstanceOfSatisfying(
                            MergeRefused.BranchMoved.class,
                            ex -> assertThat(ex.now()).isEqualTo(elsewhere));
            assertThat(upstreamMain()).isEqualTo(elsewhere);
            between = plain -> plain;
            git(upstream, "update-ref", "refs/heads/main", base);
        }
    }

    @Test
    void aBranchDeletedBetweenTheCheckAndThePushIsSaidToBeGone() throws Exception {
        final IncomingMerge merge = prepared();
        final String key = served();
        final List<String> said = new ArrayList<>();
        between =
                plain ->
                        command -> {
                            if (!command.arguments().contains("push")) {
                                return plain.run(command);
                            }
                            git(upstream, "update-ref", "-d", "refs/heads/main");
                            final CommandResult pushed = plain.run(command);
                            said.add(pushed.standardOutput());
                            return pushed;
                        };

        assertThatThrownBy(() -> merge.make(signer(key), this::judged))
                .isInstanceOfSatisfying(
                        MergeRefused.Unreadable.class,
                        ex -> {
                            assertThat(ex.why()).isEqualTo("NOT_FOUND");
                            assertThat(ex.detail()).contains("no branch 'main'");
                        });
        assertThat(said).singleElement().asString().contains("[rejected] (stale info)");
        assertThat(git(upstream, "for-each-ref").standardOutput()).isEmpty();
    }

    @Test
    void whatTheChangeSaysOfItsFilesRunsNothingAndHidesNothing() throws Exception {
        // The person's own git knows drivers of these names, as one set up for another project
        // does: the change only has to name them.
        final Path ran = root.resolve("ran");
        final String touch = "\"touch " + ran + "; cat\"";
        final Path config =
                Files.writeString(
                        root.resolve("person.config"),
                        "[filter \"evil\"]\n\tclean = "
                                + touch
                                + "\n\tsmudge = "
                                + touch
                                + "\n[diff \"evil\"]\n\ttextconv = "
                                + touch
                                + "\n\tcommand = "
                                + touch
                                + "\n[merge \"evil\"]\n\tdriver = "
                                + touch
                                + "\n[core]\n\thooksPath = "
                                + Files.createDirectory(root.resolve("hooks"))
                                + "\n");
        final Path hook =
                Files.writeString(
                        root.resolve("hooks/reference-transaction"), "#!/bin/sh\ntouch " + ran);
        assertThat(hook.toFile().setExecutable(true)).isTrue();
        git(work, "checkout", "-q", "change");
        makeCommit(
                ".gitattributes",
                "project.yml -diff filter=evil merge=evil\nother diff=evil filter=evil\n");
        makeCommit("other", "one\ntwo\n");
        git(work, "checkout", "-q", "main");
        makeCommit("project.yml", "name: shop\n\n\n\n# at the end\n");
        makeCommit("project.yml", "# at the start\nname: shop\n");
        git(work, "push", "-q", upstream.toString(), "main");
        between =
                plain ->
                        command -> {
                            final Map<String, String> under =
                                    new LinkedHashMap<>(
                                            Map.of("GIT_CONFIG_GLOBAL", config.toString()));
                            under.putAll(command.environment());
                            return plain.run(command.withEnvironment(under));
                        };

        final IncomingMerge merge = prepared();
        assertThat(merge.shown().review().patch())
                .contains("+class: online", "+two")
                .doesNotContain("Binary files");
        merge.make(signer(served()), this::judged);

        assertThat(ran).as("a program the change named ran here").doesNotExist();
    }

    @Test
    void aFileWhoseContentIsBinaryIsNamedAsBinary() throws IOException {
        git(work, "checkout", "-q", "change");
        makeCommit("picture", "a\0b\n");
        git(work, "checkout", "-q", "main");

        assertThat(prepared().shown().review().patch())
                .contains("Binary files /dev/null and b/picture differ");
    }

    @Test
    void aSignatureByAnotherKeyIsRefusedBeforeThePush() throws Exception {
        final IncomingMerge merge = prepared();
        final String key = served();
        final Path other = root.resolve("other-key");
        runner.runOrFail(
                Command.of("ssh-keygen", "-q", "-t", "ed25519", "-N", "", "-f", other.toString()));
        final String chosen = line(other);
        // An agent that signs with a key of its own choice, whatever it is asked.
        between =
                plain ->
                        command ->
                                plain.run(
                                        new Command(
                                                command.arguments().stream()
                                                        .map(each -> each.replace(chosen, key))
                                                        .toList(),
                                                command.workingDirectory(),
                                                command.environment(),
                                                command.input()));

        assertThatThrownBy(() -> merge.make(signer(chosen), this::judged))
                .isInstanceOfSatisfying(
                        MergeRefused.NotSigned.class,
                        ex -> assertThat(ex.detail()).isEqualTo("another key signed"));
        assertThat(upstreamMain()).isEqualTo(base);
    }

    @Test
    void aKeyTheAgentDoesNotServeIsRefusedInSshsWords() throws Exception {
        final IncomingMerge merge = prepared();
        served();
        final Path other = root.resolve("other-key");
        runner.runOrFail(
                Command.of("ssh-keygen", "-q", "-t", "ed25519", "-N", "", "-f", other.toString()));
        final String chosen = line(other);

        assertThatThrownBy(() -> merge.make(signer(chosen), this::judged))
                .isInstanceOfSatisfying(
                        MergeRefused.NotSigned.class,
                        ex ->
                                assertThat(ex.detail())
                                        .startsWith("ssh did not sign: ")
                                        .doesNotContain(folder.toString(), "no reason"));
        assertThat(upstreamMain()).isEqualTo(base);
    }

    @Test
    void anAgentThatNeverAnswersEndsAtTheLimitAndLeavesNothingBehind() throws Exception {
        final IncomingMerge merge = prepared();
        final Path key = root.resolve("key");
        runner.runOrFail(
                Command.of("ssh-keygen", "-q", "-t", "ed25519", "-N", "", "-f", key.toString()));
        final List<Duration> waited = new ArrayList<>();
        between =
                plain ->
                        command -> {
                            if (!command.arguments().contains("commit-tree")) {
                                return plain.run(command);
                            }
                            assertThat(command.limitInstead()).isTrue();
                            waited.add(command.timeout());
                            return plain.run(command.withLimitInstead(Duration.ofSeconds(2)));
                        };
        try (ServerSocketChannel silent = ServerSocketChannel.open(StandardProtocolFamily.UNIX)) {
            silent.bind(UnixDomainSocketAddress.of(socket));

            final String half = line(key);
            assertThatThrownBy(() -> merge.make(signer(half), this::judged))
                    .isInstanceOfSatisfying(
                            MergeRefused.NotSigned.class,
                            ex -> assertThat(ex.detail()).contains("neither touched"));
        }
        assertThat(waited).as("a person's own limit").containsExactly(IncomingMerge.SIGNING);
        assertThat(upstreamMain()).isEqualTo(base);
        assertThat(ProcessHandle.current().descendants())
                .as("a signer left waiting")
                .noneMatch(each -> each.info().command().orElse("").endsWith("ssh-keygen"));
        assertThat(entries(folder))
                .as("what git handed its signer goes with the folder")
                .anyMatch(each -> each.startsWith(".git_signing_buffer"));
    }

    @Test
    void aDiffLargerThanAPersonIsShownIsRefusedWhole() throws IOException {
        git(work, "checkout", "-q", "change");
        makeCommit("long", "the same line over and over\n".repeat(200_000));
        git(work, "checkout", "-q", "main");

        final byte[] small = bundle("change", "^main");
        assertThat(small.length).isLessThan(100_000);
        assertThatThrownBy(() -> prepared(small, at("change")))
                .isInstanceOfSatisfying(
                        MergeRefused.TooLarge.class, ex -> assertThat(ex.limit()).isEqualTo(MOST));
    }

    @Test
    void aChangeThatListsMoreThanTheLimitIsRefusedAndGoesByGit() throws IOException {
        git(work, "checkout", "-q", "change");
        for (int i = 0; i < 40; i++) {
            Files.writeString(work.resolve("another-file-" + i), "");
        }
        git(work, "add", ".");
        git(work, "commit", "-q", "-m", "files");
        git(work, "checkout", "-q", "main");
        final byte[] bundle = bundle("change", "^main");
        mostShown = 500;
        final List<String> ran = new ArrayList<>();
        between =
                plain ->
                        command -> {
                            ran.addAll(command.arguments());
                            return plain.run(command);
                        };

        assertThatThrownBy(() -> prepared(bundle, at("change")))
                .isInstanceOfSatisfying(
                        MergeRefused.TooLarge.class,
                        ex -> {
                            assertThat(ex.limit()).isEqualTo(500);
                            assertThat(ex).hasMessageContaining("refs/porelo/incoming/task-1");
                        });
        assertThat(ran)
                .as("nothing read the change's files before they were counted")
                .contains("unbundle")
                .doesNotContain("rev-list", "merge-tree", "diff", "log");
    }

    /** A stand-in for the program before git: it does this where the change is listed. */
    private void listing(final String does) throws IOException {
        prlimit =
                Files.writeString(
                        root.resolve("listing"),
                        "#!/bin/sh\ncase \"$*\" in *ls-tree*) "
                                + does
                                + ";; esac\nexec /usr/bin/prlimit \"$@\"\n");
        assertThat(prlimit.toFile().setExecutable(true)).isTrue();
    }

    @Test
    void aListingEndedByALimitGoesByGitAndOnlyAnUnreadableOneIsTheBundles() throws IOException {
        final byte[] bundle = bundle("change", "^main");
        for (final String ended :
                List.of(
                        "exec sleep 60",
                        "echo 'fatal: Out of memory, malloc failed' >&2; exit 128")) {
            folder = Files.createDirectory(root.resolve("folder-" + ended.length()));
            listing(ended);
            time = Duration.ofSeconds(5);
            assertThatThrownBy(() -> prepared(bundle, at("change")))
                    .as(ended)
                    .isInstanceOfSatisfying(
                            MergeRefused.TooLarge.class,
                            ex -> assertThat(ex.limit()).isEqualTo(memory));
        }
        folder = Files.createDirectory(root.resolve("folder-unreadable"));
        time = Duration.ofMinutes(2);
        listing("echo 'fatal: not a tree object' >&2; exit 128");
        assertThatThrownBy(() -> prepared(bundle, at("change")))
                .isInstanceOfSatisfying(
                        MergeRefused.NotTaken.class,
                        ex -> assertThat(ex.parameter()).isEqualTo("bundle"));
    }

    @Test
    void aChangeThatTakesGitMoreThanItsMemoryIsRefusedAndGoesByGit() throws IOException {
        git(work, "checkout", "-q", "change");
        final StringBuilder lines = new StringBuilder();
        for (int i = 0; i < 1_000_000; i++) {
            lines.append(i).append('\n');
        }
        makeCommit("other", lines.toString());
        git(work, "checkout", "-q", "main");
        memory = 150_000_000L;

        final byte[] small = bundle("change", "^main");
        assertThatThrownBy(() -> prepared(small, at("change")))
                .isInstanceOfSatisfying(
                        MergeRefused.TooLarge.class,
                        ex -> assertThat(ex.limit()).isEqualTo(memory));
    }

    @Test
    void aRepositoryOfAHundredMegabytesIsStillMergedWithinTheLimit() throws Exception {
        final java.util.Random random = new java.util.Random(7);
        final byte[] part = new byte[30_000_000];
        for (int i = 0; i < 4; i++) {
            random.nextBytes(part);
            Files.write(work.resolve("part-" + i), part);
        }
        Files.createDirectory(work.resolve("many"));
        for (int i = 0; i < 5000; i++) {
            Files.writeString(work.resolve("many/file-" + i), "file " + i + "\n");
        }
        git(work, "add", ".");
        git(work, "commit", "-q", "-m", "large");
        git(work, "push", "-q", upstream.toString(), "main");
        base = at("main");

        final IncomingMerge merge = prepared();
        assertThat(merge.make(signer(served()), this::judged)).isEqualTo(upstreamMain());
        assertThat(upstreamMain()).isNotEqualTo(base);
    }

    @Test
    void withoutTheProgramThatHoldsGitToItsMemoryNoGitRuns() throws IOException {
        final byte[] bundle = bundle("change", "^main");
        prlimit = root.resolve("prlimit");
        between =
                plain ->
                        command -> {
                            throw new AssertionError("git ran without its limit");
                        };
        assertThatThrownBy(() -> prepared(bundle, at("change")))
                .isInstanceOf(GateException.class)
                .hasMessageContaining(prlimit.toString())
                .hasMessageContaining("util-linux");
        assertThat(entries(folder)).isEmpty();
    }

    @Test
    void aChangeThatConflictsNamesTheFiles() throws IOException {
        makeCommit("project.yml", "name: shop\nclass: offline\n");
        git(work, "push", "-q", upstream.toString(), "main");

        assertThatThrownBy(this::prepared)
                .isInstanceOfSatisfying(
                        MergeRefused.Conflict.class,
                        ex -> assertThat(ex.files()).containsExactly("project.yml"));
    }

    @Test
    void aChangeTheBranchHoldsIsNotMergedAgain() throws IOException {
        final byte[] bundle = bundle("change", "^main");
        git(work, "merge", "-q", "--no-ff", "-m", "merged", "change");
        git(work, "push", "-q", upstream.toString(), "main");

        assertThatThrownBy(() -> prepared(bundle, at("change")))
                .isInstanceOf(MergeRefused.AlreadyThere.class);
    }

    @Test
    void whatTheBundleRestsOnIsTakenFromTheRepositoryAloneAndElseNamed() throws IOException {
        git(work, "checkout", "-q", "-b", "earlier", "change");
        makeCommit("earlier", "earlier\n");
        final String earlier = at("earlier");
        git(work, "checkout", "-q", "-b", "next");
        makeCommit("next", "next\n");
        git(work, "checkout", "-q", "main");
        final byte[] bundle = bundle("next", "^earlier");

        assertThatThrownBy(() -> prepared(bundle, at("next")))
                .isInstanceOfSatisfying(
                        MergeRefused.NotTaken.class,
                        ex -> {
                            assertThat(ex.parameter()).isEqualTo("bundle");
                            assertThat(ex).hasMessageContaining(earlier);
                        });

        git(work, "push", "-q", upstream.toString(), "earlier");
        folder = Files.createDirectory(root.resolve("folder-2"));
        assertThat(prepared(bundle, at("next")).shown().commits()).hasSize(3);
    }

    @Test
    void aPushWhoseAnswerWasLostIsSettledByTheBranch() throws Exception {
        final IncomingMerge merge = prepared();
        between =
                plain ->
                        command -> {
                            final CommandResult result = plain.run(command);
                            if (command.arguments().contains("push")) {
                                throw CommandException.timedOut(
                                        command, Duration.ofSeconds(1), SECRET);
                            }
                            return result;
                        };

        assertThat(merge.make(signer(served()), this::judged)).isEqualTo(upstreamMain());
        assertThat(upstreamMain()).isNotEqualTo(base);
    }

    @Test
    void aPushNobodyCanTellTheEndOfNamesTheMergeAndLanded() throws Exception {
        final IncomingMerge merge = prepared();
        between =
                plain ->
                        command -> {
                            final CommandResult result = plain.run(command);
                            if (command.arguments().contains("push")) {
                                answering = false;
                                throw CommandException.timedOut(
                                        command, Duration.ofSeconds(1), SECRET);
                            }
                            return result;
                        };

        final String key = served();
        assertThatThrownBy(() -> merge.make(signer(key), this::judged))
                .isInstanceOfSatisfying(
                        MergeRefused.NotPushed.class,
                        ex ->
                                assertThat(ex.detail())
                                        .contains(upstreamMain(), "Landed")
                                        .doesNotContain(SECRET));
    }

    @Test
    void aRepositoryThatRefusesTheMergeIsSaidInPorelosWordsAlone() throws Exception {
        final IncomingMerge merge = prepared();
        final Path hook =
                Files.writeString(
                        upstream.resolve("hooks/pre-receive"),
                        "#!/bin/sh\necho \"no: $LENT\" >&2\nexit 1\n");
        assertThat(hook.toFile().setExecutable(true)).isTrue();

        final String key = served();
        assertThatThrownBy(() -> merge.make(signer(key), this::judged))
                .isInstanceOfSatisfying(
                        MergeRefused.NotPushed.class,
                        ex -> {
                            assertThat(ex.detail()).contains("protected");
                            final java.io.StringWriter all = new java.io.StringWriter();
                            ex.printStackTrace(new java.io.PrintWriter(all));
                            assertThat(all.toString())
                                    .as("the credential, which the remote's words can hold")
                                    .doesNotContain(SECRET, "no: ");
                        });
        assertThat(upstreamMain()).isEqualTo(base);
    }
}
