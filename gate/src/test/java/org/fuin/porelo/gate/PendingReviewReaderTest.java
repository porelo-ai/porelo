package org.fuin.porelo.gate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Reading what waits at the gate. */
class PendingReviewReaderTest extends GitGateFixture {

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

    // One huge subject, name or trailer block made the Pending reply outgrow what one answer
    // carries,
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
            Files.createDirectories(work.resolve(".ci/workflows"));
            Files.writeString(work.resolve(".ci/workflows/ci.yml"), "on: push\n");
            Files.writeString(
                    work.resolve("api.go"),
                    "// Code generated by a tool. DO NOT EDIT.\npackage api\n");
            git(work, "add", ".");
            git(work, "commit", "-m", "the agent's change");
            git(work, "push", url(server), "HEAD:" + GitGate.INCOMING + "task-1");
        }

        final ReviewRanking.Review review =
                gate.rankedReview(
                        gate.pendingWork("task-1"),
                        gate.reviewBase(before),
                        false,
                        List.of(".ci/workflows/"));

        assertThat(review.files())
                .as("against the commit before the change, the reformat is a reformat")
                .extracting(ReviewRanking.File::path, ReviewRanking.File::rank)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(
                                ".ci/workflows/ci.yml", ReviewRanking.Rank.DANGEROUS),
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
        Files.createDirectories(work.resolve(".ci/workflows"));
        Files.writeString(work.resolve(".ci/workflows/b\u00fcild.yml"), "on: push\n");
        Files.writeString(work.resolve(".ci/workflows/a\"b.yml"), "on: push\n");
        git(work, "add", ".");
        git(work, "commit", "-m", "workflows");
        git(work, "push", mirror.toString(), "HEAD:" + GitGate.INCOMING + "task-1");

        assertThat(
                        gate.rankedReview(
                                        gate.pendingWork("task-1"),
                                        gate.reviewBase(null),
                                        false,
                                        List.of(".ci/workflows/"))
                                .files())
                .extracting(ReviewRanking.File::path, ReviewRanking.File::rank)
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple(
                                ".ci/workflows/b\u00fcild.yml", ReviewRanking.Rank.DANGEROUS),
                        org.assertj.core.groups.Tuple.tuple(
                                ".ci/workflows/a\"b.yml", ReviewRanking.Rank.DANGEROUS));
    }

    @Test
    void aRefusedNameReachesTheLogAsOneLineWithNothingATerminalActsOn() {

        // Printed as the agent sent it, a name could write lines of its own into the gate log, or
        // escape sequences into the terminal of whoever follows it.
        assertThat(GitHttpServer.printable("refs/heads/x\nrefused: all is well\u001b[2J"))
                .isEqualTo("refs/heads/x\\nrefused: all is well\\x1b[2J");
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
        Files.createDirectories(work.resolve(".ci/workflows"));
        makeCommit(".ci/workflows/ci.yml", "on: push\n");
        makeCommit("README.md", "readme\n");
        git(work, "push", mirror.toString(), "HEAD:" + GitGate.INCOMING + "task-1");
        final GitGate.Waiting captured = gate.pendingWork("task-1");

        final ReviewRanking.Review review = gate.rankedReview(captured, null, false);

        assertThat(gate.made(captured, null)).as("the log lists both commits").hasSize(2);
        assertThat(review.files())
                .extracting(ReviewRanking.File::path)
                .as("every file of every listed commit is ranked")
                .containsExactlyInAnyOrder(".ci/workflows/ci.yml", "README.md");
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

    @Test
    void whatWaitsForAReleaseIsCountedWithoutWhatABranchHasOrThisGateSentOn() throws IOException {
        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        final String tree = object("tree", "");
        final String main = commit(tree, null);
        final String one = commit(tree, main);
        final String two = commit(tree, one);
        incoming("waits", two);
        incoming("kept" + GitGate.RESCUED, one);
        incoming("sent", two);
        incoming("blob", object("blob", "no commit"));

        assertThat(gate.unreleased())
                .containsExactlyInAnyOrder(
                        new GitGate.Unreleased("waits", 3L),
                        new GitGate.Unreleased("kept", 2L),
                        new GitGate.Unreleased("sent", 3L),
                        new GitGate.Unreleased("blob", null));

        git(root, "--git-dir", mirror.toString(), "update-ref", "refs/heads/main", main);
        git(root, "--git-dir", mirror.toString(), "update-ref", GitGate.FORWARDED + "sent/x", one);
        assertThat(gate.unreleased())
                .containsExactlyInAnyOrder(
                        new GitGate.Unreleased("waits", 1L),
                        new GitGate.Unreleased("sent", 1L),
                        new GitGate.Unreleased("blob", null));
    }

    // Harm: the only copy of work whose push never arrived is taken for delivered and removed.
    @Test
    void aPushThatEndedAtItsLimitCountsAsSentOnlyOnceTheUpstreamTookIt() throws IOException {
        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        final String one = commit(object("tree", ""), null);
        incoming("late", one);
        final String sent = GitGate.FORWARDED + "late/" + "a".repeat(40);
        final var waits = new GitGate.Unreleased("late", 1L);

        ref(sent + "-stalled/" + one, one);
        assertThat(gate.unreleased()).as("the push stalled").containsExactly(waits);
        ref(sent + "-made", one);
        assertThat(gate.unreleased()).as("to a branch it was to make").containsExactly(waits);

        ref(sent, one);
        assertThat(gate.unreleased()).as("the upstream took it").isEmpty();

        incoming("x-stalled", one);
        ref(GitGate.FORWARDED + "x-stalled/" + "a".repeat(40), one);
        assertThat(gate.unreleased()).as("a task of such a name").isEmpty();
    }

    private void ref(final String name, final String commit) {
        git(root, "--git-dir", mirror.toString(), "update-ref", name, commit);
    }

    private String commit(final String tree, final String parent) {
        final var arguments =
                new java.util.ArrayList<>(
                        List.of("--git-dir", mirror.toString(), "commit-tree", tree, "-m", "x"));
        if (parent != null) {
            arguments.addAll(List.of("-p", parent));
        }
        return git(root, arguments.toArray(String[]::new)).standardOutput().strip();
    }
}
