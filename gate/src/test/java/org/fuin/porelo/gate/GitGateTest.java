package org.fuin.porelo.gate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * End-to-end tests for the gate, driving real {@code git}.
 *
 * <p>Named {@code Test} rather than {@code IT} on purpose: surefire would not run an {@code IT}
 * class and these would then pass by never executing. They need {@code git} on the path, which the
 * product needs anyway.
 *
 * <p>Mocking git here would only test that the arguments match what was written down. What matters
 * is whether a real {@code git push} succeeds against the endpoint and lands where it should, which
 * nothing but a real push can tell you.
 */
class GitGateTest {

    private final CommandRunner runner = new ProcessCommandRunner(Duration.ofSeconds(60));

    @TempDir private Path root;

    private Path mirror;

    private Path work;

    @BeforeEach
    void setUp() {
        mirror = root.resolve("mirror.git");
        work = root.resolve("work");
    }

    @Test
    void aCloneThatFailsLeavesNoMirrorDirectoryBehind() {
        final Path seeded = root.resolve("seeded.git");
        final GitGate gate =
                new GitGate(
                        withGitConfig(Path.of("/dev/null")),
                        seeded,
                        GateMode.GATEKEEPING,
                        null,
                        root.resolve("no-such-upstream.git").toString());

        assertThatThrownBy(gate::initialize)
                .as("there is nothing to clone")
                .isInstanceOf(GateException.class);
        assertThat(seeded).as("the mirror made for the clone is taken away").doesNotExist();
    }

    /** What lies in a directory, by name: empty when it is not there. */
    private static List<String> entries(final Path directory) throws IOException {
        if (!Files.isDirectory(directory)) {
            return List.of();
        }
        try (var listed = Files.list(directory)) {
            return listed.map(path -> path.getFileName().toString()).sorted().toList();
        }
    }

    @Test
    void aSeedWhoseCloneFailsLeavesNeitherMirrorNorItsSiblingBehind() throws IOException {
        final Path gates = root.resolve("gates");
        final GitGate gate =
                new GitGate(
                        withGitConfig(Path.of("/dev/null")),
                        gates.resolve("seeded.git"),
                        GateMode.GATEKEEPING,
                        null,
                        root.resolve("no-such-upstream.git").toString());

        assertThatThrownBy(gate::initialize)
                .as("there is nothing to clone")
                .isInstanceOf(GateException.class);
        assertThat(entries(gates)).as("what the failed clone left beside the mirror").isEmpty();
    }

    @Test
    void aSeedWhoseLendingFailsLeavesNeitherMirrorNorItsSiblingBehind() throws IOException {
        final Path gates = root.resolve("gates");
        final GitGate gate =
                new GitGate(
                                withGitConfig(Path.of("/dev/null")),
                                gates.resolve("seeded.git"),
                                GateMode.GATEKEEPING,
                                null,
                                upstreamWithMain().toString())
                        .using(
                                url -> {
                                    throw new GateException("nothing to lend for " + url);
                                });

        assertThatThrownBy(gate::initialize)
                .as("the lending refused")
                .isInstanceOf(GateException.class)
                .hasMessageContaining("nothing to lend");
        assertThat(entries(gates)).as("what the refused seed left beside the mirror").isEmpty();
    }

    @Test
    void aMirrorThatAppearsWhileTheCloneRunsIsKept() throws IOException {
        // Two starts of one repository at once: the one that finished first serves its tasks.
        final Path gates = Files.createDirectories(root.resolve("gates"));
        final Path seeded = gates.resolve("seeded.git");
        final CommandRunner git = withGitConfig(Path.of("/dev/null"));
        final java.util.concurrent.atomic.AtomicBoolean raced =
                new java.util.concurrent.atomic.AtomicBoolean();
        final CommandRunner racing =
                command -> {
                    if (command.arguments().contains("clone") && raced.compareAndSet(false, true)) {
                        git.runOrFail(
                                Command.of(
                                        "git",
                                        "init",
                                        "--bare",
                                        "--initial-branch=main",
                                        seeded.toString()));
                        try {
                            Files.writeString(seeded.resolve("the-other-start"), "");
                        } catch (IOException ex) {
                            throw new java.io.UncheckedIOException(ex);
                        }
                    }
                    return git.run(command);
                };
        final GitGate gate =
                new GitGate(
                        racing, seeded, GateMode.GATEKEEPING, null, upstreamWithMain().toString());

        gate.initialize();

        assertThat(seeded.resolve("the-other-start"))
                .as("the mirror the other start made is the one there")
                .exists();
        assertThat(entries(gates))
                .as("only the mirror, no sibling of this start's")
                .containsExactly("seeded.git");
    }

    @Test
    void aMirrorSeededFromALocalCloneSharesNoFileWithIt() throws Exception {
        final Path clone = Files.createDirectories(root.resolve("persons-clone"));
        git(clone, "init", "-q", "--initial-branch=main");
        git(clone, "config", "user.email", "a@example.test");
        git(clone, "config", "user.name", "a");
        Files.writeString(clone.resolve("file"), "the person's");
        git(clone, "add", "file");
        git(clone, "commit", "-q", "-m", "one");

        new GitGate(
                        withGitConfig(Path.of("/dev/null")),
                        root.resolve("seeded.git"),
                        GateMode.GATEKEEPING,
                        null,
                        clone.toString())
                .initialize();

        try (var objects = Files.walk(clone.resolve(".git/objects"))) {
            for (final Path object : objects.filter(Files::isRegularFile).toList()) {
                assertThat((int) Files.getAttribute(object, "unix:nlink"))
                        .as("%s has one name", object)
                        .isEqualTo(1);
            }
        }
    }

    private CommandResult git(Path directory, String... arguments) {
        final List<String> all = new ArrayList<>(List.of("git"));
        all.addAll(List.of(arguments));
        return runner.runOrFail(
                new Command(
                        all,
                        directory,
                        Map.of(
                                "GIT_AUTHOR_NAME",
                                "Test",
                                "GIT_AUTHOR_EMAIL",
                                "test@example.com",
                                "GIT_COMMITTER_NAME",
                                "Test",
                                "GIT_COMMITTER_EMAIL",
                                "test@example.com",
                                "GIT_TERMINAL_PROMPT",
                                "0",
                                "GIT_CONFIG_GLOBAL",
                                "/dev/null",
                                "GIT_CONFIG_NOSYSTEM",
                                "1"),
                        null));
    }

    private GitGate gate(GateMode mode, String upstream) {
        final GitGate gate = new GitGate(runner, mirror, mode, upstream);
        gate.initialize();
        return gate;
    }

    private GitHttpServer serve(TaskToken token) {
        final GitHttpServer server =
                new GitHttpServer(
                        new InetSocketAddress(InetAddress.getLoopbackAddress(), 0),
                        mirror,
                        token,
                        new GitSubprocess());
        server.start();
        return server;
    }

    private void makeCommit(String file, String content) throws IOException {
        Files.createDirectories(work);
        Files.writeString(work.resolve(file), content);
        git(work, "add", file);
        git(work, "commit", "-m", "add " + file);
    }

    @Test
    void anAgentPushIsVisibleForReviewAndGoesNoFurther() throws IOException {

        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        final TaskToken token = TaskToken.mint();

        try (GitHttpServer server = serve(token)) {

            git(root, "init", work.toString());
            git(work, "config", "http.extraHeader", "Authorization: " + token.basicAuthorization());
            makeCommit("agent.txt", "written by the agent");

            // This is the agent pushing. It has the task token and nothing else - no upstream
            // credentials, no route off the machine.
            git(
                    work,
                    "push",
                    "http://"
                            + InetAddress.getLoopbackAddress().getHostAddress()
                            + ":"
                            + server.port()
                            + "/mirror.git",
                    "HEAD:" + GitGate.INCOMING + "task-1");

            assertThat(gate.pending()).containsExactly("task-1");
        }
    }

    @Test
    void theOperatorCanSeeWhatTheAgentChanged() throws IOException {

        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        final TaskToken token = TaskToken.mint();

        try (GitHttpServer server = serve(token)) {
            git(root, "init", work.toString());
            git(work, "config", "http.extraHeader", "Authorization: " + token.basicAuthorization());
            makeCommit("agent.txt", "written by the agent");
            git(work, "push", url(server), "HEAD:" + GitGate.INCOMING + "task-1");
        }

        assertThat(gate.log("task-1", null)).contains("add agent.txt");
        // In full, as 'gate approve --commit' takes it: seven characters are refused there.
        assertThat(gate.log("task-1", null))
                .startsWith(git(work, "rev-parse", "HEAD").standardOutput().strip() + " ");
    }

    // A reviewer judges a commit also by who made it and what it says of its help: the window
    // checks one Assisted-by and no Co-Authored-By, and could not without them.
    @Test
    void theReviewNamesEachCommitsAuthorCommitterAndTrailers() throws IOException {
        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        final TaskToken token = TaskToken.mint();
        try (GitHttpServer server = serve(token)) {
            git(root, "init", work.toString());
            git(work, "config", "http.extraHeader", "Authorization: " + token.basicAuthorization());
            makeCommit("agent.txt", "written by the agent");
            git(
                    work,
                    "commit",
                    "--amend",
                    "--author=Ann Agent <ann@example.org>",
                    "-m",
                    "add agent.txt\n\nWhy it was added.\n\nAssisted-by: Some Tool\n"
                            + "Co-Authored-By: Bob <bob@example.org>");
            git(work, "push", url(server), "HEAD:" + GitGate.INCOMING + "task-1");
        }
        final String head = git(work, "rev-parse", "HEAD").standardOutput().strip();
        final String committer =
                git(work, "log", "-1", "--format=%cn <%ce>").standardOutput().strip();

        final List<GitGate.Made> made = gate.made("task-1", null);

        assertThat(made).hasSize(1);
        assertThat(made.getFirst().commit()).isEqualTo(head);
        assertThat(made.getFirst().subject()).isEqualTo("add agent.txt");
        assertThat(made.getFirst().author()).isEqualTo("Ann Agent <ann@example.org>");
        assertThat(made.getFirst().committer()).isEqualTo(committer);
        assertThat(made.getFirst().trailers())
                .containsExactly("Assisted-by: Some Tool", "Co-Authored-By: Bob <bob@example.org>");
    }

    // The agent writes every byte of its commit. A unit or record separator in its subject or its
    // name must neither put another author and an Assisted-by it does not have on its commit, nor
    // drop an earlier commit of the push from the list the reviewer judges.
    @Test
    void separatorBytesInASubjectAndAnAuthorNameCannotForgeOrHide() {
        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        final String tree = object("tree", "");
        final String hidden =
                object(
                        "commit",
                        "tree "
                                + tree
                                + "\nauthor Hid\u001eden <hidden@example.org> 1 +0000"
                                + "\ncommitter C <c@example.org> 1 +0000"
                                + "\n\nthe earlier one\n");
        final String subject =
                "real\u001fMallory <m@example.org>\u001fMallory <m@example.org>"
                        + "\u001fAssisted-by: Forged\u001e";
        final String forging =
                object(
                        "commit",
                        "tree "
                                + tree
                                + "\nparent "
                                + hidden
                                + "\nauthor Eve <eve@example.org> 1 +0000"
                                + "\ncommitter C <c@example.org> 1 +0000"
                                + "\n\n"
                                + subject
                                + "\n");
        incoming("task-1", forging);

        final List<GitGate.Made> made = gate.made("task-1", null);

        assertThat(made)
                .extracting(GitGate.Made::commit, GitGate.Made::author, GitGate.Made::trailers)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(
                                forging, "Eve <eve@example.org>", List.of()),
                        org.assertj.core.groups.Tuple.tuple(
                                hidden, "Hid\u001eden <hidden@example.org>", List.of()));
        assertThat(made.getFirst().subject()).isEqualTo(subject);
    }

    // An annotated tag pushed to the incoming ref is peeled by 'git log', which would name the
    // makers of a commit the ref does not hold.
    @Test
    void anIncomingRefThatIsATagNamesNoMakers() {
        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        final String commit =
                object(
                        "commit",
                        "tree "
                                + object("tree", "")
                                + "\nauthor Ann <ann@example.org> 1 +0000"
                                + "\ncommitter C <c@example.org> 1 +0000"
                                + "\n\nthe commit\n");
        final String tag =
                object(
                        "tag",
                        "object "
                                + commit
                                + "\ntype commit\ntag t\ntagger T <t@example.org> 1 +0000\n\nm\n");
        incoming("task-1", tag);

        assertThat(gate.madeHead("task-1")).isNull();
    }

    // One huge subject, name or trailer block made the Pending reply outgrow what varlink carries,
    // and Pending then failed for every task, not just the one that pushed it.
    @Test
    void aHugeSubjectNameAndTrailerBlockAreCapped() {
        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        final StringBuilder trailers = new StringBuilder();
        trailers.append("Assisted-by: ").append("t".repeat(5000)).append('\n');
        for (int index = 0; index < 60; index++) {
            trailers.append("Assisted-by: Tool ").append(index).append('\n');
        }
        final String commit =
                object(
                        "commit",
                        "tree "
                                + object("tree", "")
                                + "\nauthor "
                                + "a".repeat(5000)
                                + " <a@example.org> 1 +0000"
                                + "\ncommitter C <c@example.org> 1 +0000"
                                + "\n\n"
                                // A pair of surrogates each: a cut between the two is no text.
                                + "x"
                                + "😀".repeat(100_000)
                                + "\n\n"
                                + "body ".repeat(10_000)
                                + "\n\n"
                                + trailers);
        incoming("task-1", commit);

        final GitGate.Made head = gate.madeHead("task-1");

        assertThat(head).isNotNull();
        assertThat(head.subject()).isEqualTo("x" + "😀".repeat(999));
        assertThat(head.author()).isEqualTo("a".repeat(1000));
        assertThat(head.trailers())
                .hasSize(50)
                .allSatisfy(trailer -> assertThat(trailer).hasSizeLessThanOrEqualTo(1000));
        assertThat(head.trailers().getFirst())
                .isEqualTo(("Assisted-by: " + "t".repeat(5000)).substring(0, 1000));
        assertThat(head.message()).isNotNull();
        assertThat(head.message().codePointCount(0, head.message().length())).isEqualTo(16 * 1024);
    }

    // git reads only the last paragraph as trailers, so a Co-Authored-By above it is in no trailer
    // list; the reviewer's window still has to see it.
    @Test
    void theMessageCarriesACoAuthoredByOutsideTheTrailers() {
        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        final String message =
                "add it\n\nCo-Authored-By: Bob <bob@example.org>\n\nWhy it was added.\n\n"
                        + "Assisted-by: Some Tool\n";
        final String commit =
                object(
                        "commit",
                        "tree "
                                + object("tree", "")
                                + "\nauthor Ann <ann@example.org> 1 +0000"
                                + "\ncommitter C <c@example.org> 1 +0000"
                                + "\n\n"
                                + message);
        incoming("task-1", commit);

        final GitGate.Made head = gate.madeHead("task-1");

        assertThat(head).isNotNull();
        assertThat(head.trailers()).containsExactly("Assisted-by: Some Tool");
        assertThat(head.message()).isEqualTo(message);
        assertThat(gate.made("task-1", null).getFirst().message()).isEqualTo(message);
    }

    /** Writes an object into the mirror byte for byte, as an agent can, and returns its id. */
    private String object(String type, String content) {
        return runner.runOrFail(
                        Command.of(
                                        "git",
                                        "--git-dir",
                                        mirror.toString(),
                                        "hash-object",
                                        "-w",
                                        "-t",
                                        type,
                                        "--stdin")
                                .withInput(content))
                .standardOutput()
                .strip();
    }

    /** Points an incoming ref of the mirror at an object, as a push of it would. */
    private void incoming(String name, String object) {
        git(root, "--git-dir", mirror.toString(), "update-ref", GitGate.INCOMING + name, object);
    }

    @Test
    void theReviewNamesWhatIsDangerousByKindFirstAndReformattingLast() throws IOException {

        // A one-line workflow change beside a large reformat: the workflow is the finding, and a
        // raw patch in path order put the reformat first.
        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        final TaskToken token = TaskToken.mint();
        final String before;

        try (GitHttpServer server = serve(token)) {
            git(root, "init", work.toString());
            git(work, "config", "http.extraHeader", "Authorization: " + token.basicAuthorization());
            makeCommit("app.txt", "one\ntwo\n");
            makeCommit("notes.txt", "a\nb\n");
            before = git(work, "rev-parse", "HEAD").standardOutput().strip();
            Files.writeString(work.resolve("app.txt"), "one  \n\ntwo\n");
            Files.writeString(work.resolve("notes.txt"), "a\nb\nc\n");
            Files.createDirectories(work.resolve(".github/workflows"));
            Files.writeString(work.resolve(".github/workflows/ci.yml"), "on: push\n");
            Files.writeString(
                    work.resolve("api.go"),
                    "// Code generated by a tool. DO NOT EDIT.\npackage api\n");
            git(work, "add", ".");
            git(work, "commit", "-m", "the agent's change");
            git(work, "push", url(server), "HEAD:" + GitGate.INCOMING + "task-1");
        }

        final ReviewRanking.Review review = gate.rankedReview("task-1", before);

        assertThat(review.files())
                .as("against the commit before the change, the reformat is a reformat")
                .extracting(ReviewRanking.File::path, ReviewRanking.File::rank)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(
                                ".github/workflows/ci.yml", ReviewRanking.Rank.DANGEROUS),
                        org.assertj.core.groups.Tuple.tuple(
                                "notes.txt", ReviewRanking.Rank.ORDINARY),
                        org.assertj.core.groups.Tuple.tuple("api.go", ReviewRanking.Rank.GENERATED),
                        org.assertj.core.groups.Tuple.tuple(
                                "app.txt", ReviewRanking.Rank.REFORMATTING));
        assertThat(review.files().getFirst().reason()).contains("CI definition");
        // The patch follows the same order, not the tree's.
        assertThat(review.patch().indexOf("ci.yml"))
                .isLessThan(review.patch().indexOf("notes.txt"));
        assertThat(review.patch().indexOf("notes.txt"))
                .isLessThan(review.patch().indexOf("api.go"));
        assertThat(review.patch().indexOf("api.go")).isLessThan(review.patch().indexOf("app.txt"));
    }

    @Test
    void aPendingPushAnswersTheBlobIdOfEachFileItHolds() throws IOException {
        // What reached a task is matched by content, and git already names content by its id.
        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        git(root, "init", "-b", "main", work.toString());
        Files.createDirectories(work.resolve("docs"));
        makeCommit("docs/h.txt", "hi\n");
        git(work, "push", mirror.toString(), "HEAD:" + GitGate.INCOMING + "blobs");

        final GitGate.Blobs blobs = gate.blobs("blobs", List.of("docs/h.txt", "gone.txt"));

        assertThat(blobs.format()).as("the mirror's object format").isEqualTo("sha1");
        assertThat(blobs.byPath())
                .as("the id git gives the content, and nothing for a path the push lacks")
                .containsExactly(
                        java.util.Map.entry(
                                "docs/h.txt", "45b983be36b73c0788dc9cbcb76cbb80fc7bb057"));
    }

    @Test
    void aPathGitWouldReadAsMagicAndALinkAreAnsweredAsTheyAre() throws IOException {
        // A pushed path is a name, never a pathspec; a link's blob is its target's name.
        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        git(root, "init", "-b", "main", work.toString());
        Files.writeString(work.resolve(":magic.txt"), "hi\n");
        Files.createSymbolicLink(work.resolve("link"), Path.of("hi\n"));
        git(work, "add", ".");
        git(work, "commit", "-m", "a magic name and a link");
        git(work, "push", mirror.toString(), "HEAD:" + GitGate.INCOMING + "blobs");

        final GitGate.Blobs blobs = gate.blobs("blobs", List.of(":magic.txt", "link"));

        assertThat(blobs.byPath())
                .as("the file by its own name, and nothing for the link")
                .containsExactly(
                        java.util.Map.entry(
                                ":magic.txt", "45b983be36b73c0788dc9cbcb76cbb80fc7bb057"));
    }

    @Test
    void lineEndingNoiseDoesNotHideRealChangesInTheReview() throws IOException {
        // Guards the review contract: filtering noise must leave every real edit available.
        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        git(root, "init", "-b", "main", work.toString());
        makeCommit("mixed.txt", "one\r\ntwo\r\nthree\r\n");
        makeCommit("pure.txt", "unchanged\r\n");
        makeCommit("ordinary.txt", "before\n");
        Files.write(work.resolve("binary.dat"), new byte[] {0, 1});
        git(work, "add", ".");
        git(work, "commit", "-m", "binary");
        git(work, "push", mirror.toString(), "HEAD:refs/heads/main");
        Files.writeString(work.resolve("mixed.txt"), "one\ntwo changed\nthree\n");
        Files.writeString(work.resolve("pure.txt"), "unchanged\n");
        git(work, "add", ".");
        git(work, "commit", "-m", "line endings and a real edit");
        Files.writeString(work.resolve("ordinary.txt"), "after\n");
        Files.write(work.resolve("binary.dat"), new byte[] {0, 2});
        git(work, "add", ".");
        git(work, "commit", "-m", "ordinary and binary");
        git(work, "push", mirror.toString(), "HEAD:" + GitGate.INCOMING + "review");

        final ReviewRanking.Review raw = gate.rankedReview("review", "main");
        final ReviewRanking.Review ignored = gate.rankedReview("review", "main", true);
        final var softly = new org.assertj.core.api.SoftAssertions();
        softly.assertThat(gate.rankedReview("review", "main", false))
                .as("false preserves the default review")
                .isEqualTo(raw);
        softly.assertThat(raw.files())
                .extracting(ReviewRanking.File::path)
                .as("all changed files are available")
                .containsExactlyInAnyOrder("mixed.txt", "pure.txt", "ordinary.txt", "binary.dat");
        softly.assertThat(raw.patch())
                .as("raw patch retains line ending changes")
                .contains("-unchanged\r", "+unchanged\n");
        softly.assertThat(ignored.patch())
                .as("filtered patch retains real changes")
                .doesNotContain("diff --git a/pure.txt", "-one\r", "+one\n")
                .contains("-two\r", "+two changed\n", "-before\n", "+after\n");
        softly.assertThat(ignored.files())
                .as("switch preserves file measurements and ranking")
                .isEqualTo(raw.files());
        for (final ReviewRanking.File file : raw.files()) {
            final int expected =
                    file.path().equals("binary.dat") ? -1 : file.path().equals("pure.txt") ? 0 : 1;
            softly.assertThat(file)
                    .as("%s normalized counts", file.path())
                    .extracting(
                            ReviewRanking.File::addedIgnoringLineEndings,
                            ReviewRanking.File::removedIgnoringLineEndings)
                    .containsExactly(expected, expected);
        }
        softly.assertAll();
    }

    @Test
    void aTaskMayPushToItsOwnRefAndToNothingElseInTheMirror() throws IOException {

        // Measured on 2026-09-29: a plain push landed in the mirror's refs/heads, which is the
        // history the next task clones from and the base every review compares against.
        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        final TaskToken token = TaskToken.mint();
        final GitHttpServer server =
                new GitHttpServer(
                        new InetSocketAddress(InetAddress.getLoopbackAddress(), 0),
                        mirror,
                        token,
                        new GitSubprocess(),
                        GitGate.INCOMING + "task-1");
        server.start();
        try (server) {
            git(root, "init", work.toString());
            git(work, "config", "http.extraHeader", "Authorization: " + token.basicAuthorization());
            makeCommit("agent.txt", "written by the agent");

            // Refused in git's own words, which an agent reads and corrects: a bare 403 read to
            // Claude Code as "an authentication issue on the git server", and it gave up (measured
            // 2026-10-01).
            assertThatThrownBy(() -> git(work, "push", url(server), "HEAD:refs/heads/main"))
                    .as("a branch of the mirror")
                    .hasMessageContaining("remote rejected")
                    .hasMessageContaining("this task's work goes to " + GitGate.INCOMING + "task-1")
                    .hasMessageContaining("remote: ")
                    .hasMessageContaining("push with 'git push porelo'")
                    // git's own words for a 403, not the digits: the server's random port can hold
                    // them (40305 did).
                    .hasMessageNotContaining("returned error: 403");
            assertThatThrownBy(
                            () ->
                                    git(
                                            work,
                                            "push",
                                            url(server),
                                            "HEAD:" + GitGate.INCOMING + "task-2"))
                    .as("another task's ref")
                    .hasMessageContaining("remote rejected");
            git(work, "push", url(server), "HEAD:" + GitGate.INCOMING + "task-1");
            // Its rescue, beside it: pushed through this same gate when the task is removed with
            // work it never handed back. Refused until 2026-09-30, so every rescue failed.
            git(work, "push", url(server), "HEAD:" + GitGate.INCOMING + "task-1" + GitGate.RESCUED);
            assertThatThrownBy(
                            () ->
                                    git(
                                            work,
                                            "push",
                                            url(server),
                                            "HEAD:"
                                                    + GitGate.INCOMING
                                                    + "task-2"
                                                    + GitGate.RESCUED))
                    .as("another task's rescue")
                    .hasMessageContaining("remote rejected");
        }

        assertThat(gate.resolves("refs/heads/main")).isFalse();
        assertThat(gate.resolves(GitGate.INCOMING + "task-2")).isFalse();
        assertThat(gate.log("task-1", null)).contains("add agent.txt");
    }

    @Test
    void aGateToldToRefusePushesTakesNoPushOfItsTaskYetServesItsFetches() throws IOException {

        // The gate of a task whose start recorded no right to push: nothing it sends is taken,
        // its own ref and its rescue included, while what the gate holds of it is still fetched.
        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        final TaskToken token = TaskToken.mint();
        final String own = GitGate.INCOMING + "task-1";
        git(root, "init", work.toString());
        git(work, "config", "http.extraHeader", "Authorization: " + token.basicAuthorization());
        makeCommit("agent.txt", "written by the agent");
        // What the gate already holds of the task, put there past the server.
        git(work, "push", mirror.toString(), "HEAD:" + own);
        final String held = git(work, "rev-parse", "HEAD").standardOutput().strip();
        makeCommit("later.txt", "written after the gate was told to refuse");
        final String refused = git(work, "rev-parse", "HEAD").standardOutput().strip();
        final GitHttpServer server =
                new GitHttpServer(
                                new InetSocketAddress(InetAddress.getLoopbackAddress(), 0),
                                mirror,
                                token,
                                new GitSubprocess(),
                                own)
                        .refusingPushes("RightMissing: push (push to the gate)");
        server.start();
        try (server) {
            assertThatThrownBy(() -> git(work, "push", url(server), "HEAD:" + own))
                    .as("a push to the task's own ref")
                    .isInstanceOf(RuntimeException.class);
            assertThatThrownBy(
                            () -> git(work, "push", url(server), "HEAD:" + own + GitGate.RESCUED))
                    .as("a push to the task's rescue ref")
                    .isInstanceOf(RuntimeException.class);
            assertThatThrownBy(() -> git(work, "push", url(server), ":" + own))
                    .as("a deletion of the task's own ref")
                    .isInstanceOf(RuntimeException.class);

            git(work, "fetch", "-q", url(server), own + ":refs/remotes/gate/own");
            assertThat(git(work, "rev-parse", "refs/remotes/gate/own").standardOutput().strip())
                    .as("what the gate holds of the task, fetched through it")
                    .isEqualTo(held);
        }

        assertThat(git(mirror, "rev-parse", own).standardOutput().strip())
                .as("the task's own ref did not move")
                .isEqualTo(held);
        assertThat(gate.resolves(own + GitGate.RESCUED))
                .as("whether a rescue ref was made")
                .isFalse();
        assertThat(
                        runner.run(
                                        Command.of(
                                                "git",
                                                "--git-dir",
                                                mirror.toString(),
                                                "cat-file",
                                                "-e",
                                                refused))
                                .successful())
                .as("whether the refused push's commit reached the mirror")
                .isFalse();
    }

    /**
     * An online task's gate: passes its incoming ref on to the upstream as {@code porelo/<task>},
     * as the task's gate does.
     */
    private GitHttpServer passingOn(
            final GitGate gate,
            final TaskToken token,
            final String task,
            final java.util.concurrent.atomic.AtomicInteger refreshes,
            final Duration pace) {
        final GitHttpServer server =
                new GitHttpServer(
                        new InetSocketAddress(InetAddress.getLoopbackAddress(), 0),
                        mirror,
                        token,
                        new GitSubprocess(),
                        GitGate.INCOMING + task,
                        new GitHttpServer.Upstream() {
                            @Override
                            public void refresh() {
                                refreshes.incrementAndGet();
                                gate.refresh();
                            }

                            @Override
                            public @org.jspecify.annotations.Nullable String passOn(
                                    String ref, String commit) {
                                return gate.passOn("porelo/" + task, commit);
                            }
                        },
                        pace);
        server.start();
        return server;
    }

    @Test
    void anOnlineTasksPushArrivesAtTheUpstreamBeforeItReturnsWithForceOnItsOwnBranch()
            throws IOException {
        // An online task held the real key through an ssh-agent socket and could push anywhere it
        // reached; now its gate passes its own branch on, and the container holds nothing.
        final Path upstream = upstreamWithMain();
        final GitGate gate = gate(GateMode.ONLINE, upstream.toString());
        final TaskToken token = TaskToken.mint();
        try (GitHttpServer server =
                passingOn(
                        gate,
                        token,
                        "task-1",
                        new java.util.concurrent.atomic.AtomicInteger(),
                        Duration.ZERO)) {
            git(
                    root,
                    "clone",
                    "--quiet",
                    "-c",
                    "http.extraHeader=Authorization: " + token.basicAuthorization(),
                    url(server),
                    work.toString());
            makeCommit("agent.txt", "written by the agent");
            git(work, "push", url(server), "HEAD:" + GitGate.INCOMING + "task-1");
            assertThat(git(upstream, "log", "--format=%s", "-1", "porelo/task-1").standardOutput())
                    .contains("add agent.txt");

            git(work, "commit", "--amend", "-m", "rewritten by the agent");
            git(work, "push", "--force", url(server), "HEAD:" + GitGate.INCOMING + "task-1");
            assertThat(git(upstream, "log", "--format=%s", "-1", "porelo/task-1").standardOutput())
                    .as("a rebase of its own branch")
                    .contains("rewritten by the agent");
            assertThat(git(upstream, "log", "--format=%s", "-1", "main").standardOutput())
                    .contains("the project");
        }
    }

    @Test
    void aPushTheUpstreamRefusesFailsTheAgentsPushAndLeavesNothingInTheMirror() throws IOException {
        final Path upstream = upstreamWithMain();
        Files.writeString(
                upstream.resolve("hooks/pre-receive"),
                "#!/bin/sh\necho 'protected: no porelo branches here'" + " >&2\nexit 1\n");
        upstream.resolve("hooks/pre-receive").toFile().setExecutable(true);
        final GitGate gate = gate(GateMode.ONLINE, upstream.toString());
        final TaskToken token = TaskToken.mint();
        try (GitHttpServer server =
                passingOn(
                        gate,
                        token,
                        "task-1",
                        new java.util.concurrent.atomic.AtomicInteger(),
                        Duration.ZERO)) {
            git(
                    root,
                    "clone",
                    "--quiet",
                    "-c",
                    "http.extraHeader=Authorization: " + token.basicAuthorization(),
                    url(server),
                    work.toString());
            makeCommit("agent.txt", "written by the agent");

            assertThatThrownBy(
                            () ->
                                    git(
                                            work,
                                            "push",
                                            url(server),
                                            "HEAD:" + GitGate.INCOMING + "task-1"))
                    .hasMessageContaining("remote rejected")
                    .hasMessageContaining("the forge refused it");
        }
        assertThat(gate.resolves(GitGate.INCOMING + "task-1"))
                .as("what the forge did not take")
                .isFalse();
    }

    @Test
    @org.junit.jupiter.api.Timeout(60)
    void aPushToAForgeThatNeverAnswersEndsWithinTheLimitAndSaysTheForgeWasSilent()
            throws Exception {
        // A forge that takes the connection and then says nothing: the agent's push waited the
        // runner's whole limit, holding one of the gate's slots, and was then told the forge had
        // refused it.
        final List<java.net.Socket> held =
                java.util.Collections.synchronizedList(new ArrayList<>());
        try (java.net.ServerSocket silent =
                new java.net.ServerSocket(0, 50, InetAddress.getLoopbackAddress())) {
            Thread.ofVirtual()
                    .start(
                            () -> {
                                try {
                                    while (true) {
                                        held.add(silent.accept());
                                    }
                                } catch (IOException ex) {
                                    // Closed at the test's end.
                                }
                            });
            final Path seed = upstreamWithMain();
            final String upstream = "http://127.0.0.1:" + silent.getLocalPort() + "/shop.git";
            final GitGate gate =
                    new GitGate(runner, mirror, GateMode.ONLINE, upstream, seed.toString())
                            .passingOnWithin(Duration.ofSeconds(2));
            gate.initialize();
            final TaskToken token = TaskToken.mint();
            final java.time.Instant started;
            try (GitHttpServer server =
                    passingOn(
                            gate,
                            token,
                            "task-1",
                            new java.util.concurrent.atomic.AtomicInteger(),
                            Duration.ZERO)) {
                git(
                        root,
                        "clone",
                        "--quiet",
                        "-c",
                        "http.extraHeader=Authorization: " + token.basicAuthorization(),
                        url(server),
                        work.toString());
                makeCommit("agent.txt", "written by the agent");
                started = java.time.Instant.now();

                assertThatThrownBy(
                                () ->
                                        git(
                                                work,
                                                "push",
                                                url(server),
                                                "HEAD:" + GitGate.INCOMING + "task-1"))
                        .hasMessageContaining("remote rejected")
                        .hasMessageContaining("the forge did not answer within 2 s")
                        .hasMessageContaining("whether it took the push is not known")
                        .hasMessageNotContaining("refused it");
            }
            assertThat(Duration.between(started, java.time.Instant.now()))
                    .as("within the gate's limit, with time for git on both ends")
                    .isLessThan(Duration.ofSeconds(20));
            assertThat(gate.resolves(GitGate.INCOMING + "task-1"))
                    .as("what the forge did not take is not kept; the agent pushes again")
                    .isFalse();
        } finally {
            for (final java.net.Socket socket : held) {
                socket.close();
            }
        }
    }

    @Test
    void aPushTheForgeRefusesDoesNotSetBackOneThatWasTakenWhileItWaited() throws IOException {
        // The refused push put the ref back to where it found it, over the push that came after
        // and was taken: the mirror then held neither.
        final GitGate gate = gate(GateMode.ONLINE, upstreamWithMain().toString());
        final String later =
                git(root, "--git-dir", mirror.toString(), "rev-parse", "refs/heads/main")
                        .standardOutput()
                        .strip();
        final TaskToken token = TaskToken.mint();
        final GitHttpServer server =
                new GitHttpServer(
                        new InetSocketAddress(InetAddress.getLoopbackAddress(), 0),
                        mirror,
                        token,
                        new GitSubprocess(),
                        GitGate.INCOMING + "task-1",
                        new GitHttpServer.Upstream() {
                            @Override
                            public void refresh() {
                                gate.refresh();
                            }

                            @Override
                            public @org.jspecify.annotations.Nullable String passOn(
                                    String ref, String commit) {
                                // Another push of the task, taken while this one waited.
                                git(root, "--git-dir", mirror.toString(), "update-ref", ref, later);
                                return "the forge is busy";
                            }
                        },
                        Duration.ZERO);
        server.start();
        try (server) {
            git(
                    root,
                    "clone",
                    "--quiet",
                    "-c",
                    "http.extraHeader=Authorization: " + token.basicAuthorization(),
                    url(server),
                    work.toString());
            makeCommit("agent.txt", "written by the agent");

            assertThatThrownBy(
                            () ->
                                    git(
                                            work,
                                            "push",
                                            url(server),
                                            "HEAD:" + GitGate.INCOMING + "task-1"))
                    .hasMessageContaining("the forge is busy");
        }
        assertThat(
                        git(
                                        root,
                                        "--git-dir",
                                        mirror.toString(),
                                        "rev-parse",
                                        GitGate.INCOMING + "task-1")
                                .standardOutput()
                                .strip())
                .isEqualTo(later);
    }

    @Test
    @org.junit.jupiter.api.Timeout(60)
    void aPushThatLandedBeforeTheForgeStalledIsPassedOn() throws IOException {
        // The forge set the branch and then hung: ended at the limit is not "nothing was passed
        // on", and saying so would have the agent believe its work is not there.
        final Path upstream = upstreamWithMain();
        Files.writeString(upstream.resolve("hooks/post-receive"), "#!/bin/sh\nexec sleep 30\n");
        upstream.resolve("hooks/post-receive").toFile().setExecutable(true);
        final GitGate gate =
                gate(GateMode.ONLINE, upstream.toString()).passingOnWithin(Duration.ofSeconds(2));
        final String commit =
                git(root, "--git-dir", mirror.toString(), "rev-parse", "refs/heads/main")
                        .standardOutput()
                        .strip();

        assertThat(gate.passOn("porelo/task-1", commit)).isNull();
        assertThat(git(upstream, "rev-parse", "refs/heads/porelo/task-1").standardOutput().strip())
                .isEqualTo(commit);
    }

    @Test
    @org.junit.jupiter.api.Timeout(60)
    void aPushTheStalledForgeDoesNotHoldSaysSo() throws IOException {
        final Path upstream = upstreamWithMain();
        Files.writeString(upstream.resolve("hooks/pre-receive"), "#!/bin/sh\nexec sleep 30\n");
        upstream.resolve("hooks/pre-receive").toFile().setExecutable(true);
        final GitGate gate =
                gate(GateMode.ONLINE, upstream.toString()).passingOnWithin(Duration.ofSeconds(2));
        final String commit =
                git(root, "--git-dir", mirror.toString(), "rev-parse", "refs/heads/main")
                        .standardOutput()
                        .strip();

        assertThat(gate.passOn("porelo/task-1", commit))
                .isEqualTo(
                        "the forge did not answer within 2 s and did not hold the push when"
                                + " asked after - push again");
    }

    @Test
    void aRefusalByTheForgeKeepsTheForgesOwnWords() throws IOException {
        final Path upstream = upstreamWithMain();
        Files.writeString(
                upstream.resolve("hooks/pre-receive"),
                "#!/bin/sh\necho 'protected: no porelo branches here'" + " >&2\nexit 1\n");
        upstream.resolve("hooks/pre-receive").toFile().setExecutable(true);
        final GitGate gate = gate(GateMode.ONLINE, upstream.toString());
        final String commit =
                git(root, "--git-dir", mirror.toString(), "rev-parse", "refs/heads/main")
                        .standardOutput()
                        .strip();

        final String said = gate.passOn("porelo/task-1", commit);

        assertThat(said)
                .as("the forge's words, after Porelo's own sentence")
                .startsWith("the forge refused it: ")
                .contains("remote: protected: no porelo branches here")
                .contains("[remote rejected]")
                .contains("pre-receive hook declined");
        // Harm: the agent and gate.log would read the host's mirror path and Porelo's git options.
        assertThat(said)
                .as("no Porelo command line, mirror path or git option")
                .doesNotContain("--git-dir", mirror.toString(), "credential.helper", "push --force")
                .doesNotContain("\n");
    }

    /** A key file a lending hands ssh, as Porelo's own leases do. */
    private static final String KEY = "/keys/porelo/id_test";

    /** The push a gate runs, with the key in its environment as a lease puts it there. */
    private Command pushOf(final String upstream) {
        return Command.of(
                        "git",
                        "--git-dir",
                        mirror.toString(),
                        "push",
                        "--force",
                        "--end-of-options",
                        upstream,
                        "abc:refs/heads/porelo/task-1")
                .withEnvironment(
                        Map.of("GIT_SSH_COMMAND", "ssh -i " + KEY + " -o IdentitiesOnly=yes"));
    }

    @Test
    void gitsOwnReasonIsKeptWithoutTheMirrorAKeyPathOrAnAddresssCredential() {
        final String upstream = "https://jo:s3cret@forge.example/acme/shop.git";
        final GitGate gate = new GitGate(runner, mirror, GateMode.ONLINE, upstream);
        final Command push = pushOf(upstream);

        final String said =
                gate.refusal(
                        new org.fuin.porelo.core.process.CommandException(
                                push,
                                new CommandResult(
                                        push,
                                        128,
                                        "",
                                        "fatal: not a git repository: '"
                                                + mirror
                                                + "'\nLoad key \""
                                                + KEY
                                                + "\": invalid format\nerror: failed to push some"
                                                + " refs to 'https://jo:s3cret@other.example/x.git'\n"
                                                + "fatal: unable to access '"
                                                + upstream
                                                + "'\n")));

        assertThat(said)
                .as("git's own reason stays, the mirror named as such")
                .startsWith("the push to the upstream failed: ")
                .contains("not a git repository: 'the mirror'")
                .contains("invalid format")
                .contains("failed to push some refs");
        // Harm: the agent and gate.log would learn the host's paths and an address's password.
        assertThat(said)
                .as("no mirror path, key path or credential of an address")
                .doesNotContain(mirror.toString(), KEY, "s3cret", "jo:");
    }

    @Test
    void aGitThatNeverRanIsSaidSoWithItsOwnReason() {
        final GitGate gate = new GitGate(runner, mirror, GateMode.ONLINE, "/elsewhere/up.git");

        final String said =
                gate.refusal(
                        new org.fuin.porelo.core.process.CommandException(
                                pushOf("/elsewhere/up.git"),
                                new IOException("No such file or directory")));

        assertThat(said)
                .as("git could not be run, and why")
                .isEqualTo("git could not be run: No such file or directory");
    }

    @Test
    void theForgesLinesKeepOnlyPrintableCharactersAndAreCutAtABound() {
        final GitGate gate = new GitGate(runner, mirror, GateMode.ONLINE, "/elsewhere/up.git");
        final Command push = pushOf("/elsewhere/up.git");

        final String said =
                gate.refusal(
                        new org.fuin.porelo.core.process.CommandException(
                                push,
                                new CommandResult(
                                        push,
                                        1,
                                        "",
                                        "remote: \u001b[31mred\u001b[0m words\u0007\nremote: "
                                                + "x".repeat(5000)
                                                + "\n")));

        // Harm: a forge's escape sequences would act on the person's terminal reading gate.log.
        assertThat(said)
                .as("no control character")
                .contains("remote: [31mred[0m words")
                .doesNotContain("\u001b", "\u0007");
        assertThat(said.length()).as("bounded").isLessThan(2100);
        assertThat(said).as("saying it was cut").endsWith("(cut at 2000 characters)");
    }

    /**
     * Lends nothing but answers a refused push with words of its own, as a credential's help does.
     */
    private static GitCredentials answering(final @org.jspecify.annotations.Nullable String said) {
        return url ->
                new GitCredentials.Lease() {
                    @Override
                    public Map<String, String> environment() {
                        return Map.of("GIT_SSH_COMMAND", "ssh -i " + KEY);
                    }

                    @Override
                    public List<String> arguments() {
                        return List.of();
                    }

                    @Override
                    public GateException failure(
                            final org.fuin.porelo.core.process.CommandException failure) {
                        return new GateException("help", failure) {
                            private static final long serialVersionUID = 1L;

                            @Override
                            public @org.jspecify.annotations.Nullable String getMessage() {
                                return said;
                            }
                        };
                    }

                    @Override
                    public void close() {}
                };
    }

    private String refusedThrough(final GitCredentials lending) throws IOException {
        final Path upstream = upstreamWithMain();
        Files.writeString(
                upstream.resolve("hooks/pre-receive"),
                "#!/bin/sh\necho 'protected: no porelo branches here' >&2\nexit 1\n");
        upstream.resolve("hooks/pre-receive").toFile().setExecutable(true);
        final GitGate gate = gate(GateMode.ONLINE, upstream.toString()).using(lending);
        final String commit =
                git(root, "--git-dir", mirror.toString(), "rev-parse", "refs/heads/main")
                        .standardOutput()
                        .strip();
        return String.valueOf(gate.passOn("porelo/task-1", commit));
    }

    @Test
    void aCredentialsHelpIsSaidAsPorelosWithoutItsCommandLineTheMirrorOrTheKey()
            throws IOException {
        final String said =
                refusedThrough(
                        answering(
                                "The push was refused. Credential: file "
                                        + KEY
                                        + " (SHA256:abc). The remote command failed; its cause has"
                                        + " not been identified. Run 'porelo credentials keys' to"
                                        + " choose a key. Run: 'porelo' 'credentials' 'try-push'"
                                        + " 'ssh://git@forge.example/acme/shop.git' '--repository' '"
                                        + mirror
                                        + "' '--refspec' 'abc:refs/heads/porelo/task-1' '--file' '"
                                        + KEY
                                        + "'"));

        assertThat(said)
                .as("Porelo's help, not put in the forge's mouth")
                .doesNotStartWith("the forge refused it")
                .contains("The push was refused.")
                .contains("porelo credentials keys");
        // Harm: the agent would be handed a command line holding the host's mirror and key paths.
        assertThat(said)
                .as("no command line, mirror path or key path")
                .doesNotContain("try-push", mirror.toString(), KEY);
    }

    @Test
    void aCredentialsHelpWithNoWordsLeavesTheForgesOwn() throws IOException {
        final String said = refusedThrough(answering(null));

        assertThat(said)
                .as("the forge's words, never 'null'")
                .startsWith("the forge refused it: ")
                .contains("protected: no porelo branches here")
                .doesNotContain("null");
    }

    @Test
    void aPushWhoseArrivalIsRefusedNeverReachesTheUpstreamAndLeavesNothingInTheMirror()
            throws IOException {
        final Path upstream = upstreamWithMain();
        final GitGate gate = gate(GateMode.ONLINE, upstream.toString());
        final TaskToken token = TaskToken.mint();
        final java.util.List<String> judged = new java.util.ArrayList<>();
        final java.util.concurrent.atomic.AtomicInteger passed =
                new java.util.concurrent.atomic.AtomicInteger();
        try (GitHttpServer server =
                new GitHttpServer(
                                new InetSocketAddress(InetAddress.getLoopbackAddress(), 0),
                                mirror,
                                token,
                                new GitSubprocess(),
                                GitGate.INCOMING + "task-1",
                                new GitHttpServer.Upstream() {
                                    @Override
                                    public void refresh() {
                                        gate.refresh();
                                    }

                                    @Override
                                    public @org.jspecify.annotations.Nullable String passOn(
                                            String ref, String commit) {
                                        passed.incrementAndGet();
                                        return gate.passOn("porelo/task-1", commit);
                                    }
                                },
                                Duration.ZERO)
                        .judging(
                                (old, commit) -> {
                                    judged.add(old + " " + commit);
                                    return "commit " + commit + " is not signed";
                                })) {
            server.start();
            git(
                    root,
                    "clone",
                    "--quiet",
                    "-c",
                    "http.extraHeader=Authorization: " + token.basicAuthorization(),
                    url(server),
                    work.toString());
            makeCommit("agent.txt", "written by the agent");
            final String head = git(work, "rev-parse", "HEAD").standardOutput().strip();

            assertThatThrownBy(
                            () ->
                                    git(
                                            work,
                                            "push",
                                            url(server),
                                            "HEAD:" + GitGate.INCOMING + "task-1"))
                    .hasMessageContaining("remote rejected")
                    .hasMessageContaining("is not signed");
            assertThat(judged).containsExactly(SignedArrivals.ZERO + " " + head);
        }
        assertThat(passed).as("the upstream is never asked").hasValue(0);
        assertThat(gate.resolves(GitGate.INCOMING + "task-1"))
                .as("what the gate did not take")
                .isFalse();
    }

    @Test
    void aSecondPushWhileTheFirstIsJudgedCannotKeepWhatTheFirstWasRefused() throws Exception {
        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        final TaskToken token = TaskToken.mint();
        git(root, "init", work.toString());
        git(work, "config", "http.extraHeader", "Authorization: " + token.basicAuthorization());
        makeCommit("refused.txt", "the commit the judge refuses");
        final String refused = git(work, "rev-parse", "HEAD").standardOutput().strip();
        makeCommit("on-top.txt", "built on it");
        final String onTop = git(work, "rev-parse", "HEAD").standardOutput().strip();
        final java.util.concurrent.CountDownLatch secondJudged =
                new java.util.concurrent.CountDownLatch(1);
        final java.util.concurrent.atomic.AtomicReference<java.util.concurrent.Future<?>> second =
                new java.util.concurrent.atomic.AtomicReference<>();
        final java.util.concurrent.ExecutorService pushes =
                java.util.concurrent.Executors.newSingleThreadExecutor();
        try (GitHttpServer server =
                new GitHttpServer(
                        new InetSocketAddress(InetAddress.getLoopbackAddress(), 0),
                        mirror,
                        token,
                        new GitSubprocess(),
                        GitGate.INCOMING + "task-1")) {
            // Judges each update by its own commit alone, as a judge that walks from the old side
            // does: the second push names the refused commit as its old side.
            server.judging(
                    (old, commit) -> {
                        if (!commit.equals(refused)) {
                            secondJudged.countDown();
                            return null;
                        }
                        second.set(
                                pushes.submit(
                                        () ->
                                                git(
                                                        work,
                                                        "push",
                                                        "--force",
                                                        url(server),
                                                        onTop
                                                                + ":"
                                                                + GitGate.INCOMING
                                                                + "task-1")));
                        try {
                            secondJudged.await(5, java.util.concurrent.TimeUnit.SECONDS);
                        } catch (InterruptedException ex) {
                            Thread.currentThread().interrupt();
                        }
                        return "commit " + commit + " is refused";
                    });
            server.start();

            assertThatThrownBy(
                            () ->
                                    git(
                                            work,
                                            "push",
                                            url(server),
                                            refused + ":" + GitGate.INCOMING + "task-1"))
                    .hasMessageContaining("is refused");
            try {
                second.get().get(30, java.util.concurrent.TimeUnit.SECONDS);
            } catch (java.util.concurrent.ExecutionException ex) {
                // Refused as stale once the first push's ref was put back: neither is taken.
            }
        } finally {
            pushes.shutdownNow();
        }
        assertThat(gate.resolves(GitGate.INCOMING + "task-1"))
                .as("the ref does not hold the refused commit by way of the second push")
                .isFalse();
    }

    @Test
    void anOnlineTasksGateRefusesDeletingItsBranch() throws IOException {
        final Path upstream = upstreamWithMain();
        final GitGate gate = gate(GateMode.ONLINE, upstream.toString());
        final TaskToken token = TaskToken.mint();
        try (GitHttpServer server =
                passingOn(
                        gate,
                        token,
                        "task-1",
                        new java.util.concurrent.atomic.AtomicInteger(),
                        Duration.ZERO)) {
            git(
                    root,
                    "clone",
                    "--quiet",
                    "-c",
                    "http.extraHeader=Authorization: " + token.basicAuthorization(),
                    url(server),
                    work.toString());
            makeCommit("agent.txt", "written by the agent");
            git(work, "push", url(server), "HEAD:" + GitGate.INCOMING + "task-1");

            assertThatThrownBy(
                            () -> git(work, "push", url(server), ":" + GitGate.INCOMING + "task-1"))
                    .hasMessageContaining("remote rejected")
                    .hasMessageContaining("not deleted");
        }
        assertThat(git(upstream, "rev-parse", "--verify", "porelo/task-1").standardOutput())
                .isNotBlank();
    }

    @Test
    void aFetchOfTheAgentBringsWhatTheUpstreamGainedAtAMeasuredPace() throws IOException {
        final Path upstream = upstreamWithMain();
        final GitGate gate = gate(GateMode.ONLINE, upstream.toString());
        final TaskToken token = TaskToken.mint();
        final java.util.concurrent.atomic.AtomicInteger refreshes =
                new java.util.concurrent.atomic.AtomicInteger();
        try (GitHttpServer server =
                passingOn(gate, token, "task-1", refreshes, Duration.ofMinutes(10))) {
            git(
                    root,
                    "clone",
                    "--quiet",
                    "-c",
                    "http.extraHeader=Authorization: " + token.basicAuthorization(),
                    url(server),
                    work.toString());
            final Path person = root.resolve("person");
            git(root, "clone", "--quiet", upstream.toString(), person.toString());
            Files.writeString(person.resolve("later.txt"), "pushed after the task started\n");
            git(person, "add", "later.txt");
            git(person, "commit", "-m", "a later commit");
            git(person, "push", "--quiet", "origin", "HEAD:main");

            // The clone above already fetched through once; within the pace a fetch gets what that
            // one brought.
            git(work, "fetch", "--quiet", "origin");
            for (int i = 0; i < 20; i++) {
                git(work, "fetch", "--quiet", "origin");
            }
            assertThat(refreshes.get())
                    .as("fetches from the upstream for 22 of the agent's")
                    .isEqualTo(1);
        }
        try (GitHttpServer server = passingOn(gate, token, "task-1", refreshes, Duration.ZERO)) {
            git(work, "fetch", "--quiet", url(server), "main");
            assertThat(git(work, "log", "--format=%s", "-1", "FETCH_HEAD").standardOutput())
                    .contains("a later commit");
        }
    }

    @Test
    void anOnlineGateForgetsATasksPassedOnRefButKeepsAndListsItsRescue() throws IOException {
        // A rescue never went on: forgetting it with the task's ref would lose work nobody has
        // seen.
        final Path upstream = upstreamWithMain();
        final GitGate gate = gate(GateMode.ONLINE, upstream.toString());
        git(root, "clone", "--quiet", mirror.toString(), work.toString());
        makeCommit("agent.txt", "written by the agent");
        git(work, "push", "--quiet", mirror.toString(), "HEAD:" + GitGate.INCOMING + "task-1");
        git(
                work,
                "push",
                "--quiet",
                mirror.toString(),
                "HEAD:" + GitGate.INCOMING + "task-1" + GitGate.RESCUED);

        assertThat(gate.pending())
                .as("what went on waits for nobody")
                .containsExactly("task-1" + GitGate.RESCUED);
        assertThat(gate.waitingWork("task-1"))
                .as("online starts do not block on passed work")
                .isNull();
        assertThat(gate.waiting("task-1").commit())
                .as("review can capture an online ref")
                .isEqualTo(git(work, "rev-parse", "HEAD").trimmedOutput());
        gate.forget("task-1");

        assertThat(gate.resolves(GitGate.INCOMING + "task-1")).isFalse();
        assertThat(gate.resolves(GitGate.INCOMING + "task-1" + GitGate.RESCUED)).isTrue();
        assertThat(
                        gate(GateMode.GATEKEEPING, upstream.toString())
                                .waiting("task-1" + GitGate.RESCUED)
                                .subject())
                .as("guarded names what waits")
                .contains("add agent.txt");
    }

    @Test
    void forgettingATaskAlsoForgetsWhatItsHostPushLastPushed() throws IOException {
        // A new task named like a removed one leased its first push on the removed task's commit,
        // refused as stale for good once the forge branch was deleted.
        final GitGate gate = gate(GateMode.ONLINE, upstreamWithMain().toString());
        final Path pushed = mirror.resolve(GitGate.HOST_PUSHED);
        Files.createDirectories(pushed);
        Files.writeString(pushed.resolve("task-1"), "a".repeat(40) + "\n");
        Files.writeString(pushed.resolve("task-2"), "b".repeat(40) + "\n");
        // A pass-on of task-1 ended unsettled: a new task-1 must not ask the forge and lease on the
        // removed task's branch.
        Files.writeString(pushed.resolve(".task-1" + GitGate.HOST_PUSH_UNSETTLED), "");
        Files.writeString(pushed.resolve(".task-2" + GitGate.HOST_PUSH_UNSETTLED), "");

        gate.forget("task-1");
        gate.forget("task-3");

        assertThat(pushed.resolve("task-1")).doesNotExist();
        assertThat(pushed.resolve(".task-1" + GitGate.HOST_PUSH_UNSETTLED)).doesNotExist();
        assertThat(pushed.resolve("task-2")).as("another task's record").exists();
        assertThat(pushed.resolve(".task-2" + GitGate.HOST_PUSH_UNSETTLED)).exists();
    }

    @Test
    void readsTheRefsAPushWouldUpdateAndRefusesWhatItCannotRead() {
        final String commands =
                pkt(
                                "0".repeat(40)
                                        + " "
                                        + "a".repeat(40)
                                        + " refs/porelo/incoming/t\0report-status\n")
                        + pkt("b".repeat(40) + " " + "c".repeat(40) + " refs/heads/main\n")
                        + "0000PACK";

        assertThat(
                        GitHttpServer.updatedRefs(
                                commands.getBytes(java.nio.charset.StandardCharsets.UTF_8)))
                .containsExactly("refs/porelo/incoming/t", "refs/heads/main");
        assertThatThrownBy(
                        () ->
                                GitHttpServer.updatedRefs(
                                        "00".getBytes(java.nio.charset.StandardCharsets.UTF_8)))
                .isInstanceOf(GateException.class);
        assertThatThrownBy(
                        () ->
                                GitHttpServer.updatedRefs(
                                        (pkt("push-cert\0x\n") + "0000")
                                                .getBytes(java.nio.charset.StandardCharsets.UTF_8)))
                .isInstanceOf(GateException.class);
    }

    private static String pkt(String payload) {
        return String.format(
                        "%04x",
                        payload.getBytes(java.nio.charset.StandardCharsets.UTF_8).length + 4)
                + payload;
    }

    @Test
    void aReviewShowsWhatTheTaskChangedNotWhatTheUpstreamDidSinceItStarted() throws IOException {

        // Two tasks share a mirror. A later task's start refreshed it to the upstream's newer main,
        // and the earlier task's review showed that newer work as its own, removed.
        final Path upstream = upstreamWithMain();
        final GitGate gate = gate(GateMode.GATEKEEPING, upstream.toString());
        git(root, "clone", "--quiet", mirror.toString(), work.toString());
        makeCommit("agent.txt", "written by the agent");
        git(work, "push", "--quiet", mirror.toString(), "HEAD:" + GitGate.INCOMING + "older");
        final Path seed = root.resolve("seed");
        Files.writeString(seed.resolve("origin.txt"), "pushed upstream meanwhile");
        git(seed, "add", "origin.txt");
        git(seed, "commit", "-m", "upstream moves on");
        git(seed, "push", upstream.toString(), "HEAD:refs/heads/main");
        assertThat(gate.refresh()).as("the mirror follows the upstream").isEmpty();

        assertThat(gate.review("older", "main"))
                .contains("written by the agent")
                .doesNotContain("origin.txt");
        assertThat(gate.rankedReview("older", "main").files())
                .extracting(ReviewRanking.File::path)
                .containsExactly("agent.txt");
    }

    @Test
    void theWorkApprovedIntoTheSourceDoesNotComeBackAsABranchOfItsOwn() throws IOException {

        // An approval puts porelo/<task> into the checkout; the next refresh brought it back into
        // the gate, and the task saw it as porelo/porelo/<task>.
        final Path upstream = upstreamWithMain();
        final Path seed = root.resolve("seed");
        git(seed, "push", "--quiet", upstream.toString(), "HEAD:refs/heads/porelo/earlier");
        final GitGate gate = gate(GateMode.GATEKEEPING, upstream.toString());
        assertThat(gate.branches()).as("not from the first clone").containsOnlyKeys("main");

        git(seed, "push", "--quiet", upstream.toString(), "HEAD:refs/heads/porelo/approved");
        assertThat(gate.refresh()).isEmpty();

        assertThat(gate.branches()).as("not from a refresh").containsOnlyKeys("main");
    }

    @Test
    void aProjectsSchemeKeepsEveryTaskBranchItNamesFromTheMirror() throws IOException {

        // Under a forge's scheme another task's work lives at bugfix/porelo/<task>, not under
        // porelo/; fetched into the mirror, every task would see it.
        final Path upstream = upstreamWithMain();
        final Path seed = root.resolve("seed");
        final GitGate gate =
                gate(GateMode.GATEKEEPING, upstream.toString())
                        .taskBranches(
                                new org.fuin.porelo.core.project.BranchScheme(
                                        "{type}/porelo/{task}",
                                        "^(feature|bugfix)/porelo/[a-z0-9-]+$"));
        git(seed, "push", "--quiet", upstream.toString(), "HEAD:refs/heads/bugfix/porelo/other");
        git(seed, "push", "--quiet", upstream.toString(), "HEAD:refs/heads/feature/login");

        assertThat(gate.refresh()).isEmpty();

        assertThat(gate.branches())
                .as("a person's branch stays; another task's goes")
                .containsOnlyKeys("main", "feature/login");
    }

    @Test
    void aBranchTheUpstreamHoldsOrAPatternMatchingItsDefaultIsTaken() throws IOException {

        // An online gate passes work on with force: onto a branch that exists, it would replace
        // what a person or another task put there.
        final Path upstream = upstreamWithMain();
        final Path seed = root.resolve("seed");
        git(seed, "push", "--quiet", upstream.toString(), "HEAD:refs/heads/bugfix/porelo/other");
        final GitGate gate =
                gate(GateMode.ONLINE, upstream.toString())
                        .taskBranches(
                                new org.fuin.porelo.core.project.BranchScheme(
                                        "{type}/porelo/{task}", "^(feature|bugfix)/porelo/.+$"));

        assertThat(gate.taken("bugfix/porelo/other")).contains("exists at the upstream");
        assertThat(gate.taken("bugfix/porelo/new")).isNull();

        final GitGate wide =
                gate(GateMode.ONLINE, upstream.toString())
                        .taskBranches(
                                new org.fuin.porelo.core.project.BranchScheme("{task}", ".+"));
        assertThat(wide.taken("new")).contains("default branch 'main'");
    }

    @Test
    void workThatNeverMetTheBranchIsComparedAsItStands() throws IOException {
        final GitGate gate = gate(GateMode.GATEKEEPING, upstreamWithMain().toString());
        git(root, "init", "--quiet", "--initial-branch=other", work.toString());
        makeCommit("agent.txt", "a history of its own");
        git(work, "push", "--quiet", mirror.toString(), "HEAD:" + GitGate.INCOMING + "apart");

        assertThat(gate.review("apart", "main"))
                .contains("a history of its own")
                .contains("project.yml");
        assertThat(gate.rankedReview("apart", "main").files())
                .extracting(ReviewRanking.File::path)
                .contains("agent.txt");
    }

    @Test
    void theFirstReviewOfANewProjectWorks() throws IOException {

        // An empty mirror has no branch to compare against. Every project's first review hits this,
        // so it must not be a git error about an ambiguous argument.
        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        final TaskToken token = TaskToken.mint();

        try (GitHttpServer server = serve(token)) {
            git(root, "init", "--initial-branch=main", work.toString());
            git(work, "config", "http.extraHeader", "Authorization: " + token.basicAuthorization());
            makeCommit("agent.txt", "written by the agent");
            git(work, "push", url(server), "HEAD:" + GitGate.INCOMING + "task-1");
        }

        assertThat(gate.resolves("main")).as("the mirror has no main branch").isFalse();
        assertThat(gate.review("task-1", "main")).contains("written by the agent");
        assertThat(gate.log("task-1", "main")).contains("add agent.txt");
    }

    @Test
    void aPushWithoutTheTokenIsRefused() throws IOException {

        gate(GateMode.GATEKEEPING, null);

        try (GitHttpServer server = serve(TaskToken.mint())) {
            git(root, "init", work.toString());
            makeCommit("agent.txt", "x");

            // git asking for a username is the visible form of the 401: it received the challenge
            // and had no credentials to answer it with.
            assertThatThrownBy(
                            () -> git(work, "push", url(server), "HEAD:" + GitGate.INCOMING + "t"))
                    .hasMessageContaining("could not read Username");
        }
    }

    @Test
    void aPushWithTheWrongTokenIsRefused() throws IOException {

        gate(GateMode.GATEKEEPING, null);

        try (GitHttpServer server = serve(TaskToken.mint())) {
            git(root, "init", work.toString());
            git(
                    work,
                    "config",
                    "http.extraHeader",
                    "Authorization: " + TaskToken.mint().basicAuthorization());
            makeCommit("agent.txt", "x");

            assertThatThrownBy(
                            () -> git(work, "push", url(server), "HEAD:" + GitGate.INCOMING + "t"))
                    .hasMessageContaining("could not read Username");
        }
    }

    @Test
    void approvingForwardsToTheUpstreamAndClearsThePending() throws IOException {

        final Path upstream = root.resolve("upstream.git");
        git(root, "init", "--bare", "--initial-branch=main", upstream.toString());

        final GitGate gate = gate(GateMode.GATEKEEPING, upstream.toString());
        final TaskToken token = TaskToken.mint();

        try (GitHttpServer server = serve(token)) {
            git(root, "init", "--initial-branch=main", work.toString());
            git(work, "config", "http.extraHeader", "Authorization: " + token.basicAuthorization());
            makeCommit("agent.txt", "written by the agent");
            git(work, "push", url(server), "HEAD:" + GitGate.INCOMING + "task-1");
        }

        // Nothing has reached the upstream yet.
        assertThat(
                        runner.runOrFail(
                                        Command.of(
                                                "git",
                                                "--git-dir",
                                                upstream.toString(),
                                                "for-each-ref"))
                                .standardOutput())
                .isEmpty();

        gate.approve("task-1", "main", gate.pendingWork("task-1").commit());

        assertThat(
                        runner.runOrFail(
                                        Command.of(
                                                "git",
                                                "--git-dir",
                                                upstream.toString(),
                                                "log",
                                                "--oneline",
                                                "main"))
                                .standardOutput())
                .contains("add agent.txt");
        assertThat(gate.pending()).isEmpty();
    }

    /**
     * A runner whose git reads this test's own global configuration, so a signing key set up here -
     * and nothing of the machine's - is what signs.
     */
    private CommandRunner withGitConfig(Path config) {
        return command ->
                runner.run(
                        command.withEnvironment(
                                Map.of(
                                        "GIT_CONFIG_GLOBAL",
                                        config.toString(),
                                        "GIT_CONFIG_NOSYSTEM",
                                        "1",
                                        "GIT_TERMINAL_PROMPT",
                                        "0")));
    }

    @Test
    void refreshingTakesTheUpstreamsRepairedDefaultBranch() throws IOException {
        // Fixing the upstream must repair a mirror that otherwise keeps choosing the wrong image.
        final Path upstream = upstreamWithMain();
        git(upstream, "symbolic-ref", "HEAD", "refs/heads/master");
        final GitGate gate =
                new GitGate(
                        withGitConfig(Path.of("/dev/null")),
                        mirror,
                        GateMode.GATEKEEPING,
                        upstream.toString());
        gate.initialize();
        git(upstream, "symbolic-ref", "HEAD", "refs/heads/main");

        assertThat(gate.refresh()).as("fetching the repaired upstream succeeds").isEmpty();
        assertThat(git(mirror, "symbolic-ref", "HEAD").standardOutput().strip())
                .as("the mirror takes the upstream's repaired default branch")
                .isEqualTo("refs/heads/main");
    }

    @Test
    void refreshingKeepsHeadWhenTheUpstreamsDefaultWasNotFetched() throws IOException {
        // A default moving after fetch must not make a usable mirror point to an absent branch.
        final Path upstream = upstreamWithMain();
        final CommandRunner isolated = withGitConfig(Path.of("/dev/null"));
        final CommandRunner changingUpstream =
                command -> {
                    final CommandResult result = isolated.run(command);
                    if (command.arguments().contains("fetch")) {
                        git(upstream, "branch", "later", "main");
                        git(upstream, "symbolic-ref", "HEAD", "refs/heads/later");
                    }
                    return result;
                };
        final GitGate gate =
                new GitGate(changingUpstream, mirror, GateMode.GATEKEEPING, upstream.toString());
        gate.initialize();

        assertThat(gate.refresh())
                .as("an absent upstream default does not fail the fetch")
                .isEmpty();
        assertThat(git(mirror, "symbolic-ref", "HEAD").standardOutput().strip())
                .as("the mirror keeps its usable default when the new branch is absent")
                .isEqualTo("refs/heads/main");
    }

    private Path upstreamWithMain() throws IOException {
        final Path upstream = root.resolve("upstream.git");
        git(root, "init", "--bare", "--initial-branch=main", upstream.toString());
        final Path seed = root.resolve("seed");
        git(root, "init", "--initial-branch=main", seed.toString());
        Files.writeString(seed.resolve("project.yml"), "project: {}\n");
        git(seed, "add", "project.yml");
        git(seed, "commit", "-m", "the project");
        git(seed, "push", upstream.toString(), "HEAD:refs/heads/main");
        return upstream;
    }

    private void pendingEnrolment(GitGate gate) throws IOException {
        git(root, "clone", "--quiet", mirror.toString(), work.toString());
        git(work, "fetch", "--quiet", root.resolve("upstream.git").toString(), "main");
        git(work, "checkout", "--quiet", "-B", "enrol", "FETCH_HEAD");
        makeCommit("allowed_signers", "porelo@second ssh-ed25519 AAAA\n");
        git(
                work,
                "push",
                "--quiet",
                mirror.toString(),
                "HEAD:" + GitGate.INCOMING + "enroll-second");
        assertThat(gate.pending()).containsExactly("enroll-second");
    }

    @Test
    void aGateRefusingToForwardPassesNothingOnAndApprovesNothing() throws IOException {
        // A host that does not carry the repository has no copy of it on its forge for the work.
        final Path upstream = upstreamWithMain();
        final String main = git(upstream, "rev-parse", "main").standardOutput().strip();
        final GitGate online = gate(GateMode.ONLINE, upstream.toString());
        online.refusingForward("not carried here");

        assertThat(online.passOn("porelo/task-1", main)).as("passed on refused").isNotNull();
        assertThat(git(upstream, "branch", "--list", "porelo/task-1").standardOutput())
                .as("nothing reached the upstream")
                .isBlank();

        // With a key to sign with, so only the refusal stops a signed approval.
        final Path key = root.resolve("signing");
        runner.runOrFail(
                Command.of(
                        "ssh-keygen",
                        "-q",
                        "-t",
                        "ed25519",
                        "-N",
                        "",
                        "-C",
                        "person",
                        "-f",
                        key.toString()));
        final Path config =
                Files.writeString(
                        root.resolve("gitconfig"),
                        "[user]\n\tname = Person\n"
                                + "\temail = person@example.org\n\tsigningkey = "
                                + key
                                + ".pub\n[gpg]\n\tformat = ssh\n");
        final GitGate gatekeeping =
                new GitGate(
                        withGitConfig(config), mirror, GateMode.GATEKEEPING, upstream.toString());
        gatekeeping.refusingForward("not carried here");
        pendingEnrolment(gatekeeping);

        final String reviewed = gatekeeping.pendingWork("enroll-second").commit();
        assertThatThrownBy(() -> gatekeeping.approve("enroll-second", "main", reviewed))
                .as("approval refused")
                .isInstanceOf(GateException.class);
        assertThatThrownBy(
                        () ->
                                gatekeeping.approveSigned(
                                        "enroll-second",
                                        "porelo/signed",
                                        root.resolve("merge"),
                                        reviewed))
                .as("signed approval refused")
                .isInstanceOf(GateException.class);
        assertThat(git(upstream, "rev-parse", "main").standardOutput().strip())
                .as("the upstream's main is where it was")
                .isEqualTo(main);
        assertThat(git(upstream, "branch", "--list", "porelo/signed").standardOutput())
                .as("no signed merge reached the upstream")
                .isBlank();
        assertThat(gatekeeping.pending()).as("the work still waits").contains("enroll-second");
    }

    @Test
    void approvingSignedMergesTheWorkAsACommitSignedByThePersonsOwnKey() throws IOException {

        // What a machine's enrolment needs: every machine accepts a configuration only signed, and
        // the key is a person's. Git signs with the key the person's own git names; the gate never
        // holds it.
        final Path upstream = upstreamWithMain();
        final Path key = root.resolve("signing");
        runner.runOrFail(
                Command.of(
                        "ssh-keygen",
                        "-q",
                        "-t",
                        "ed25519",
                        "-N",
                        "",
                        "-C",
                        "person",
                        "-f",
                        key.toString()));
        final Path config =
                Files.writeString(
                        root.resolve("gitconfig"),
                        "[user]\n\tname = Person\n"
                                + "\temail = person@example.org\n\tsigningkey = "
                                + key
                                + ".pub\n[gpg]\n\tformat = ssh\n");
        final GitGate gate =
                new GitGate(
                        withGitConfig(config), mirror, GateMode.GATEKEEPING, upstream.toString());
        gate.initialize();
        pendingEnrolment(gate);

        gate.approveSigned(
                "enroll-second",
                "main",
                root.resolve("merge"),
                gate.pendingWork("enroll-second").commit());

        final String log =
                runner.runOrFail(
                                Command.of(
                                        "git",
                                        "--git-dir",
                                        upstream.toString(),
                                        "log",
                                        "-1",
                                        "--format=%s %P",
                                        "main"))
                        .standardOutput();
        assertThat(log)
                .startsWith("Merge enroll-second, reviewed and signed")
                .as("a merge: two parents")
                .matches("(?s).* \\S+ \\S+\\s*");
        assertThat(
                        runner.runOrFail(
                                        Command.of(
                                                "git",
                                                "--git-dir",
                                                upstream.toString(),
                                                "cat-file",
                                                "-p",
                                                "main"))
                                .standardOutput())
                .contains("-----BEGIN SSH SIGNATURE-----");
        assertThat(gate.pending()).isEmpty();
    }

    @Test
    void approvingSignedWithNoSigningKeyPushesNothing() throws IOException {
        final Path upstream = upstreamWithMain();
        final Path config =
                Files.writeString(
                        root.resolve("gitconfig"),
                        "[user]\n\tname = Person\n\temail = person@example.org\n");
        final GitGate gate =
                new GitGate(
                        withGitConfig(config), mirror, GateMode.GATEKEEPING, upstream.toString());
        gate.initialize();
        pendingEnrolment(gate);
        final String before =
                runner.runOrFail(
                                Command.of(
                                        "git",
                                        "--git-dir",
                                        upstream.toString(),
                                        "rev-parse",
                                        "main"))
                        .standardOutput();

        final String reviewed = gate.pendingWork("enroll-second").commit();
        assertThatThrownBy(
                        () ->
                                gate.approveSigned(
                                        "enroll-second", "main", root.resolve("merge"), reviewed))
                .isInstanceOf(GateException.class)
                .hasMessageContaining("user.signingkey");
        assertThat(
                        runner.runOrFail(
                                        Command.of(
                                                "git",
                                                "--git-dir",
                                                upstream.toString(),
                                                "rev-parse",
                                                "main"))
                                .standardOutput())
                .as("nothing reached the upstream")
                .isEqualTo(before);
        assertThat(gate.pending())
                .as("still waiting for a person")
                .containsExactly("enroll-second");
    }

    @Test
    void workMergedElsewhereIsBundledOutAndClearedOnlyOnceTheUpstreamHasIt() throws IOException {

        // The interface's way: the reviewed work leaves as a bundle, a person merges and signs it
        // on their own computer and pushes it, and the gate clears it once - and only once - the
        // upstream's branch holds it.
        final Path upstream = upstreamWithMain();
        final GitGate gate = gate(GateMode.GATEKEEPING, upstream.toString());
        pendingEnrolment(gate);

        final Path bundle = root.resolve("pending.bundle");
        assertThat(gate.bundle("enroll-second", bundle))
                .isPositive()
                .isLessThan(GitGate.BUNDLE_LIMIT);
        final Path person = root.resolve("person");
        git(root, "clone", "--quiet", upstream.toString(), person.toString());
        git(person, "fetch", "--quiet", bundle.toString(), GitGate.INCOMING + "enroll-second");

        final GitGate.Landing before = gate.landed("enroll-second", "main");
        assertThat(before.landed()).isFalse();
        assertThat(before.detail()).contains("not on the upstream's main yet");
        assertThat(gate.pending()).containsExactly("enroll-second");

        git(
                person,
                "merge",
                "--quiet",
                "--no-ff",
                "-m",
                "merged on the person's computer",
                "FETCH_HEAD");
        git(person, "push", "--quiet", "origin", "HEAD:main");

        final GitGate.Landing after = gate.landed("enroll-second", "main");
        assertThat(after.landed()).isTrue();
        assertThat(after.detail()).isEmpty();
        assertThat(gate.pending()).as("cleared, never rejected").isEmpty();
    }

    @Test
    void aBundleForANewBranchLeavesOutWhatTheMirrorsBranchesHold() throws IOException {

        // The target branch does not exist in the mirror yet, as for a push to a new task branch:
        // the bundle must still require the mirror's main instead of carrying its history.
        final Path upstream = upstreamWithMain();
        final GitGate gate = gate(GateMode.GATEKEEPING, upstream.toString());
        pendingEnrolment(gate);
        final String main = git(mirror, "rev-parse", "refs/heads/main").standardOutput().strip();

        final Path bundle = root.resolve("new-branch.bundle");
        gate.bundle("enroll-second", bundle);

        final String header =
                new String(
                        Files.readAllBytes(bundle), java.nio.charset.StandardCharsets.ISO_8859_1);
        assertThat(header)
                .as("the mirror's main is a prerequisite, not part of the bundle")
                .contains("\n-" + main);
    }

    @Test
    void aBundleForABranchAtACommitTheMirrorHoldsCarriesThatCommitAlone() throws IOException {

        // A new task branch at main's own commit: git refuses an empty bundle, and the person
        // still fetches the pending ref, so the bundle holds the tip and none of its history.
        final Path upstream = upstreamWithMain();
        final GitGate gate = gate(GateMode.GATEKEEPING, upstream.toString());
        pendingEnrolment(gate);
        final String enrolment =
                git(mirror, "rev-parse", GitGate.INCOMING + "enroll-second")
                        .standardOutput()
                        .strip();
        git(mirror, "update-ref", "refs/heads/main", enrolment);
        final String parent = git(mirror, "rev-parse", enrolment + "^").standardOutput().strip();

        final Path bundle = root.resolve("held.bundle");
        gate.bundle("enroll-second", bundle);

        final String header =
                new String(
                        Files.readAllBytes(bundle), java.nio.charset.StandardCharsets.ISO_8859_1);
        assertThat(header).as("the parent is only a prerequisite").contains("\n-" + parent);
        final Path person = root.resolve("person-held");
        git(root, "clone", "--quiet", upstream.toString(), person.toString());
        git(person, "fetch", "--quiet", bundle.toString(), GitGate.INCOMING + "enroll-second");
        assertThat(git(person, "rev-parse", "FETCH_HEAD").standardOutput().strip())
                .as("the pending ref is fetched from the bundle")
                .isEqualTo(enrolment);
    }

    @Test
    void aPendingRootCommitHeldByABranchBundlesAndFetches() throws IOException {

        // A root commit has no parent to exclude and a branch already holds it: the bundle still
        // exists and the person still fetches the pending ref from it.
        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        git(root, "init", "--quiet", "--initial-branch=main", work.toString());
        makeCommit("first.txt", "first\n");
        final String first = git(work, "rev-parse", "HEAD").standardOutput().strip();
        git(work, "push", "--quiet", mirror.toString(), "HEAD:" + GitGate.INCOMING + "rooted");
        git(work, "push", "--quiet", mirror.toString(), "HEAD:refs/heads/main");
        assertThat(gate.pending()).containsExactly("rooted");

        final Path bundle = root.resolve("rooted.bundle");
        assertThat(gate.bundle("rooted", bundle)).isPositive();

        final Path person = root.resolve("person-rooted");
        git(root, "init", "--quiet", person.toString());
        git(person, "fetch", "--quiet", bundle.toString(), GitGate.INCOMING + "rooted");
        assertThat(git(person, "rev-parse", "FETCH_HEAD").standardOutput().strip())
                .as("the pending ref is fetched from the bundle")
                .isEqualTo(first);
    }

    @Test
    void aBundleOnlyRequiresThePendingCommitsParentWhateverOtherBranchesHold() throws IOException {

        // main holds the pending commit's parent; b holds other commits. Only the parent is a
        // prerequisite, and a clone that has main takes the bundle.
        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        git(root, "init", "--quiet", "--initial-branch=main", work.toString());
        makeCommit("base.txt", "base\n");
        git(work, "checkout", "--quiet", "-b", "b");
        makeCommit("other-1.txt", "one\n");
        makeCommit("other-2.txt", "two\n");
        git(work, "checkout", "--quiet", "main");
        makeCommit("main.txt", "main\n");
        final String parent = git(work, "rev-parse", "HEAD").standardOutput().strip();
        git(work, "push", "--quiet", mirror.toString(), "main:refs/heads/main");
        git(work, "push", "--quiet", mirror.toString(), "b:refs/heads/b");
        makeCommit("pending.txt", "pending\n");
        final String pending = git(work, "rev-parse", "HEAD").standardOutput().strip();
        git(work, "push", "--quiet", mirror.toString(), "HEAD:" + GitGate.INCOMING + "grown");
        assertThat(gate.pending()).containsExactly("grown");

        final Path bundle = root.resolve("grown.bundle");
        gate.bundle("grown", bundle);

        final List<String> prerequisites =
                new String(Files.readAllBytes(bundle), java.nio.charset.StandardCharsets.ISO_8859_1)
                        .lines()
                        .takeWhile(line -> !line.isEmpty())
                        .filter(line -> line.startsWith("-"))
                        .map(line -> line.substring(1, 41))
                        .toList();
        assertThat(prerequisites)
                .as("only the parent on main, nothing of b")
                .containsExactly(parent);
        final Path person = root.resolve("person-grown");
        git(root, "init", "--quiet", person.toString());
        git(person, "fetch", "--quiet", mirror.toString(), "refs/heads/main:refs/heads/main");
        git(person, "fetch", "--quiet", bundle.toString(), GitGate.INCOMING + "grown");
        assertThat(git(person, "rev-parse", "FETCH_HEAD").standardOutput().strip())
                .as("the pending ref is fetched from the bundle")
                .isEqualTo(pending);
    }

    @Test
    void aNameThatIsNoPendingRefIsRefusedBeforeGitSeesIt() throws IOException {

        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        git(root, "init", "--quiet", "--initial-branch=main", work.toString());
        makeCommit("one.txt", "one\n");
        git(work, "push", "--quiet", mirror.toString(), "HEAD:" + GitGate.INCOMING + "real");

        for (final String name :
                List.of(
                        "real^",
                        "real~1",
                        "real..real",
                        "real@{0}",
                        "real x",
                        "real.lock",
                        "real/",
                        "real^@")) {
            assertThatThrownBy(() -> gate.bundle(name, root.resolve("never.bundle")))
                    .as(name)
                    .isInstanceOf(GateException.class)
                    .hasMessageContaining("no pending push named");
        }
        assertThat(root.resolve("never.bundle")).doesNotExist();
    }

    @Test
    void aFetchWithEnoughHistoryToBeCompressedIsServed() throws IOException {

        // Measured on 2026-09-30 after a finding about compressed bodies elsewhere: git compresses
        // a fetch's negotiation (Content-Encoding: gzip) once it is larger than a kilobyte - a
        // clone with a few dozen commits of its own. The gate must serve that fetch, not hand git a
        // body it cannot read.
        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        final TaskToken token = TaskToken.mint();
        try (GitHttpServer server = serve(token)) {
            git(root, "init", "--initial-branch=main", work.toString());
            git(work, "config", "http.extraHeader", "Authorization: " + token.basicAuthorization());
            for (int i = 0; i < 60; i++) {
                makeCommit("file-" + i + ".txt", "content " + i);
            }
            git(work, "push", "--quiet", url(server), "HEAD:" + GitGate.INCOMING + "task-1");
            final Path clone = root.resolve("clone");
            git(
                    root,
                    "-c",
                    "http.extraHeader=Authorization: " + token.basicAuthorization(),
                    "clone",
                    "--quiet",
                    url(server),
                    clone.toString());
            git(
                    clone,
                    "config",
                    "http.extraHeader",
                    "Authorization: " + token.basicAuthorization());
            git(clone, "fetch", "--quiet", "origin", GitGate.INCOMING + "task-1");
            git(clone, "checkout", "--quiet", "-b", "local", "FETCH_HEAD");
            // Commits the gate has never seen: each is a 'have' the fetch reports until the gate
            // answers.
            for (int i = 0; i < 60; i++) {
                java.nio.file.Files.writeString(clone.resolve("local-" + i + ".txt"), "local " + i);
                git(clone, "add", "local-" + i + ".txt");
                git(clone, "commit", "--quiet", "-m", "local " + i);
            }
            makeCommit("one-more.txt", "one more");
            git(work, "push", "--quiet", url(server), "HEAD:" + GitGate.INCOMING + "task-1");

            // Sixty haves: well over the kilobyte at which git compresses the negotiation.
            final CommandResult fetched =
                    runner.runOrFail(
                            new Command(
                                    List.of("git", "fetch", "origin", GitGate.INCOMING + "task-1"),
                                    clone,
                                    Map.of(
                                            "GIT_TRACE_CURL",
                                            "1",
                                            "GIT_TRACE_CURL_NO_DATA",
                                            "1",
                                            "GIT_TERMINAL_PROMPT",
                                            "0"),
                                    null));
            assertThat(fetched.exitCode()).isZero();
            assertThat(fetched.standardError())
                    .as("git really compressed it, or this proves nothing")
                    .containsIgnoringCase("Content-Encoding: gzip");
        }
        assertThat(gate.pending()).containsExactly("task-1");
    }

    @Test
    void anOfflineProjectCannotForwardAtAll() throws IOException {

        final Path upstream = root.resolve("upstream.git");
        git(root, "init", "--bare", upstream.toString());

        final GitGate gate = gate(GateMode.OFFLINE, upstream.toString());

        assertThatThrownBy(() -> gate.approve("task-1", "main", "a".repeat(40)))
                .isInstanceOf(GateException.class)
                .hasMessageContaining("nothing is forwarded upstream");
        assertThat(gate.forwardRefusal())
                .as("what a review says in place of an approval command")
                .contains("nothing is forwarded upstream");
    }

    @Test
    void approvingSomethingThatWasNotPushedIsRefused() {

        final Path upstream = root.resolve("upstream.git");
        git(root, "init", "--bare", upstream.toString());
        final GitGate gate = gate(GateMode.GATEKEEPING, upstream.toString());

        // Otherwise a typo would push whatever ref happened to match.
        assertThatThrownBy(() -> gate.approve("never-pushed", "main", "a".repeat(40)))
                .isInstanceOf(GateException.class)
                .hasMessageContaining("no pending push");
    }

    @Test
    void namingSomethingThatIsNotPendingSaysSoRatherThanFailingInGit() {

        final GitGate gate = gate(GateMode.GATEKEEPING, null);

        // A raw "ambiguous argument" from git tells the operator nothing about what they got wrong.
        assertThatThrownBy(() -> gate.review("typo", "main"))
                .isInstanceOf(GateException.class)
                .hasMessageContaining("no pending push named 'typo'")
                .hasMessageContaining("nothing is pending");
        assertThatThrownBy(() -> gate.log("typo", null))
                .isInstanceOf(GateException.class)
                .hasMessageContaining("no pending push");
    }

    @Test
    void rejectingRemovesThePendingPush() throws IOException {

        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        final TaskToken token = TaskToken.mint();

        try (GitHttpServer server = serve(token)) {
            git(root, "init", work.toString());
            git(work, "config", "http.extraHeader", "Authorization: " + token.basicAuthorization());
            makeCommit("agent.txt", "x");
            git(work, "push", url(server), "HEAD:" + GitGate.INCOMING + "task-1");
        }

        gate.reject("task-1");

        assertThat(gate.pending()).isEmpty();
    }

    @Test
    void aTasksRejectDeletesTheWaitingRefStandingAtItsCommitAndNoOtherRef() {
        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        final String judged = commitInMirror("the judged work");
        final String other = commitInMirror("another task's work");
        incoming("task-1", judged);
        incoming("task-1" + GitGate.RESCUED, judged);
        incoming("task-2", other);

        gate.rejectAt("task-1", judged);

        assertThat(incomingRefs())
                .as("the judged push gone, the rescue and the other task's push untouched")
                .doesNotContainKey("task-1")
                .containsEntry("task-1" + GitGate.RESCUED, judged)
                .containsEntry("task-2", other);
    }

    @Test
    void aTasksRejectLeavesARefThatMovedToAnotherCommitAndSaysSo() {
        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        final String judged = commitInMirror("the judged work");
        final String pushedSince = commitInMirror("pushed after the judging");
        incoming("task-1", pushedSince);

        assertThatThrownBy(() -> gate.rejectAt("task-1", judged))
                .as("a commit nobody judged is not discarded")
                .isInstanceOf(GateException.class);
        assertThat(incomingRefs())
                .as("the push still waits at the commit pushed since")
                .containsEntry("task-1", pushedSince);
    }

    @Test
    void aTasksRejectOfAPushThatIsGoneSaysSo() {
        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        final String judged = commitInMirror("the judged work");

        assertThatThrownBy(() -> gate.rejectAt("task-1", judged))
                .as("nothing waits under the name")
                .isInstanceOf(GateException.class);
    }

    @Test
    void aTasksRejectRefusesARescuedPushANameOutsideTheIncomingRefsAndAShortCommit() {
        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        final String judged = commitInMirror("the judged work");
        incoming("task-1", judged);
        incoming("task-1" + GitGate.RESCUED, judged);
        git(root, "--git-dir", mirror.toString(), "update-ref", "refs/heads/main", judged);

        assertThatThrownBy(() -> gate.rejectAt("task-1" + GitGate.RESCUED, judged))
                .as("rescued work is a person's to decide")
                .isInstanceOf(GateException.class)
                .hasMessageContaining("rescued");
        for (final String name : List.of("../../heads/main", "a/../../heads/main", "-d", "")) {
            assertThatThrownBy(() -> gate.rejectAt(name, judged))
                    .as("a name that could leave the incoming refs: '%s'", name)
                    .isInstanceOf(GateException.class);
        }
        assertThatThrownBy(() -> gate.rejectAt("task-1", judged.substring(0, 12)))
                .as("a commit id that is not full")
                .isInstanceOf(GateException.class);

        assertThat(incomingRefs())
                .as("nothing incoming deleted")
                .containsEntry("task-1", judged)
                .containsEntry("task-1" + GitGate.RESCUED, judged);
        assertThat(
                        git(root, "--git-dir", mirror.toString(), "rev-parse", "refs/heads/main")
                                .standardOutput()
                                .strip())
                .as("the branch outside the incoming refs untouched")
                .isEqualTo(judged);
    }

    /** Makes a commit of an empty tree in the mirror and returns its id. */
    private String commitInMirror(final String message) {
        final String tree = object("tree", "");
        return git(root, "--git-dir", mirror.toString(), "commit-tree", tree, "-m", message)
                .standardOutput()
                .strip();
    }

    /** The mirror's incoming refs, by name below the namespace, with the commit each points at. */
    private Map<String, String> incomingRefs() {
        final Map<String, String> refs = new java.util.TreeMap<>();
        for (final String line :
                git(
                                root,
                                "--git-dir",
                                mirror.toString(),
                                "for-each-ref",
                                "--format=%(refname) %(objectname)",
                                GitGate.INCOMING)
                        .standardOutput()
                        .lines()
                        .toList()) {
            final String[] fields = line.split(" ");
            refs.put(fields[0].substring(GitGate.INCOMING.length()), fields[1]);
        }
        return refs;
    }

    private void pushAs(String name) throws IOException {
        final TaskToken token = TaskToken.mint();
        try (GitHttpServer server = serve(token)) {
            git(root, "init", "--initial-branch=main", work.toString());
            git(work, "config", "http.extraHeader", "Authorization: " + token.basicAuthorization());
            makeCommit(name + ".txt", "written by the agent");
            git(work, "push", url(server), "HEAD:" + GitGate.INCOMING + name);
        }
    }

    @Test
    void showsHowLongEachPushHasBeenWaiting() throws IOException {

        // Review lag is the number that says whether the gate is working. A queue nobody reads
        // turns into bulk approval without reading, and the review was theatre.
        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        pushAs("task-1");

        final var pending = gate.pendingDetail();

        assertThat(pending).hasSize(1);
        assertThat(pending.getFirst().name()).isEqualTo("task-1");
        assertThat(pending.getFirst().subject()).isEqualTo("add task-1.txt");
        assertThat(pending.getFirst().commit()).isNotBlank();
        assertThat(pending.getFirst().lag(java.time.Instant.now()).isNegative()).isFalse();
        assertThat(pending.getFirst().lagText(java.time.Instant.now())).endsWith("m");
    }

    @Test
    void ordersPendingPushesOldestFirst() throws IOException {

        // The oldest is the one most likely to have been forgotten.
        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        pushAs("task-1");
        pushAs("task-2");

        assertThat(gate.pendingDetail())
                .extracting(PendingPush::name)
                .containsExactly("task-1", "task-2");
    }

    @Test
    void backsUpAndRestoresTheMirror() throws IOException {

        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        pushAs("task-1");

        final Path bundle = root.resolve("backup/mirror.bundle");
        gate.backup(bundle);

        assertThat(bundle).exists();
        assertThat(gate.verifyBackup(bundle)).isTrue();

        final Path elsewhere = root.resolve("restored.git");
        final GitGate restored = new GitGate(runner, elsewhere, GateMode.GATEKEEPING, null);
        restored.restore(bundle);

        // The pending push has to survive: it is exactly the work an operator restoring a backup is
        // least able to reconstruct.
        assertThat(restored.pending()).containsExactly("task-1");
    }

    @Test
    void aRestoredBundleKeepsMainAsItsDefaultBranch() throws IOException {
        git(root, "init", "--initial-branch=main", work.toString());
        makeCommit("porelo.yml", "image: ubuntu:24.04\n");
        final Path bundle = root.resolve("carried.bundle");
        git(work, "bundle", "create", bundle.toString(), "HEAD", "main");
        final GitGate gate = new GitGate(runner, mirror, GateMode.OFFLINE, null);

        gate.restore(bundle);

        assertThat(
                        git(root, "--git-dir", mirror.toString(), "symbolic-ref", "HEAD")
                                .standardOutput()
                                .strip())
                .as(
                        "a carried project or restored backup must have a default branch to start tasks")
                .isEqualTo("refs/heads/main");
    }

    @Test
    void aRestoredBundleKeepsTheTaskBranchesOfTheProjectsSchemeFromTheTasks() throws IOException {

        // An offline project's mirror is never refreshed: what a restore leaves is what every task
        // fetches.
        git(root, "init", "--initial-branch=main", work.toString());
        makeCommit("porelo.yml", "image: ubuntu:24.04\n");
        git(work, "branch", "bugfix/porelo/other");
        final Path bundle = root.resolve("carried.bundle");
        git(work, "bundle", "create", bundle.toString(), "--all");
        final GitGate gate =
                new GitGate(runner, mirror, GateMode.OFFLINE, null)
                        .taskBranches(
                                new org.fuin.porelo.core.project.BranchScheme(
                                        "bugfix/porelo/{task}", "^bugfix/porelo/.+$"));

        gate.restore(bundle);

        assertThat(gate.branches()).containsOnlyKeys("main");
    }

    @Test
    void aSeedWhoseHeadIsATaskBranchLeavesTheMirrorOnOneItHolds() throws IOException {
        final Path upstream = upstreamWithMain();
        final Path seed = root.resolve("seed");
        git(seed, "push", "--quiet", upstream.toString(), "HEAD:refs/heads/bugfix/porelo/other");
        git(
                root,
                "--git-dir",
                upstream.toString(),
                "symbolic-ref",
                "HEAD",
                "refs/heads/bugfix/porelo/other");
        final GitGate gate =
                new GitGate(runner, mirror, GateMode.GATEKEEPING, upstream.toString())
                        .taskBranches(
                                new org.fuin.porelo.core.project.BranchScheme(
                                        "bugfix/porelo/{task}", "^bugfix/porelo/.+$"));

        gate.initialize();

        assertThat(gate.branches()).containsOnlyKeys("main");
        assertThat(
                        git(root, "--git-dir", mirror.toString(), "symbolic-ref", "HEAD")
                                .standardOutput()
                                .strip())
                .as("not a task branch that is gone")
                .isEqualTo("refs/heads/main");
    }

    @Test
    void underAProjectsSchemeABranchGoneFromTheUpstreamGoesFromTheMirror() throws IOException {
        final Path upstream = upstreamWithMain();
        final Path seed = root.resolve("seed");
        final GitGate gate =
                gate(GateMode.GATEKEEPING, upstream.toString())
                        .taskBranches(
                                new org.fuin.porelo.core.project.BranchScheme(
                                        "bugfix/porelo/{task}", "^bugfix/porelo/.+$"));
        git(seed, "push", "--quiet", upstream.toString(), "HEAD:refs/heads/feature/x");
        assertThat(gate.refresh()).isEmpty();
        assertThat(gate.branches()).containsOnlyKeys("main", "feature/x");

        git(seed, "push", "--quiet", upstream.toString(), ":refs/heads/feature/x");
        assertThat(gate.refresh()).isEmpty();

        assertThat(gate.branches()).containsOnlyKeys("main");
    }

    @Test
    void aRestoredBundleUsesTheBranchAtItsHeadCommit() throws IOException {
        git(root, "init", "--initial-branch=main", work.toString());
        makeCommit("base.txt", "base\n");
        git(work, "checkout", "-b", "develop");
        makeCommit("porelo.yml", "image: ubuntu:24.04\n");
        final Path bundle = root.resolve("carried.bundle");
        git(work, "bundle", "create", bundle.toString(), "HEAD", "develop", "main");
        final GitGate gate = new GitGate(runner, mirror, GateMode.OFFLINE, null);

        gate.restore(bundle);

        assertThat(
                        git(root, "--git-dir", mirror.toString(), "symbolic-ref", "HEAD")
                                .standardOutput()
                                .strip())
                .as(
                        "tasks must start from the bundle's default branch and read its project configuration")
                .isEqualTo("refs/heads/develop");
    }

    @Test
    void aRestoredBundleWithoutHeadUsesItsOnlyBranch() throws IOException {
        git(root, "init", "--initial-branch=main", work.toString());
        makeCommit("porelo.yml", "image: ubuntu:24.04\n");
        final Path bundle = root.resolve("carried.bundle");
        git(work, "bundle", "create", bundle.toString(), "main");
        final GitGate gate = new GitGate(runner, mirror, GateMode.OFFLINE, null);

        gate.restore(bundle);

        assertThat(
                        git(root, "--git-dir", mirror.toString(), "symbolic-ref", "HEAD")
                                .standardOutput()
                                .strip())
                .as(
                        "a single-branch bundle must remain usable even when it does not advertise HEAD")
                .isEqualTo("refs/heads/main");
    }

    @Test
    void refusesToRestoreOverAnExistingMirror() throws IOException {

        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        pushAs("task-1");
        final Path bundle = root.resolve("mirror.bundle");
        gate.backup(bundle);

        // Restoring in place would silently discard whatever has been pushed since the backup.
        assertThatThrownBy(() -> gate.restore(bundle))
                .isInstanceOf(GateException.class)
                .hasMessageContaining("Move it aside first");
    }

    @Test
    void refusesToRestoreSomethingThatIsNotABundle() throws IOException {

        final Path notABundle = root.resolve("junk.bundle");
        Files.writeString(notABundle, "definitely not a git bundle");

        final Path fresh = root.resolve("fresh.git");
        final GitGate gate = new GitGate(runner, fresh, GateMode.GATEKEEPING, null);

        assertThatThrownBy(() -> gate.restore(notABundle))
                .isInstanceOf(GateException.class)
                .hasMessageContaining("not a usable git bundle");

        // The half-made repository must not survive, or the next restore reports that a mirror
        // already exists when what exists is the wreckage of this attempt.
        assertThat(fresh.resolve("objects")).doesNotExist();
    }

    @Test
    void aRestoreWhoseFetchFailsLeavesNoMirrorBehind() throws IOException {
        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        pushAs("task-1");
        final Path bundle = root.resolve("mirror.bundle");
        gate.backup(bundle);
        final Path gates = Files.createDirectories(root.resolve("gates"));
        final var fetched = new java.util.concurrent.atomic.AtomicBoolean();
        final CommandRunner fetchFails =
                command -> {
                    if (!command.arguments().contains("fetch")) return runner.run(command);
                    fetched.set(true);
                    return runner.run(Command.of("false"));
                };
        final GitGate restored =
                new GitGate(fetchFails, gates.resolve("restored.git"), GateMode.GATEKEEPING, null);

        assertThatThrownBy(() -> restored.restore(bundle))
                .as("the bundle's refs never arrive")
                .isInstanceOf(GateException.class);
        assertThat(fetched).as("the failure came from the fetch").isTrue();
        // A mirror there reads as the project's, and every later start serves from it: one that
        // holds nothing would be served as if it held the backup.
        assertThat(entries(gates)).as("what the failed restore left").isEmpty();
    }

    @Test
    void aRestoreOntoAnEmptyDirectoryPutsTheMirrorThere() throws IOException {
        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        pushAs("task-1");
        final Path bundle = root.resolve("mirror.bundle");
        gate.backup(bundle);
        final Path gates = Files.createDirectories(root.resolve("gates"));
        final Path empty = Files.createDirectories(gates.resolve("restored.git"));
        final GitGate restored = new GitGate(runner, empty, GateMode.GATEKEEPING, null);

        restored.restore(bundle);

        assertThat(restored.pending()).containsExactly("task-1");
        assertThat(entries(gates)).as("only the mirror").containsExactly("restored.git");
    }

    @Test
    void verifyingWithoutARepositoryIsRefusedRatherThanAnsweredWrongly() throws IOException {

        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        pushAs("task-1");
        final Path bundle = root.resolve("mirror.bundle");
        gate.backup(bundle);

        // git needs a repository to check a bundle's prerequisites against, so answering this from
        // nowhere would be a guess. Whether the surrounding directory happens to be a git
        // repository must not change the result.
        final GitGate nowhere =
                new GitGate(runner, root.resolve("absent.git"), GateMode.GATEKEEPING, null);

        assertThatThrownBy(() -> nowhere.verifyBackup(bundle))
                .isInstanceOf(GateException.class)
                .hasMessageContaining("without a repository");
    }

    @Test
    void saysSoRatherThanFailingWhenThereIsNothingToBackUp() {

        final GitGate gate = gate(GateMode.GATEKEEPING, null);

        assertThatThrownBy(() -> gate.backup(root.resolve("empty.bundle")))
                .isInstanceOf(GateException.class)
                .hasMessageContaining("nothing to back up");
    }

    private String url(GitHttpServer server) {
        return "http://"
                + InetAddress.getLoopbackAddress().getHostAddress()
                + ":"
                + server.port()
                + "/mirror.git";
    }

    @Test
    void seedsFromOneRepositoryAndStillForwardsToAnother() {

        // Why seed and upstream are separate fields: a mirror seeded from a checkout on this
        // machine must never become the place an approved push is sent.
        final Path seed = root.resolve("seed");
        git(root, "init", "--initial-branch=main", seed.toString());
        runner.runOrFail(
                new Command(
                        List.of("git", "commit", "--allow-empty", "-m", "seeded"),
                        seed,
                        Map.of(
                                "GIT_AUTHOR_NAME",
                                "Test",
                                "GIT_AUTHOR_EMAIL",
                                "test@example.com",
                                "GIT_COMMITTER_NAME",
                                "Test",
                                "GIT_COMMITTER_EMAIL",
                                "test@example.com"),
                        null));

        final Path upstream = root.resolve("upstream.git");
        git(root, "init", "--bare", "--initial-branch=main", upstream.toString());

        final GitGate gate =
                new GitGate(
                        runner, mirror, GateMode.GATEKEEPING, upstream.toString(), seed.toString());
        gate.initialize();

        assertThat(gate.resolves("refs/heads/main")).isTrue();
        assertThat(
                        runner.runOrFail(
                                        Command.of(
                                                "git",
                                                "--git-dir",
                                                mirror.toString(),
                                                "log",
                                                "--oneline",
                                                "main"))
                                .standardOutput())
                .contains("seeded");
        // The seed is a working checkout, and nothing may be pushed into it.
        assertThat(gate.seededFrom()).isEqualTo(seed.toString());
    }

    @Test
    void reportsThatAnEmptyMirrorCameFromNowhere() {

        // The negative case: a mirror created empty has no origin, and inventing one would make the
        // report worse than absent.
        final GitGate gate = new GitGate(runner, mirror, GateMode.GATEKEEPING, null);
        gate.initialize();

        assertThat(gate.seededFrom()).isNull();
    }

    @Test
    void seedsFromTheUpstreamWhenNoSeparateSeedIsGiven() {

        // The four-argument constructor has to keep behaving as it always did.
        final Path upstream = root.resolve("upstream.git");
        git(root, "init", "--bare", "--initial-branch=main", upstream.toString());

        new GitGate(runner, mirror, GateMode.GATEKEEPING, upstream.toString()).initialize();

        assertThat(
                        runner.runOrFail(
                                        Command.of(
                                                "git",
                                                "--git-dir",
                                                mirror.toString(),
                                                "config",
                                                "--get",
                                                "remote.origin.url"))
                                .standardOutput()
                                .strip())
                .isEqualTo(upstream.toString());
    }

    @Test
    void bringsTheMirrorsBranchesUpToTheUpstreamBeforeATaskStartsFromThemAndKeepsWhatWaits()
            throws Exception {

        // Approved work goes to the upstream, never into the mirror: without this the next task
        // started from the old base, and its forward was refused as no fast-forward (found on a
        // real repository, 2026-10-01).
        final Path upstream = root.resolve("upstream.git");
        git(root, "init", "--bare", "--initial-branch=main", upstream.toString());
        git(root, "init", "--initial-branch=main", work.toString());
        makeCommit("first.txt", "first");
        git(work, "push", upstream.toString(), "HEAD:main");

        final GitGate gate = new GitGate(runner, mirror, GateMode.GATEKEEPING, upstream.toString());
        gate.initialize();
        git(work, "push", mirror.toString(), "HEAD:" + GitGate.INCOMING + "waiting");
        makeCommit("second.txt", "approved and forwarded elsewhere");
        git(work, "push", upstream.toString(), "HEAD:main");
        final String forwarded =
                runner.runOrFail(Command.of("git", "-C", work.toString(), "rev-parse", "HEAD"))
                        .standardOutput()
                        .strip();

        assertThat(gate.refresh()).isEmpty();

        assertThat(
                        runner.runOrFail(
                                        Command.of(
                                                "git",
                                                "--git-dir",
                                                mirror.toString(),
                                                "rev-parse",
                                                "refs/heads/main"))
                                .standardOutput()
                                .strip())
                .isEqualTo(forwarded);
        assertThat(gate.resolves(GitGate.INCOMING + "waiting"))
                .as("what waits for review is kept")
                .isTrue();
    }

    @Test
    void anOfflineMirrorIsNeverBroughtUpToAnything() throws Exception {
        final Path upstream = root.resolve("upstream.git");
        git(root, "init", "--bare", "--initial-branch=main", upstream.toString());
        git(root, "init", "--initial-branch=main", work.toString());
        makeCommit("first.txt", "first");
        git(work, "push", upstream.toString(), "HEAD:main");
        final GitGate gate = new GitGate(runner, mirror, GateMode.OFFLINE, upstream.toString());
        gate.initialize();
        final String before =
                runner.runOrFail(
                                Command.of(
                                        "git",
                                        "--git-dir",
                                        mirror.toString(),
                                        "rev-parse",
                                        "refs/heads/main"))
                        .standardOutput()
                        .strip();
        makeCommit("second.txt", "elsewhere");
        git(work, "push", upstream.toString(), "HEAD:main");

        assertThat(gate.refresh()).isEmpty();
        assertThat(
                        runner.runOrFail(
                                        Command.of(
                                                "git",
                                                "--git-dir",
                                                mirror.toString(),
                                                "rev-parse",
                                                "refs/heads/main"))
                                .standardOutput()
                                .strip())
                .isEqualTo(before);
    }

    @Test
    void seedsThroughTheLendingAsEveryOtherCallToTheUpstreamDoes() {

        // An ssh seed needs the machine's host-key policy and its known hosts, which only the
        // lending gives. The first clone went without, so a host this machine had vouched for
        // failed and the task had no gate.
        final Path upstream = root.resolve("upstream.git");
        git(root, "init", "--bare", "--initial-branch=main", upstream.toString());
        final java.util.List<String> asked = new java.util.ArrayList<>();
        final boolean[] closed = {false};
        final GitCredentials lending =
                url -> {
                    asked.add(url);
                    return new GitCredentials.Lease() {

                        @Override
                        public java.util.Map<String, String> environment() {
                            return java.util.Map.of(
                                    "GIT_CONFIG_COUNT",
                                    "1",
                                    "GIT_CONFIG_KEY_0",
                                    "porelo.lent",
                                    "GIT_CONFIG_VALUE_0",
                                    "yes");
                        }

                        @Override
                        public java.util.List<String> arguments() {
                            return java.util.List.of();
                        }

                        @Override
                        public void close() {
                            closed[0] = true;
                        }
                    };
                };

        new GitGate(runner, mirror, GateMode.GATEKEEPING, upstream.toString())
                .using(lending)
                .initialize();

        assertThat(asked).containsExactly(upstream.toString());
        assertThat(closed[0]).isTrue();
        assertThat(
                        runner.runOrFail(
                                        Command.of(
                                                "git",
                                                "--git-dir",
                                                mirror.toString(),
                                                "config",
                                                "--get",
                                                "remote.origin.url"))
                                .standardOutput()
                                .strip())
                .isEqualTo(upstream.toString());
    }

    /**
     * Puts work in the mirror the direct way. What these tests are about is the checkout, so the
     * push path - which has tests of its own above - is not part of them.
     */
    private void pushWork(String name, String file) throws Exception {
        git(root, "init", "--initial-branch=main", work.toString());
        makeCommit(file, "written by the agent");
        git(work, "push", mirror.toString(), "HEAD:" + GitGate.INCOMING + name);
    }

    @Test
    void checkoutMaterialisesTheWorkSomebodyCanOpen() throws Exception {

        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        pushWork("shell", "one.txt");

        final Path opened = root.resolve("opened");
        gate.checkout("shell", opened);

        assertThat(opened.resolve("one.txt")).exists();
        assertThat(opened.resolve(".git")).isDirectory();
    }

    @Test
    void aCheckoutHasNowhereToPushExceptBackToTheGate() throws Exception {

        // Not a restriction that can be forgotten - an address that is not there. The unsafe path
        // is "fetch it into your own checkout and push", and this copy simply has no upstream to
        // push to.
        //
        // The gate is built WITH an upstream on purpose. Written against a gate that had none, this
        // test passed while a mutation added the upstream as a remote - it was asserting against a
        // fixture that could not have failed.
        final Path upstream = root.resolve("upstream.git");
        git(root, "init", "--quiet", "--bare", "--initial-branch=main", upstream.toString());
        final GitGate gate = gate(GateMode.GATEKEEPING, upstream.toString());
        pushWork("shell", "one.txt");
        final Path opened = root.resolve("opened");
        gate.checkout("shell", opened);

        final String remotes = git(opened, "remote", "-v").standardOutput();
        assertThat(remotes).contains("porelo").contains(mirror.toString());
        assertThat(remotes.lines().map(line -> line.split("\\s+")[0]).distinct())
                .as("the mirror and nothing else")
                .containsExactly("porelo");
    }

    @Test
    void noHookRunsInACheckout() throws Exception {

        // An agent's work is about to be opened in an editor that runs git on it, and a hook is
        // code that runs without being read. Proved by putting one where git would find it and
        // showing it does not fire.
        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        pushWork("shell", "one.txt");
        final Path opened = root.resolve("opened");
        gate.checkout("shell", opened);

        final Path hooks =
                Path.of(git(opened, "config", "core.hooksPath").standardOutput().strip());
        assertThat(hooks).as("hooks come from a directory of our own").isDirectory();
        assertThat(hooks.toFile().list()).as("and it is empty").isEmpty();
    }

    @Test
    void aCheckoutIsDetachedSoNothingLooksLikeWorkToContinue() throws Exception {

        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        pushWork("shell", "one.txt");
        final Path opened = root.resolve("opened");
        gate.checkout("shell", opened);

        // Asked without runOrFail: a non-zero exit IS the assertion here, and the helper would turn
        // the thing being proved into a thrown error.
        assertThat(
                        runner.run(
                                        new Command(
                                                List.of("git", "symbolic-ref", "--quiet", "HEAD"),
                                                opened,
                                                Map.of(),
                                                null))
                                .successful())
                .as("HEAD names no branch")
                .isFalse();
    }

    @Test
    void refusesToWriteIntoSomethingThatIsAlreadyThere() throws Exception {

        // Mixing an agent's work into a directory somebody already has is the accident this whole
        // requirement is about, arriving through the command meant to prevent it.
        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        pushWork("shell", "one.txt");
        final Path occupied = root.resolve("occupied");
        java.nio.file.Files.createDirectories(occupied);

        assertThatThrownBy(() -> gate.checkout("shell", occupied))
                .isInstanceOf(GateException.class)
                .hasMessageContaining("already exists");
    }

    @Test
    void refusesARefNobodyPushed() throws Exception {

        final GitGate gate = gate(GateMode.GATEKEEPING, null);

        assertThatThrownBy(() -> gate.checkout("never-pushed", root.resolve("opened")))
                .isInstanceOf(GateException.class);
    }

    @Test
    void refusesToDiscardWorkTheUpstreamAlreadyHas() throws Exception {

        // The dangerous one of the three things a hand push breaks. approve pushes AND deletes the
        // ref; a hand push does the first only, so the ref stays - and somebody tidying up then
        // writes down "discarded" about code that is live.
        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        pushWork("shell", "one.txt");

        assertThatThrownBy(() -> gate.reject("shell", true, false))
                .isInstanceOf(GateException.class)
                .hasMessageContaining("already on the upstream")
                .hasMessageContaining("force");

        assertThat(gate.pending()).as("and it is still there").containsExactly("shell");
    }

    @Test
    void discardsItAnywayWhenSomebodySaysForce() throws Exception {

        // A person who means it can still do it - the same property the whole requirement rests on.
        // What must not happen is doing it without being told.
        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        pushWork("shell", "one.txt");

        gate.reject("shell", true, true);

        assertThat(gate.pending()).isEmpty();
    }

    @Test
    void discardsWorkNobodyPushedUpstreamWithoutBeingAskedTwice() throws Exception {

        // The ordinary case has to stay ordinary. A refusal that fired on everything would be
        // trained past within a day.
        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        pushWork("shell", "one.txt");

        gate.reject("shell", false, false);

        assertThat(gate.pending()).isEmpty();
    }

    @Test
    void whatIsApprovedIsTheCommitThatWasReviewedNeverOneThatCameAfter() throws Exception {

        // The task's gate stays up while a person reads: a push after the review reached the
        // upstream unseen, and one landing between the forward and the clean-up was deleted.
        final Path upstream = root.resolve("upstream.git");
        git(root, "init", "--bare", "--initial-branch=main", upstream.toString());
        final GitGate gate = gate(GateMode.GATEKEEPING, upstream.toString());
        pushWork("task-1", "reviewed.txt");
        final String reviewed =
                git(mirror, "rev-parse", GitGate.INCOMING + "task-1").standardOutput().strip();
        makeCommit("after.txt", "pushed after the review");
        git(work, "push", mirror.toString(), "HEAD:" + GitGate.INCOMING + "task-1");

        assertThatThrownBy(() -> gate.approve("task-1", "main", reviewed))
                .isInstanceOf(GateException.MovedSinceReview.class)
                .hasMessageContaining("moved");
        assertThatThrownBy(
                        () ->
                                gate.approveSigned(
                                        "task-1", "main", root.resolve("merge-moved"), reviewed))
                .as("signing cannot reuse a review of another commit")
                .isInstanceOf(GateException.MovedSinceReview.class);
        assertThat(
                        runner.runOrFail(
                                        Command.of(
                                                "git",
                                                "--git-dir",
                                                upstream.toString(),
                                                "for-each-ref"))
                                .standardOutput())
                .as("nothing went")
                .isEmpty();

        final String now =
                git(mirror, "rev-parse", GitGate.INCOMING + "task-1").standardOutput().strip();
        gate.approve("task-1", "main", now);

        assertThat(
                        runner.runOrFail(
                                        Command.of(
                                                "git",
                                                "--git-dir",
                                                upstream.toString(),
                                                "rev-parse",
                                                "main"))
                                .standardOutput()
                                .strip())
                .isEqualTo(now);
        assertThat(gate.pending()).isEmpty();
    }

    @Test
    void approvingOntoABranchThatHoldsEarlierWorkIsRefusedByNameAndNothingIsPushed()
            throws Exception {

        // A task's name came back after a restart: the upstream still holds porelo/task-1 from the
        // earlier task. The approve was git's "! [rejected] (non-fast-forward)" as Failed; now it
        // is named, with what the branch holds.
        final Path upstream = root.resolve("upstream.git");
        git(root, "init", "--bare", "--initial-branch=main", upstream.toString());
        final Path earlier = root.resolve("earlier");
        git(root, "init", "--initial-branch=main", earlier.toString());
        Files.writeString(earlier.resolve("earlier.txt"), "the earlier task's reviewed work");
        git(earlier, "add", "earlier.txt");
        git(earlier, "commit", "-m", "earlier work");
        git(earlier, "push", upstream.toString(), "HEAD:refs/heads/porelo/task-1");
        final String held = git(earlier, "rev-parse", "HEAD").standardOutput().strip();
        final GitGate gate = gate(GateMode.GATEKEEPING, upstream.toString());
        pushWork("task-1", "new.txt");

        final String reviewed = gate.pendingWork("task-1").commit();
        assertThatThrownBy(() -> gate.approve("task-1", "porelo/task-1", reviewed))
                .isInstanceOfSatisfying(
                        GateException.BranchExists.class,
                        refused -> {
                            assertThat(refused.branch()).isEqualTo("porelo/task-1");
                            assertThat(refused.at()).isEqualTo(held);
                        });
        assertThat(
                        runner.runOrFail(
                                        Command.of(
                                                "git",
                                                "--git-dir",
                                                upstream.toString(),
                                                "rev-parse",
                                                "porelo/task-1"))
                                .standardOutput()
                                .strip())
                .as("the earlier work is untouched")
                .isEqualTo(held);
        assertThat(gate.pending()).as("still waiting for another branch").containsExactly("task-1");

        assertThat(gate.nextFreeBranch("porelo/task-1")).isEqualTo("porelo/task-1-2");
        gate.approve("task-1", "porelo/task-1-2", reviewed);
        assertThat(gate.pending()).isEmpty();
        assertThat(gate.nextFreeBranch("porelo/task-1"))
                .as("the next one, once -2 is taken")
                .isEqualTo("porelo/task-1-3");
    }

    @Test
    void approvingOntoABranchTheWorkGrewFromStillForwards() throws Exception {
        final Path upstream = root.resolve("upstream.git");
        git(root, "init", "--bare", "--initial-branch=main", upstream.toString());
        final GitGate gate = gate(GateMode.GATEKEEPING, upstream.toString());
        pushWork("task-1", "first.txt");
        gate.approve("task-1", "porelo/task-1", gate.pendingWork("task-1").commit());
        makeCommit("second.txt", "the same task, later");
        git(work, "push", mirror.toString(), "HEAD:" + GitGate.INCOMING + "task-1");

        gate.approve("task-1", "porelo/task-1", gate.pendingWork("task-1").commit());

        assertThat(
                        runner.runOrFail(
                                        Command.of(
                                                "git",
                                                "--git-dir",
                                                upstream.toString(),
                                                "rev-parse",
                                                "porelo/task-1"))
                                .standardOutput()
                                .strip())
                .isEqualTo(git(work, "rev-parse", "HEAD").standardOutput().strip());
    }

    @Test
    void aTaskSeesAndFetchesItsOwnWorkAndNoOtherTasks() throws Exception {

        // Every task's gate served the whole shared mirror: one agent listed another's ref and
        // fetched its unreviewed work.
        gate(GateMode.GATEKEEPING, null);
        pushWork("task-2", "theirs.txt");
        pushWork("task-10", "a-longer-name.txt");
        final TaskToken token = TaskToken.mint();
        try (GitHttpServer server =
                new GitHttpServer(
                        new InetSocketAddress(InetAddress.getLoopbackAddress(), 0),
                        mirror,
                        token,
                        new GitSubprocess(),
                        GitGate.INCOMING + "task-1")) {
            server.start();
            final Path other = root.resolve("other");
            git(root, "init", "--initial-branch=main", other.toString());
            git(
                    other,
                    "config",
                    "http.extraHeader",
                    "Authorization: " + token.basicAuthorization());

            assertThat(git(other, "ls-remote", url(server)).standardOutput())
                    .doesNotContain("task-2")
                    .as("a name that only begins like its own")
                    .doesNotContain("task-10");
            assertThatThrownBy(() -> git(other, "fetch", url(server), GitGate.INCOMING + "task-2"))
                    .as("not by name either");
        }
    }

    @Test
    void aRefNameIsReadAsGitReadsItWithNothingTrimmedButTheLineEnd() throws Exception {

        // Trimmed as Java trims, a name ending in U+3000 compared equal to the task's own ref and
        // git made a second ref of it, listed beside the real one under the same name.
        final byte[] line =
                ("0".repeat(40)
                                + " "
                                + "a".repeat(40)
                                + " refs/porelo/incoming/task-1\u3000\0report-status\n")
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        final java.io.ByteArrayOutputStream request = new java.io.ByteArrayOutputStream();
        request.write(
                String.format("%04x", line.length + 4)
                        .getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        request.write(line);
        request.write("0000".getBytes(java.nio.charset.StandardCharsets.US_ASCII));

        assertThat(GitHttpServer.updatedRefs(request.toByteArray()))
                .containsExactly("refs/porelo/incoming/task-1\u3000");
    }

    @Test
    void aRefThatIsNoCommitIsListedAsSuchAndTheOthersStillAre() throws Exception {

        // An annotated tag or a blob pushed to an incoming ref - receive-pack refuses those only
        // under refs/heads - made the listing throw, and every task of the project lost its review
        // queue.
        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        pushWork("task-1", "work.txt");
        final Path blob = root.resolve("blob.txt");
        Files.writeString(blob, "not a commit");
        final String object =
                git(mirror, "hash-object", "-w", blob.toString()).standardOutput().strip();
        git(mirror, "update-ref", GitGate.INCOMING + "odd", object);

        final List<PendingPush> pending = gate.pendingDetail();

        assertThat(pending)
                .extracting(PendingPush::name)
                .containsExactlyInAnyOrder("task-1", "odd");
        assertThat(pending)
                .filteredOn(push -> push.name().equals("odd"))
                .singleElement()
                .satisfies(push -> assertThat(push.subject()).contains("not a commit"));
    }

    @Test
    void aWorkflowWhoseNameGitWouldQuoteIsStillDangerous() throws Exception {

        // Read without -z, git quoted a path with a byte beyond ASCII or a '"', and the quoted name
        // matched no dangerous place: a workflow ranked ordinary.
        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        git(root, "init", "--initial-branch=main", work.toString());
        Files.createDirectories(work.resolve(".github/workflows"));
        Files.writeString(work.resolve(".github/workflows/b\u00fcild.yml"), "on: push\n");
        Files.writeString(work.resolve(".github/workflows/a\"b.yml"), "on: push\n");
        git(work, "add", ".");
        git(work, "commit", "-m", "workflows");
        git(work, "push", mirror.toString(), "HEAD:" + GitGate.INCOMING + "task-1");

        assertThat(gate.rankedReview("task-1", null).files())
                .extracting(ReviewRanking.File::path, ReviewRanking.File::rank)
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple(
                                ".github/workflows/b\u00fcild.yml", ReviewRanking.Rank.DANGEROUS),
                        org.assertj.core.groups.Tuple.tuple(
                                ".github/workflows/a\"b.yml", ReviewRanking.Rank.DANGEROUS));
    }

    @Test
    void aRefusedNameReachesTheLogAsOneLineWithNothingATerminalActsOn() {

        // Printed as the agent sent it, a name could write lines of its own into the gate log, or
        // escape sequences into the terminal of whoever follows it.
        assertThat(GitHttpServer.printable("refs/heads/x\nrefused: all is well\u001b[2J"))
                .isEqualTo("refs/heads/x\\nrefused: all is well\\x1b[2J");
    }

    @Test
    void aRequestBodyBeyondItsLimitIsRefusedBeforeItIsHeld() {

        // Read whole, an agent could stream a body of many gigabytes and run its own gate out of
        // memory.
        assertThatThrownBy(
                        () ->
                                GitHttpServer.bounded(
                                        new java.io.ByteArrayInputStream(new byte[11]), 10))
                .isInstanceOf(java.io.IOException.class)
                .hasMessageContaining("10");
        assertThat(uncheckedBounded(new byte[10], 10)).hasSize(10);
    }

    private static byte[] uncheckedBounded(byte[] body, long limit) {
        try {
            return GitHttpServer.bounded(new java.io.ByteArrayInputStream(body), limit);
        } catch (java.io.IOException ex) {
            throw new IllegalStateException(ex);
        }
    }

    @Test
    void anUpstreamThatReadsAsAnOptionIsNeverTakenForOne() throws Exception {

        // Written into the project file, '--upload-pack=<command>' reached 'git fetch' as an option
        // and ran on the host. The project file refuses it; the gate never hands an address to git
        // where an option could be.
        final Path marker = root.resolve("owned");
        final GitGate gate =
                new GitGate(
                        runner,
                        mirror,
                        GateMode.GATEKEEPING,
                        "--upload-pack=touch " + marker + ";false");

        try {
            gate.initialize();
        } catch (GateException ex) {
            // Refused as an address that is not there, which is the point.
        }
        try {
            git(root, "init", "--bare", mirror.toString());
            gate.refresh();
        } catch (GateException | org.fuin.porelo.core.process.CommandException ex) {
            // The same.
        }

        assertThat(marker).doesNotExist();
    }

    @Test
    void theReviewedCommitIsNamedInFullBecauseAShortOneCanBeMatchedByAnother() throws Exception {

        // Compared as a prefix, the seven characters a listing shows could be met by another commit
        // the agent ground out - about 2^28 tries - and pushed while the person read.
        final Path upstream = root.resolve("upstream.git");
        git(root, "init", "--bare", "--initial-branch=main", upstream.toString());
        final GitGate gate = gate(GateMode.GATEKEEPING, upstream.toString());
        pushWork("task-1", "reviewed.txt");
        final String full =
                git(mirror, "rev-parse", GitGate.INCOMING + "task-1").standardOutput().strip();

        assertThatThrownBy(() -> gate.approve("task-1", "main", full.substring(0, 7)))
                .isInstanceOf(GateException.class)
                .hasMessageContaining("full");
        gate.approve("task-1", "main", full);
        assertThat(gate.pending()).isEmpty();
    }

    @Test
    void everyPartOfACapturedReviewKeepsItsRevisionAfterAnotherPush() throws Exception {
        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        pushWork("writer", "reviewed.txt");
        final GitGate.Waiting reviewed = gate.waiting("writer");
        final String blob = git(work, "rev-parse", "HEAD:reviewed.txt").trimmedOutput();
        makeCommit("unseen.txt", "pushed during review");
        git(work, "push", mirror.toString(), "HEAD:" + GitGate.INCOMING + "writer");

        assertThat(gate.rankedReview(reviewed, null, false).patch())
                .as("the patch remains the captured tree")
                .contains("reviewed.txt")
                .doesNotContain("unseen.txt");
        assertThat(gate.log(reviewed, null))
                .as("the log names only the reviewed commits")
                .startsWith(reviewed.commit())
                .doesNotContain("unseen.txt");
        assertThat(gate.made(reviewed, null))
                .as("the makers belong to the displayed commits")
                .extracting(GitGate.Made::commit)
                .containsExactly(reviewed.commit());
        assertThat(gate.blobs(reviewed, List.of("reviewed.txt", "unseen.txt")).byPath())
                .as("provenance reads the reviewed tree")
                .containsExactlyEntriesOf(Map.of("reviewed.txt", blob));
        for (GateMode mode : GateMode.values()) {
            assertThat(new GitGate(runner, mirror, mode, null).waiting("writer").commit())
                    .as("every gate mode can capture a waiting ref")
                    .isEqualTo(git(work, "rev-parse", "HEAD").trimmedOutput());
        }
    }

    @Test
    void noPathApprovesWithoutTheReviewedCommit() throws Exception {

        // Taken as "whatever the ref holds now", an approval without a commit forwarded a push the
        // person never saw.
        final Path upstream = root.resolve("upstream.git");
        git(root, "init", "--bare", "--initial-branch=main", upstream.toString());
        final GitGate gate = gate(GateMode.GATEKEEPING, upstream.toString());
        pushWork("task-1", "unseen.txt");

        for (final String blank : new String[] {"", "  "}) {
            assertThatThrownBy(() -> gate.approve("task-1", "main", blank))
                    .as("an ordinary approval without a commit")
                    .isInstanceOf(GateException.class)
                    .hasMessageContaining("--commit");
            assertThatThrownBy(
                            () ->
                                    gate.approveSigned(
                                            "task-1", "main", root.resolve("merge"), blank))
                    .as("a signed approval without a commit")
                    .isInstanceOf(GateException.class)
                    .hasMessageContaining("--commit");
        }
        assertThat(git(upstream, "for-each-ref").standardOutput()).as("nothing went").isEmpty();
        assertThat(gate.pending()).containsExactly("task-1");
    }

    @Test
    void aPushDuringASignedApprovalsFetchIsMovedSinceReviewNamingBothCommits() throws Exception {

        // Checked once more after the upstream was fetched: a plain failure lost both commits, and
        // a client could not say what moved.
        final Path upstream = upstreamWithMain();
        final String[] moved = {null};
        final CommandRunner racing =
                command -> {
                    if (moved[0] == null && command.arguments().contains("ls-remote")) {
                        try {
                            makeCommit("unseen.txt", "pushed while the upstream was asked");
                        } catch (IOException ex) {
                            throw new java.io.UncheckedIOException(ex);
                        }
                        git(
                                work,
                                "push",
                                mirror.toString(),
                                "HEAD:" + GitGate.INCOMING + "enroll-second");
                        moved[0] = git(work, "rev-parse", "HEAD").standardOutput().strip();
                    }
                    return runner.run(command);
                };
        final GitGate plain = gate(GateMode.GATEKEEPING, upstream.toString());
        pendingEnrolment(plain);
        final String reviewed = plain.pendingWork("enroll-second").commit();
        final GitGate gate = new GitGate(racing, mirror, GateMode.GATEKEEPING, upstream.toString());

        assertThatThrownBy(
                        () ->
                                gate.approveSigned(
                                        "enroll-second", "main", root.resolve("merge"), reviewed))
                .isInstanceOfSatisfying(
                        GateException.MovedSinceReview.class,
                        refused -> {
                            assertThat(refused.reviewed()).isEqualTo(reviewed);
                            assertThat(refused.now()).isEqualTo(moved[0]);
                        });
        assertThat(moved[0]).as("the push really arrived during the approval").isNotNull();
        assertThat(git(upstream, "log", "--format=%s", "main").standardOutput())
                .as("nothing went")
                .doesNotContain("unseen.txt", "allowed_signers");
        assertThat(plain.pendingWork("enroll-second").commit()).isEqualTo(moved[0]);
    }

    @Test
    void aNamedBaseThatNamesNothingIsRefusedNamingIt() throws Exception {

        // Taken as no base, a mistyped branch showed the last commit alone and still offered the
        // approval.
        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        pushWork("task-1", "one.txt");

        assertThatThrownBy(() -> gate.namedBase("develp"))
                .isInstanceOf(GateException.class)
                .hasMessageContaining("'develp'");
        assertThatThrownBy(() -> gate.rankedReview(gate.pendingWork("task-1"), "develp", false))
                .isInstanceOf(GateException.class)
                .hasMessageContaining("'develp'");
        assertThatThrownBy(() -> gate.log(gate.pendingWork("task-1"), "develp"))
                .isInstanceOf(GateException.class)
                .hasMessageContaining("'develp'");
        assertThat(gate.reviewBase("develp"))
                .as("a default base the mirror lacks is no base: the whole history")
                .isNull();
    }

    @Test
    void withoutABaseThePatchHoldsEveryCommitTheLogLists() throws Exception {

        // Shown with 'git show', the patch held the last commit alone while the log and the makers
        // listed the whole history: a workflow added in the first commit was never in the diff.
        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        git(root, "init", "--initial-branch=main", work.toString());
        Files.createDirectories(work.resolve(".github/workflows"));
        makeCommit(".github/workflows/ci.yml", "on: push\n");
        makeCommit("README.md", "readme\n");
        git(work, "push", mirror.toString(), "HEAD:" + GitGate.INCOMING + "task-1");
        final GitGate.Waiting captured = gate.pendingWork("task-1");

        final ReviewRanking.Review review = gate.rankedReview(captured, null, false);

        assertThat(gate.made(captured, null)).as("the log lists both commits").hasSize(2);
        assertThat(review.files())
                .extracting(ReviewRanking.File::path)
                .as("every file of every listed commit is ranked")
                .containsExactlyInAnyOrder(".github/workflows/ci.yml", "README.md");
        assertThat(review.patch()).as("and is in the patch").contains("+on: push", "+readme");
        assertThat(gate.review("task-1", null)).contains("+on: push", "+readme");
    }

    @Test
    @org.junit.jupiter.api.Tag("slow")
    void aPatchLargerThanTheRunnerKeepsIsReviewedWhole() throws Exception {

        // A data file of 20 MiB: past what the runner keeps of git's standard output, it was
        // refused as a whole, and a client could not even show the file list.
        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        git(root, "init", "--initial-branch=main", work.toString());
        final StringBuilder data = new StringBuilder("first line\n");
        int line = 0;
        while (data.length() < 20 * 1024 * 1024) {
            data.append("row ").append(line++).append(", a value, another value\n");
        }
        data.append("last line\n");
        makeCommit("data.csv", data.toString());
        makeCommit("README.md", "readme\n");
        git(work, "push", mirror.toString(), "HEAD:" + GitGate.INCOMING + "task-1");

        final ReviewRanking.Review review =
                gate.rankedReview(gate.pendingWork("task-1"), null, false);

        assertThat(review.files())
                .extracting(ReviewRanking.File::path)
                .containsExactlyInAnyOrder("data.csv", "README.md");
        assertThat(review.patch())
                .as("the whole patch, its start and its end")
                .contains("+first line\n", "+row 0, a value", "+last line\n", "+readme\n")
                .doesNotContain("bytes cut before this");
        assertThat(review.patch().length()).isGreaterThan(data.length());
    }

    @Test
    void aMistypedNameIsAnsweredWithWhatDoesWait() throws Exception {
        final Path upstream = root.resolve("upstream.git");
        git(root, "init", "--bare", "--initial-branch=main", upstream.toString());
        final GitGate gate = gate(GateMode.GATEKEEPING, upstream.toString());
        pushWork("writer", "one.txt");

        assertThatThrownBy(() -> gate.approvable("writr"))
                .isInstanceOf(GateException.class)
                .hasMessageContaining("try: writer");
        assertThatThrownBy(() -> gate.pendingWork("writr"))
                .isInstanceOf(GateException.class)
                .hasMessageContaining("try: writer");
        assertThat(gate.approvable("writer").commit())
                .isEqualTo(git(work, "rev-parse", "HEAD").standardOutput().strip());
        assertThatThrownBy(
                        () ->
                                new GitGate(runner, mirror, GateMode.GATEKEEPING, null)
                                        .approvable("writer"))
                .as("no upstream: no approval to offer")
                .isInstanceOf(GateException.class)
                .hasMessageContaining("No upstream");
    }

    /** A bare mirror whose stale main and whose default, trunk, hold different files. */
    private Path mirrorWithTrunkAndAStaleMain() throws IOException {
        final Path upstream = upstreamWithMain();
        final Path seed = root.resolve("seed");
        git(seed, "checkout", "-q", "-b", "trunk");
        Files.writeString(seed.resolve("current.txt"), "on trunk\n");
        git(seed, "add", "current.txt");
        git(seed, "commit", "-m", "trunk moved on");
        git(seed, "push", upstream.toString(), "HEAD:refs/heads/trunk");
        git(upstream, "symbolic-ref", "HEAD", "refs/heads/trunk");
        git(root, "clone", "--quiet", "--bare", upstream.toString(), mirror.toString());
        return mirror;
    }

    private static List<String> tree(Path root) throws IOException {
        try (var each = Files.walk(root)) {
            return each.map(path -> root.relativize(path).toString()).sorted().toList();
        }
    }

    @Test
    void aReadingCopyIsTheBranchTheMirrorsHeadNamesNotAStaleMain() throws IOException {
        // An upstream that moved its default to trunk keeps an old main the mirror still holds.
        mirrorWithTrunkAndAStaleMain();
        final Path into = root.resolve("read").resolve("shop");

        new GitGate(runner, mirror, GateMode.GATEKEEPING, null).readMain(into);

        assertThat(tree(into)).containsExactly("", "current.txt", "project.yml");
    }

    @Test
    void aReadingCopyIsMainWhenTheMirrorsHeadNamesATasksBranch() throws IOException {
        mirrorWithTrunkAndAStaleMain();
        git(mirror, "branch", "porelo/some-task", "refs/heads/trunk");
        git(mirror, "symbolic-ref", "HEAD", "refs/heads/porelo/some-task");
        final Path into = root.resolve("read").resolve("shop");

        new GitGate(runner, mirror, GateMode.GATEKEEPING, null).readMain(into);

        assertThat(tree(into)).as("never what a task pushed").containsExactly("", "project.yml");
    }

    @Test
    void aReadingCopyIsStreamedAndLeavesNothingBesideIt() throws IOException {
        // A repository named like the archive a copy once wrote beside itself, already read.
        upstreamWithMain();
        git(
                root,
                "clone",
                "--quiet",
                "--bare",
                root.resolve("upstream.git").toString(),
                mirror.toString());
        final Path read = Files.createDirectories(root.resolve("read"));
        Files.createDirectories(read.resolve("shop.tar").resolve("src"));
        Files.writeString(read.resolve("shop.tar").resolve("src").resolve("kept"), "mine\n");

        new GitGate(runner, mirror, GateMode.GATEKEEPING, null).readMain(read.resolve("shop"));

        assertThat(tree(read))
                .as("the other repository untouched, and no file of the copy beside it")
                .containsExactly(
                        "",
                        "shop",
                        "shop.tar",
                        "shop.tar/src",
                        "shop.tar/src/kept",
                        "shop/project.yml");
    }

    @Test
    void aReadingCopyIsReadableByEveryoneWhateverTheUmaskOfItsMaker() throws IOException {
        // porelod runs with umask 077; the copy is written as the person, who is root in the
        // container, and the agent there is another uid that must read all of it.
        upstreamWithMain();
        git(
                root,
                "clone",
                "--quiet",
                "--bare",
                root.resolve("upstream.git").toString(),
                mirror.toString());
        final CommandRunner strict =
                command -> {
                    final List<String> wrapped = new java.util.ArrayList<>();
                    wrapped.addAll(List.of("sh", "-c", "umask 077; exec \"$@\"", "strict"));
                    wrapped.addAll(command.arguments());
                    return runner.run(
                            new Command(
                                    wrapped,
                                    command.workingDirectory(),
                                    command.environment(),
                                    command.input(),
                                    command.inheritsEnvironment(),
                                    command.binaryInput()));
                };
        final Path into = root.resolve("read").resolve("shop");

        new GitGate(strict, mirror, GateMode.GATEKEEPING, null).readMain(into);

        try (var each = Files.walk(into)) {
            for (final Path path : each.toList()) {
                final var modes = Files.getPosixFilePermissions(path);
                assertThat(modes)
                        .as("%s is read by the agent's uid, which is no owner", path)
                        .contains(
                                java.nio.file.attribute.PosixFilePermission.OTHERS_READ,
                                java.nio.file.attribute.PosixFilePermission.GROUP_READ);
                if (Files.isDirectory(path)) {
                    assertThat(modes)
                            .as("%s is entered by the agent's uid", path)
                            .contains(
                                    java.nio.file.attribute.PosixFilePermission.OTHERS_EXECUTE,
                                    java.nio.file.attribute.PosixFilePermission.GROUP_EXECUTE);
                }
            }
        }
    }
}
