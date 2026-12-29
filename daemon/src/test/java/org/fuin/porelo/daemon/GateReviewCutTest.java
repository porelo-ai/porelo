package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.testing.DaemonClient;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.testing.GitCalls;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A review larger than one answer, through the daemon: it shows the whole diff or says where it was
 * cut, every changed file stays listed and ranked from the whole change, and what cannot be sent
 * whole comes in pages ReviewPage gives.
 */
class GateReviewCutTest {

    @TempDir Path dir;

    private final FakeCommandRunner runner = new FakeCommandRunner();

    private final ProcessCommandRunner git = new ProcessCommandRunner();

    /** How many times the gate asked git for a review's patch. */
    private final java.util.concurrent.atomic.AtomicInteger patches =
            new java.util.concurrent.atomic.AtomicInteger();

    private static final int MIB = 1024 * 1024;

    /** The largest answer a client accepts. */
    private static final int LIMIT = 4 * MIB;

    @Test
    void theFullViewADaemonsCutReviewNamesRunsAndPrintsTheWholePatch() throws Exception {
        final Push push = push();
        push.write("captured.txt", "captured change\n".repeat(400_000));
        push.commit("the captured change");
        push.send();
        final Map<String, Object> review = push.review(Map.of("ignoreLineEndings", true));
        final Map<?, ?> cut = (Map<?, ?>) review.get("cut");
        assertThat(cut).as("the daemon really cut this review").isNotNull();
        final List<String> command = strings(cut.get("command"));
        final String captured = String.valueOf(review.get("commit"));
        final String base = push.capturedBase();
        final String patch = push.wholePatch();

        push.write("unseen.txt", "unseen after review\n");
        push.commit("unseen after review");
        push.send();
        final String moved = push.gate.pendingWork("t").commit();
        assertThat(moved).as("a new push really arrived").isNotEqualTo(captured);
        // Even the default base moves after the cut; the command must keep the captured one.
        in(push.gate.mirror(), "update-ref", "refs/heads/main", moved);
        final StringWriter out = new StringWriter();
        final StringWriter err = new StringWriter();
        final var cli = org.fuin.porelo.app.PoreloCli.commandLine(push.context);
        cli.setOut(new PrintWriter(out));
        cli.setErr(new PrintWriter(err));

        final int code = cli.execute(command.subList(1, command.size()).toArray(String[]::new));

        assertThat(code).as(err.toString()).isEqualTo(70);
        assertThat(command)
                .containsSubsequence(
                        "--against",
                        base,
                        "--ignore-line-endings",
                        "--commit",
                        captured,
                        "--",
                        "t");
        assertThat(out.toString())
                .contains(patch, "reviewed  " + captured, "none for this commit", moved)
                .doesNotContain("unseen.txt", "+unseen after review", "porelo gate approve");
    }

    @Test
    void aPushOfManyFilesIsCutAtAFileBoundaryAndListsEveryFile() throws Exception {
        // The reply was one message over the limit: the client refused it, and the person saw no
        // review at all.
        final Push push = push();
        final List<String> paths = new ArrayList<>();
        for (int i = 0; i < 80; i++) {
            final String path = "src/file-%02d.txt".formatted(i);
            paths.add(path);
            push.write(path, ("line " + i + " of an ordinary change\n").repeat(2500));
        }
        push.commit("many files");
        push.send();

        final Map<String, Object> review = push.review(Map.of());

        assertThat(bytes(review))
                .as("the reply fits the bound a peer accepts")
                .isLessThanOrEqualTo(LIMIT);
        assertThat(pathsOf(review))
                .as("every changed file is listed")
                .containsExactlyInAnyOrderElementsOf(paths);
        final Map<?, ?> cut = (Map<?, ?>) review.get("cut");
        assertThat(cut).as("the cut is said").isNotNull();
        final String diff = String.valueOf(review.get("diff"));
        final List<String> shown = shownPaths(diff);
        assertThat(shown).as("something is shown").isNotEmpty();
        assertThat(((Number) cut.get("shownFiles")).intValue()).isEqualTo(shown.size());
        assertThat(((Number) cut.get("omittedFiles")).intValue()).isEqualTo(80 - shown.size());
        final List<String> both = new ArrayList<>(shown);
        both.addAll(strings(cut.get("omitted")));
        assertThat(both)
                .as("shown and omitted are every file's patch, each once")
                .containsExactlyInAnyOrderElementsOf(paths);
        final String whole = push.wholePatch();
        assertThat(whole).as("the shown diff is the whole patch's start").startsWith(diff);
        assertThat(whole.substring(diff.length()))
                .as("and it ends where a file ends")
                .startsWith("diff --git ");
        assertThat(strings(cut.get("command")))
                .as("the full view is a command, every name resolved")
                .containsExactly(
                        "porelo",
                        "gate",
                        "review",
                        "--project",
                        "default",
                        "--repository",
                        "app",
                        "--against",
                        push.capturedBase(),
                        "--commit",
                        String.valueOf(review.get("commit")),
                        "--",
                        "t");
    }

    @Test
    void aPatchThatEscapesLargeIsMeasuredAsItIsSent() throws Exception {
        // Under the limit as text, several times over it as JSON: control characters go as \\u0001.
        final Push push = push();
        for (int i = 0; i < 6; i++) {
            push.write(
                    "escaped-%d.txt".formatted(i), ("\u0001\"\\".repeat(40) + "\n").repeat(3000));
        }
        push.commit("escapes");
        push.send();
        assertThat(push.wholePatch().getBytes(java.nio.charset.StandardCharsets.UTF_8).length)
                .as("the raw patch alone would fit")
                .isLessThan(LIMIT);

        final Map<String, Object> review = push.review(Map.of());

        assertThat(bytes(review)).isLessThanOrEqualTo(LIMIT);
        final Map<?, ?> cut = (Map<?, ?>) review.get("cut");
        assertThat(cut).as("the escaped size is what is cut by").isNotNull();
        assertThat(shownPaths(String.valueOf(review.get("diff"))))
                .hasSize(((Number) cut.get("shownFiles")).intValue());
        assertThat(pathsOf(review)).hasSize(6);
    }

    @Test
    void oneDangerousFileLargerThanTheLimitIsListedRankedAndCutWhole() throws Exception {
        // A lockfile is the finding however large; leaving it out of the diff must not leave it out
        // of the review or lower what it is.
        final Push push = push();
        push.write(
                "package-lock.json",
                "{\"dependency\": \"some-package-1.0.0\"}\n".repeat(5 * MIB / 38));
        push.write("README.md", "app, changed\n");
        push.commit("a large lockfile");
        push.send();

        final Map<String, Object> review = push.review(Map.of("ignoreLineEndings", true));

        assertThat(bytes(review)).isLessThanOrEqualTo(LIMIT);
        final Map<?, ?> lock =
                files(review).stream()
                        .filter(file -> "package-lock.json".equals(file.get("path")))
                        .findFirst()
                        .orElseThrow();
        assertThat(lock.get("rank")).as("ranked from the whole change").isEqualTo("DANGEROUS");
        assertThat(String.valueOf(lock.get("reason"))).contains("dependency");
        final Map<?, ?> cut = (Map<?, ?>) review.get("cut");
        assertThat(((Number) cut.get("shownFiles")).intValue())
                .as("the first file does not fit, so none is shown: never part of one")
                .isZero();
        assertThat(strings(cut.get("omitted"))).containsExactly("package-lock.json", "README.md");
        assertThat(String.valueOf(review.get("diff"))).doesNotContain("diff --git");
        assertThat(strings(cut.get("command")))
                .as("the full view keeps the line-ending switch the review was asked with")
                .containsSubsequence("--ignore-line-endings", "--", "t");
    }

    /** A push of commits whose messages alone are over the limit. */
    private Push longHistory() throws Exception {
        final Push push = push();
        final String body = "\"".repeat(16_000);
        for (int i = 0; i < 140; i++) {
            push.write("commit-%03d.txt".formatted(i), i + "\n");
            push.commit("commit " + i + "\n\n" + body);
        }
        push.send();
        return push;
    }

    /** Walks Review's commits through ReviewPage to their end, with the base Review names. */
    private static List<Object> walkCommits(Push push, Map<String, Object> review)
            throws Exception {
        final Map<?, ?> paged = (Map<?, ?>) review.get("paged");
        assertThat(paged).as("the review says it is paged").isNotNull();
        final List<Object> commits = new ArrayList<>((List<?>) review.get("commits"));
        Object next = paged.get("commitsNext");
        assertThat(next).as("the commits go on").isNotNull();
        while (next != null) {
            final Map<String, Object> page =
                    push.page(
                            Map.of(
                                    "commit",
                                    String.valueOf(review.get("commit")),
                                    "against",
                                    String.valueOf(paged.get("base")),
                                    "ignoreLineEndings",
                                    false,
                                    "part",
                                    "commits",
                                    "from",
                                    next));
            assertThat(bytes(page)).isLessThanOrEqualTo(LIMIT);
            commits.addAll((List<?>) page.get("commits"));
            next = page.get("next");
        }
        return commits;
    }

    /** The commits a whole read gives of a review's commit and base, as Review's rows hold them. */
    private static List<Map<String, Object>> whole(Push push, Map<String, Object> review) {
        final String base = String.valueOf(((Map<?, ?>) review.get("paged")).get("base"));
        return push
                .gate
                .made(
                        new org.fuin.porelo.gate.GitGate.Waiting(
                                String.valueOf(review.get("commit")), ""),
                        base.isEmpty() ? null : base)
                .stream()
                .map(
                        made -> {
                            final Map<String, Object> row = new java.util.LinkedHashMap<>();
                            row.put("commit", made.commit());
                            row.put("subject", made.subject());
                            row.put("author", made.author());
                            row.put("committer", made.committer());
                            row.put("trailers", made.trailers());
                            row.put("message", made.message() == null ? "" : made.message());
                            return row;
                        })
                .toList();
    }

    @Test
    void aReviewWhoseCommitsAloneDoNotFitComesInPagesWalkedToTheirEnd() throws Exception {
        // Commits whose messages alone are over the limit: they were refused, and are now paged.
        final Push push = longHistory();

        final Map<String, Object> review = push.review(Map.of());

        assertThat(bytes(review)).isLessThanOrEqualTo(LIMIT);
        final List<Object> commits = walkCommits(push, review);
        assertThat(commits)
                .as("every commit once, in order, as a whole read gives them")
                .hasSizeGreaterThanOrEqualTo(140)
                .isEqualTo(whole(push, review));
        assertThat(((Number) ((Map<?, ?>) review.get("paged")).get("commits")).longValue())
                .as("the commits paged say how many the walk gave")
                .isEqualTo(commits.size());
    }

    @Test
    void theDefaultBaseMovingAfterReviewLeavesThePagesThoseOfTheReview() throws Exception {
        final Push push = longHistory();
        final Map<String, Object> review = push.review(Map.of());
        final String base = String.valueOf(((Map<?, ?>) review.get("paged")).get("base"));
        assertThat(base).as("Review names its base").isEqualTo(push.capturedBase());

        // The default base moves into the push: read again, it would leave out half its commits.
        in(push.work, "push", "-q", "-f", push.gate.mirror().toString(), "HEAD~70:refs/heads/main");
        assertThat(push.capturedBase()).as("the default base moved").isNotEqualTo(base);

        assertThat(walkCommits(push, review))
                .as("the pages are those of the review")
                .hasSize(((Number) ((Map<?, ?>) review.get("paged")).get("commits")).intValue())
                .isEqualTo(whole(push, review));
    }

    @Test
    void aReviewPageOfAMovedPushIsRefusedAsApproveRefusesIt() throws Exception {
        final Push push = push();
        push.write("one.txt", "one\n");
        push.commit("one");
        push.send();
        final String reviewed = String.valueOf(push.review(Map.of()).get("commit"));
        push.write("two.txt", "two\n");
        push.commit("two");
        push.send();

        assertThatThrownBy(() -> push.page(Map.of("commit", reviewed, "part", "files", "from", 0)))
                .isInstanceOfSatisfying(
                        ContractException.class,
                        ex -> {
                            assertThat(ex.error()).isEqualTo("MovedSinceReview");
                            assertThat(ex.parameters())
                                    .containsEntry("name", "t")
                                    .containsEntry("reviewed", reviewed);
                        });
    }

    @Test
    void aReviewPageFromAPositionNoPageGaveIsRefusedNamingFrom() throws Exception {
        final Push push = push();
        push.write("one.txt", "one\n");
        push.commit("one");
        push.send();
        final String commit = String.valueOf(push.review(Map.of()).get("commit"));

        for (final Map<String, Object> asked :
                List.<Map<String, Object>>of(
                        Map.of("commit", commit, "part", "files", "from", 5),
                        Map.of("commit", commit, "part", "log", "from", 3),
                        Map.of("commit", commit, "part", "diff", "from", 1))) {
            assertThatThrownBy(() -> push.page(asked))
                    .as("%s", asked)
                    .isInstanceOfSatisfying(
                            ContractException.class,
                            ex -> assertThat(ex.parameters()).containsEntry("parameter", "from"));
        }
        assertThat(push.page(Map.of("commit", commit, "part", "files", "from", 0)))
                .as("a position at an entry is answered")
                .containsKey("files")
                .doesNotContainKey("next");
    }

    @Test
    void aReviewPageAfterReviewTakesTheReviewReadRatherThanAskingGitAgain() throws Exception {
        final Push push = push();
        push.write("one.txt", "one\n");
        push.write("two.txt", "two\n");
        push.commit("two files");
        push.send();
        final String base = push.capturedBase();
        patches.set(0);

        final List<Map<String, Object>> answers =
                push.calls(
                        List.of(
                                Map.entry("Review", Map.of()),
                                Map.entry(
                                        "ReviewPage",
                                        Map.of("part", "diff", "from", 0, "against", base)),
                                Map.entry(
                                        "ReviewPage",
                                        Map.of("part", "files", "from", 0, "against", base))));

        assertThat(patches).as("Review's own read of the patch, and no other").hasValue(1);
        assertThat(String.valueOf(answers.get(1).get("text")))
                .as("the page is of the review read")
                .isEqualTo(String.valueOf(answers.get(0).get("diff")));
        assertThat(files(answers.get(2)))
                .extracting(file -> String.valueOf(file.get("path")))
                .containsExactlyInAnyOrder("one.txt", "two.txt");
        push.page(
                Map.of(
                        "commit",
                        String.valueOf(answers.get(0).get("commit")),
                        "part",
                        "diff",
                        "from",
                        0,
                        "against",
                        base));
        assertThat(patches).as("a daemon that keeps no review reads it again").hasValue(2);
    }

    @Test
    void aReviewThatFitsIsWholeAndSaysNoCut() throws Exception {
        final Push push = push();
        push.write("small.txt", "small\n");
        push.commit("small");
        push.send();

        final Map<String, Object> review = push.review(Map.of());

        assertThat(review).doesNotContainKeys("cut", "paged");
        assertThat(String.valueOf(review.get("diff"))).isEqualTo(push.wholePatch());
    }

    @Test
    void everyReviewNamesTheCommitAndTheBranchItWasReadAgainst() throws Exception {
        // Harm: a client that opens the changed files compares them with a moved branch and shows
        // a person other changes than those they approve.
        final Push push = push();
        push.write("small.txt", "small\n");
        push.commit("small");
        push.send();
        final String base = push.capturedBase();

        final Map<String, Object> review = push.review(Map.of());

        assertThat(review).doesNotContainKey("paged");
        assertThat(review).containsEntry("base", base).containsEntry("baseBranch", "main");
        in(
                push.gate.mirror(),
                "update-ref",
                "refs/heads/main",
                String.valueOf(review.get("commit")));
        assertThat(
                        push.page(
                                Map.of(
                                        "against",
                                        base,
                                        "part",
                                        "diff",
                                        "from",
                                        0,
                                        "commit",
                                        review.get("commit"))))
                .as("the base taken as 'against' gives the same review after main moved")
                .containsEntry("text", review.get("diff"));
        assertThat(push.review(Map.of("against", base)))
                .as("a base the caller named has no branch")
                .containsEntry("base", base)
                .doesNotContainKey("baseBranch");
    }

    @Test
    void aReviewOnLandedWorkNamesTheKeptCommitAndTheBranchItLandedOn() throws Exception {
        final Push push = push();
        push.write("landed.txt", "landed\n");
        push.commit("landed");
        push.send();
        final String landed = push.gate.pendingWork("t").commit();
        push.gate.keepBase("t", landed);
        new org.fuin.porelo.app.model.TaskBase("develop", org.fuin.porelo.app.model.TaskBase.LANDED)
                .writeForGate(push.gate.mirror(), "t");
        push.write("own.txt", "own\n");
        push.commit("own");
        push.send();

        assertThat(push.review(Map.of()))
                .containsEntry("base", landed)
                .containsEntry("baseBranch", "develop");
    }

    @Test
    void aReviewWithoutABaseNamesNone() throws Exception {
        // Harm: a client takes the whole history for a change against a branch.
        final Push push = push();
        push.write("small.txt", "small\n");
        push.commit("small");
        push.send();
        in(push.gate.mirror(), "symbolic-ref", "HEAD", "refs/heads/none-yet");

        assertThat(push.review(Map.of())).containsEntry("base", "").doesNotContainKey("baseBranch");
    }

    @Test
    void aReviewOnWorkNobodyAcceptedSaysSoToTheDaemonsCallerAndAtTheCommandLine() throws Exception {
        // Harm: a person approves work that stands on commits nobody read, and is never told.
        final Push push = push();
        push.write("landed.txt", "landed\n");
        push.commit("landed");
        push.send();
        final String landed = push.gate.pendingWork("t").commit();
        push.gate.keepBase("t", landed);
        new org.fuin.porelo.app.model.TaskBase(
                        "porelo/a", org.fuin.porelo.app.model.TaskBase.LANDED)
                .writeForGate(push.gate.mirror(), "t");
        push.write("own.txt", "own\n");
        push.commit("own");
        push.send();

        final String named = landed.substring(0, 12);
        assertThat(String.valueOf(push.review(Map.of()).get("warnings"))).contains(named);
        final StringWriter err = new StringWriter();
        final var cli = org.fuin.porelo.app.PoreloCli.commandLine(push.context);
        cli.setOut(new PrintWriter(new StringWriter()));
        cli.setErr(new PrintWriter(err));
        assertThat(cli.execute("gate", "review", "-p", "default", "--repository", "app", "t"))
                .as(err.toString())
                .isZero();
        assertThat(err.toString()).contains(named);

        push.gate.recordAccepted(landed);
        assertThat(String.valueOf(push.review(Map.of()).get("warnings"))).doesNotContain(named);
    }

    /** Lets the file commands a hand-in runs in its container succeed without a podman. */
    private static void placingFiles() {
        System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, "true");
    }

    @org.junit.jupiter.api.AfterEach
    void forgetTheStandIn() {
        System.clearProperty(org.fuin.porelo.runtime.Podman.NAMED);
    }

    @Test
    void aReviewingTaskIsToldThatAFileWasFetchedAndFromWhere() throws Exception {
        // Harm: a review agent trusts a stranger's file as one the person handed in.
        placingFiles();
        final String from = "https://files.example/files/7";
        final Push push = push("uc");
        push.write("spec.txt", "fetched\n");
        push.commit("work");
        push.send();
        final String author = "porelo-uc-t";
        final String reader = "porelo-uc-review";
        identity(push.context, author, "t", "a".repeat(64));
        identity(push.context, reader, "review", "b".repeat(64));
        final byte[] bytes = "fetched\n".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        org.fuin.porelo.app.model.HandIns.of(push.context)
                .fetchedPart(
                        author,
                        "spec.txt",
                        bytes.length,
                        org.fuin.porelo.app.model.HandIns.sha256Of(push.work.resolve("spec.txt")),
                        0,
                        bytes,
                        "alice",
                        from);
        new org.fuin.porelo.app.model.RunPlace(
                        org.fuin.porelo.gate.review.TaskParts.anothersWork(
                                java.util.Set.of(org.fuin.porelo.gate.review.Right.REPLY)),
                        "app",
                        "t",
                        new org.fuin.porelo.app.model.RunPlace.Pin(
                                push.gate.pendingWork("t").commit(),
                                push.capturedBase(),
                                null,
                                "a".repeat(64)))
                .writeTo(push.context.paths().tasks().containerState(reader));
        try (McpTaskSockets sockets = new McpTaskSockets(push.context);
                DaemonClient client = new DaemonClient(sockets.open(reader, "uc").orElseThrow())) {
            final Map<String, Object> review =
                    client.call(
                            "Review",
                            Map.of("project", "uc", "repository", "app", "name", "t"),
                            java.time.Duration.ofMinutes(2));

            assertThat((Map<?, ?>) files(review).getFirst().get("origin"))
                    .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.MAP)
                    .containsEntry("from", from);
        }
    }

    // ------------------------------------------------------------------------------- fixture

    private static void identity(
            final PoreloContext context, final String container, final String task, final String id)
            throws java.io.IOException {
        final Path state =
                Files.createDirectories(context.paths().tasks().containerState(container));
        org.fuin.porelo.wire.Sidecar.recordId(state, id);
        new org.fuin.porelo.wire.Sidecar(
                        org.fuin.porelo.wire.Sidecar.VERSION,
                        "uc",
                        "guarded",
                        "/rules",
                        "/porelo",
                        state.toString(),
                        task,
                        null,
                        null,
                        org.fuin.porelo.wire.LimitFactors.DEFAULT,
                        org.fuin.porelo.wire.Sidecar.NETWORK)
                .writeTo(state.resolve("sidecar.json"));
    }

    /** A repository with a gate, and work on its way to a pending push named {@code t}. */
    private final class Push {

        private final PoreloContext context;

        private final String project;

        private final org.fuin.porelo.gate.GitGate gate;

        private final Path work;

        Push(PoreloContext context, String project, org.fuin.porelo.gate.GitGate gate, Path work) {
            this.context = context;
            this.project = project;
            this.gate = gate;
            this.work = work;
        }

        void write(String path, String content) throws Exception {
            final Path file = work.resolve(path);
            Files.createDirectories(file.getParent());
            Files.writeString(file, content);
        }

        void commit(String message) throws Exception {
            final Path text = dir.resolve("message.txt");
            Files.writeString(text, message);
            in(work, "add", ".");
            in(work, "commit", "-q", "--cleanup=verbatim", "-F", text.toString());
        }

        void send() {
            in(work, "push", "-q", "-f", gate.mirror().toString(), "HEAD:refs/porelo/incoming/t");
        }

        String base() {
            return org.fuin.porelo.app.model.TaskBase.reviewAgainst(
                    context,
                    org.fuin.porelo.app.model.GateSupport.byName(context, project),
                    "t",
                    gate);
        }

        // The review names its base as the commit it compared against, so a later move of the
        // branch cannot change what the full view shows.
        String capturedBase() {
            return java.util.Objects.requireNonNull(
                    gate.reviewBase(base()), "the base resolves in this repository");
        }

        String wholePatch() {
            return gate.rankedReview("t", base()).patch();
        }

        Map<String, Object> review(Map<String, Object> more) throws Exception {
            return call("Review", more);
        }

        Map<String, Object> page(Map<String, Object> more) throws Exception {
            // The base and the switch a small review was read with, unless a call names them.
            final Map<String, Object> asked = new java.util.LinkedHashMap<>(more);
            asked.putIfAbsent("against", capturedBase());
            asked.putIfAbsent("ignoreLineEndings", false);
            return call("ReviewPage", asked);
        }

        /** Several calls on one daemon, in order, each with the push's names and the commit. */
        List<Map<String, Object>> calls(List<Map.Entry<String, Map<String, Object>>> asked)
                throws Exception {
            final Path socket = dir.resolve("porelod.sock");
            final List<Map<String, Object>> answers = new ArrayList<>();
            try (DaemonSocket server = PoreloDaemon.serving(context, socket)) {
                final Thread thread = Thread.ofVirtual().start(server);
                try (DaemonClient client = new DaemonClient(socket)) {
                    String commit = "";
                    for (final Map.Entry<String, Map<String, Object>> one : asked) {
                        final Map<String, Object> parameters =
                                new java.util.LinkedHashMap<>(
                                        Map.of(
                                                "project",
                                                "default",
                                                "repository",
                                                "app",
                                                "name",
                                                "t"));
                        if ("ReviewPage".equals(one.getKey())) {
                            parameters.put("commit", commit);
                            parameters.put("ignoreLineEndings", false);
                        }
                        parameters.putAll(one.getValue());
                        final Map<String, Object> answer =
                                client.call(
                                        one.getKey(), parameters, java.time.Duration.ofMinutes(2));
                        if ("Review".equals(one.getKey())) {
                            commit = String.valueOf(answer.get("commit"));
                        }
                        answers.add(answer);
                    }
                } finally {
                    server.close();
                    thread.join(java.time.Duration.ofSeconds(5));
                }
            }
            return answers;
        }

        Map<String, Object> call(String method, Map<String, Object> more) throws Exception {
            final Map<String, Object> parameters =
                    new java.util.LinkedHashMap<>(
                            Map.of("project", "default", "repository", "app", "name", "t"));
            parameters.putAll(more);
            final Path socket = dir.resolve("porelod.sock");
            try (DaemonSocket server = PoreloDaemon.serving(context, socket)) {
                final Thread thread = Thread.ofVirtual().start(server);
                try (DaemonClient client = new DaemonClient(socket)) {
                    return client.call(method, parameters, java.time.Duration.ofMinutes(2));
                } finally {
                    server.close();
                    thread.join(java.time.Duration.ofSeconds(5));
                }
            }
        }
    }

    private Push push() throws Exception {
        return push("default");
    }

    private Push push(String named) throws Exception {
        final PoreloContext context = context();
        final Path checkout = Files.createDirectories(dir.resolve("app"));
        in(checkout, "init", "-q", "-b", "main");
        Files.writeString(checkout.resolve("README.md"), "app\n");
        in(checkout, "add", ".");
        in(checkout, "commit", "-q", "-m", "start");
        new org.fuin.porelo.app.account.DefaultProject(context)
                .add(checkout.toString(), "app", checkout.toString(), "");
        if (!"default".equals(named)) {
            // Its own file: the default project's is written anew at each reading.
            final Path file = context.paths().projects().defaultProjectFile(named);
            Files.createDirectories(file.getParent());
            Files.writeString(
                    file,
                    Files.readString(
                                            org.fuin.porelo.app.account.ProjectSource.require(
                                                    context, "default"))
                                    .replaceFirst(
                                            "(?m)^( *name: *)\"?default\"?$", "$1\"" + named + "\"")
                            + "\nmcp:\n  methods: [\"Review\"]\n  agents:\n    alpha:\n");
        }
        final org.fuin.porelo.core.project.Project project =
                org.fuin.porelo.app.model.GateSupport.byName(context, named);
        final org.fuin.porelo.gate.GitGate gate =
                org.fuin.porelo.app.model.GateSupport.gate(
                        context, project, project.repository("app"), null, null);
        gate.initialize();
        final Path work = dir.resolve("work");
        git.runOrFail(Command.of("git", "clone", "-q", gate.mirror().toString(), work.toString()));
        return new Push(context, named, gate, work);
    }

    private void in(Path where, String... arguments) {
        final List<String> all =
                new ArrayList<>(
                        List.of(
                                "git",
                                "-C",
                                where.toString(),
                                "-c",
                                "user.email=t@example.com",
                                "-c",
                                "user.name=T",
                                "-c",
                                "core.autocrlf=false"));
        all.addAll(List.of(arguments));
        git.runOrFail(
                new Command(
                        all,
                        null,
                        Map.of("GIT_CONFIG_GLOBAL", "/dev/null", "GIT_CONFIG_NOSYSTEM", "1"),
                        null));
    }

    private PoreloContext context() {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        final PoreloPaths paths = new PoreloPaths(xdg, dir.resolve("bin"));
        return new PoreloContext(routed(paths), paths, arguments -> 0)
                .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
    }

    /** The fake runner, except for the gate's own Git and what its mirror's HEAD names. */
    private CommandRunner routed(PoreloPaths paths) {
        final String mirrors = paths.xdg().data().resolve("mirrors") + "/";
        return command ->
                GitCalls.isGit(command)
                                && (command.arguments().contains("credential.helper=")
                                        || command.arguments().contains("symbolic-ref"))
                                && command.arguments().stream()
                                        .anyMatch(argument -> argument.startsWith(mirrors))
                        ? counted(command)
                        : runner.run(command);
    }

    private org.fuin.porelo.core.process.CommandResult counted(Command command) {
        if (command.arguments().contains("diff") && command.arguments().contains("--patch")) {
            patches.incrementAndGet();
        }
        return git.run(command);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<?, ?>> files(Map<String, Object> review) {
        return (List<Map<?, ?>>) review.get("files");
    }

    private static List<String> pathsOf(Map<String, Object> review) {
        return files(review).stream().map(file -> String.valueOf(file.get("path"))).toList();
    }

    private static List<String> strings(Object list) {
        return ((List<?>) list).stream().map(String::valueOf).toList();
    }

    /** The paths whose patch a diff holds, by their headers: the fixture's paths are plain. */
    private static List<String> shownPaths(String diff) {
        return diff.lines()
                .filter(line -> line.startsWith("diff --git a/"))
                .map(line -> line.substring(line.lastIndexOf(" b/") + 3))
                .toList();
    }

    /** What a reply takes on the wire, as the daemon frames it, without the NUL after it. */
    private static int bytes(Map<String, Object> reply) {
        return org.fuin.porelo.contracts.base.Json.write(Map.of("parameters", reply))
                .getBytes(java.nio.charset.StandardCharsets.UTF_8)
                .length;
    }
}
