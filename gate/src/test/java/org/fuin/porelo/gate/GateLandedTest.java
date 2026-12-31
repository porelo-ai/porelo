package org.fuin.porelo.gate;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A task started to read another task's work is shown that work once it landed, read only, and
 * nothing of any other task: a reader polled for half an hour for a branch the gate hid from it.
 */
class GateLandedTest {

    @TempDir Path dir;
    private final CommandRunner runner = new ProcessCommandRunner();
    private Path upstream;
    private Path work;
    private Path mirror;
    private String landed;
    private String held;

    @BeforeEach
    void oneTaskApprovedAndAnotherStillWaiting() {
        upstream = dir.resolve("upstream.git");
        work = dir.resolve("work");
        mirror = dir.resolve("mirror.git");
        git(dir, "init", "--bare", "-q", "-b", "main", upstream.toString());
        git(dir, "clone", "-q", upstream.toString(), work.toString());
        git(work, "config", "user.name", "Developer");
        git(work, "config", "user.email", "developer@example.org");
        git(work, "commit", "--allow-empty", "-q", "-m", "base");
        git(work, "push", "-q", "origin", "main");
        gate().initialize();
        git(work, "commit", "--allow-empty", "-q", "-m", "the builder's reviewed work");
        landed = git(work, "rev-parse", "HEAD");
        waiting("foo-1", landed);
        gate().approve("foo-1", "porelo/foo-1", landed);
        git(work, "commit", "--allow-empty", "-q", "-m", "work still at the gate");
        held = git(work, "rev-parse", "HEAD");
        waiting("foo-10", held);
    }

    @Test
    void aReaderNamingTheBuilderIsShownItsLandedWorkUnderTheBranchItLandedOn() {
        assertThat(advertised("reader", List.of("foo-1")))
                .as("the reader lists the builder's work, as git ls-remote would")
                .containsEntry(GitGate.LANDED + "foo-1/porelo/foo-1", landed);
    }

    @Test
    void aTaskThatNamesNoBuilderSeesNothingOfItsWork() {
        assertThat(advertised("other", List.of()).keySet())
                .as("no task sees another's work unless it was started to read it")
                .noneMatch(ref -> ref.startsWith(GitGate.LANDED))
                .noneMatch(ref -> ref.startsWith("refs/heads/porelo/"));
    }

    @Test
    void workStillWaitingAtTheGateIsShownToNoReader() {
        assertThat(advertised("reader", List.of("foo-1", "foo-10")).keySet())
                .as("unreviewed work is never handed on, even to a reader that names its task")
                .noneMatch(ref -> ref.startsWith(GitGate.LANDED + "foo-10/"))
                .noneMatch(ref -> ref.equals(GitGate.INCOMING + "foo-10"));
    }

    @Test
    void namingOneTaskRevealsNoTaskWhoseNameItBegins() {
        new GitGate(runner, mirror, GateMode.GATEKEEPING, upstream.toString())
                .recordLanded("foo-10", "porelo/foo-10", landed);

        assertThat(advertised("reader", List.of("foo-1")).keySet())
                .as("git matches at a component boundary: foo-1 is not foo-10")
                .noneMatch(ref -> ref.startsWith(GitGate.LANDED + "foo-10/"));
    }

    @Test
    void aNameThatIsNoTasksNameRevealsNothing() {
        new GitGate(runner, mirror, GateMode.GATEKEEPING, upstream.toString())
                .recordLanded("foo-10", "porelo/foo-10", landed);

        assertThat(advertised("reader", List.of("", "foo-1/../foo-10", "foo-10/porelo")).keySet())
                .as("only a task's plain name unhides, and only its own work")
                .noneMatch(ref -> ref.startsWith(GitGate.LANDED));
    }

    @Test
    void theGateSaysWhereATasksWorkLanded() {
        assertThat(gate().landed("foo-1"))
                .as("the branch and the commit, for the task's row")
                .containsExactly(new GitGate.Landed("porelo/foo-1", landed));
        assertThat(gate().landed("foo-10")).as("nothing while it waits").isEmpty();
    }

    @Test
    void aFleetViewReadsWhereWorkLandedFromTheMirrorsFilesLooseOrPacked() {
        assertThat(GitGate.landedIn(mirror, "foo-1"))
                .as("loose, as the gate wrote it")
                .containsExactly(new GitGate.Landed("porelo/foo-1", landed));
        git(mirror, "pack-refs", "--all");
        assertThat(GitGate.landedIn(mirror, "foo-1"))
                .as("packed, as git gc leaves it")
                .containsExactly(new GitGate.Landed("porelo/foo-1", landed));
        assertThat(GitGate.landedIn(mirror, "foo-10")).as("nothing while it waits").isEmpty();
        assertThat(GitGate.landedIn(mirror, "../foo-1")).as("no path out").isEmpty();
        assertThat(GitGate.landedIn(dir.resolve("none.git"), "foo-1")).as("no mirror").isEmpty();
    }

    @Test
    void landedWorkOutlivesItsTasksRemovalUntilANewTaskTakesTheName() {
        gate().forget("foo-1");

        assertThat(GitGate.landedIn(mirror, "foo-1"))
                .as("a removed task's landed work is still there to start on")
                .containsExactly(new GitGate.Landed("porelo/foo-1", landed));
        assertThat(base("by-name", "foo-1", null, null).commit())
                .as("a start naming only the task")
                .isEqualTo(landed);
        assertThat(base("by-commit", "foo-1", "porelo/foo-1", landed).commit())
                .as("a start pinning its commit")
                .isEqualTo(landed);
        gate().keepBase("by-name", landed);

        gate().forgetLanded("foo-1");

        refused(() -> base("later", "foo-1", null, null), false, "landed nothing");
        assertThat(git(mirror, "rev-parse", GitGate.BASE + "by-name"))
                .as("a task that started on it keeps its base")
                .isEqualTo(landed);
    }

    @Test
    void aWaitingPushIsNeverABase() {
        refused(() -> base("next", "foo-10", null, null), false, "landed nothing");
        refused(() -> base("next", "foo-10", null, held), false, "landed nothing");
    }

    @Test
    void landedWorkThatIsAnotherCommitByNowIsRefused() {
        gate().recordLanded("foo-1", "porelo/foo-1", held);

        refused(() -> base("next", "foo-1", null, landed), true, held);
    }

    @Test
    void landedWorkOnSeveralBranchesNeedsTheOneNamed() {
        gate().recordLanded("foo-1", "second", held);

        refused(() -> base("next", "foo-1", null, null), false, "porelo/foo-1, second");
        refused(() -> base("next", "foo-1", "third", null), false, "'third'");
        assertThat(base("next", "foo-1", "second", null))
                .isEqualTo(new GitGate.Landed("second", held));
    }

    @Test
    void aTaskStartsNeitherOnItsOwnWorkNorOnWorkOfAnotherRepository() {
        refused(() -> base("foo-1", "foo-1", null, null), false, "its own work");
        // Each repository of each project has a mirror of its own.
        final Path other = dir.resolve("other.git");
        git(dir, "clone", "-q", "--mirror", upstream.toString(), other.toString());
        refused(
                () -> GitGate.landedBase(other, "next", "foo-1", null, null),
                false,
                "landed nothing in this repository");
    }

    // Unsaid, an agent builds on work that lacks what main gained, and nobody knows.
    @Test
    void landedWorkSaysHowManyCommitsOfTheUpstreamsMainItLacks() {
        final GitGate gate = new GitGate(runner, mirror, GateMode.GATEKEEPING, upstream.toString());
        assertThat(gate.refresh()).isEmpty();
        assertThat(gate.behind(landed)).isEqualTo(new GitGate.Behind(0, null));

        git(work, "checkout", "-q", "-B", "main", "origin/main");
        git(work, "commit", "--allow-empty", "-q", "-m", "main moved");
        git(work, "commit", "--allow-empty", "-q", "-m", "and again");
        git(work, "push", "-q", "origin", "main");

        assertThat(gate.refresh()).isEmpty();
        assertThat(gate.behind(landed)).isEqualTo(new GitGate.Behind(2, null));
    }

    // A number from an older copy would say "nothing missing" when nobody looked.
    @Test
    void anUpstreamThatWasNotAskedGivesNoNumber() throws Exception {
        final GitGate offline = new GitGate(runner, mirror, GateMode.OFFLINE, upstream.toString());
        offline.refresh();
        assertThat(offline.behind(landed).commits()).isNull();
        assertThat(offline.behind(landed).why()).contains("offline");

        final GitGate gone = new GitGate(runner, mirror, GateMode.GATEKEEPING, upstream.toString());
        java.nio.file.Files.move(upstream, dir.resolve("moved.git"));
        assertThat(gone.refresh()).isNotEmpty();
        assertThat(gone.behind(landed).commits()).isNull();
        assertThat(gone.behind(landed).why()).contains("could not be asked");
    }

    // Harm: an address with a credential in it, or the upstream's own text, reaches the caller.
    @Test
    void whyTheCountIsNotKnownNeverHoldsWhatTheCommandOrTheUpstreamSaid() {
        final String secret = upstream + "-marker";
        final CommandRunner failing =
                command -> {
                    if (command.arguments().contains("fetch")) {
                        return new org.fuin.porelo.core.process.CommandResult(
                                command, 128, "", "fatal: marker " + secret);
                    }
                    return runner.run(command);
                };
        final GitGate gate = new GitGate(failing, mirror, GateMode.GATEKEEPING, secret);
        assertThat(gate.refresh()).as("the fetch failed").isNotEmpty();
        assertThat(gate.behind(landed).why()).isEqualTo("the upstream could not be asked");

        final GitGate whole =
                new GitGate(runner, mirror, GateMode.GATEKEEPING, upstream.toString());
        whole.refresh();
        assertThat(whole.behind("1".repeat(40)).why())
                .isEqualTo("the main branch could not be compared");
    }

    // Harm: "0 behind", counted against a main the upstream already said it left.
    @Test
    void aMainThatMovedBetweenTheQuestionAndTheFetchGivesNoNumber() {
        git(work, "checkout", "-q", "-B", "main", "origin/main");
        git(work, "commit", "--allow-empty", "-q", "-m", "main moved");
        git(work, "push", "-q", "origin", "main");
        git(work, "commit", "--allow-empty", "-q", "-m", "main moved again");
        final CommandRunner racing =
                command -> {
                    if (command.arguments().contains("fetch")) {
                        git(work, "push", "-q", "origin", "main");
                    }
                    return runner.run(command);
                };
        final GitGate gate = new GitGate(racing, mirror, GateMode.GATEKEEPING, upstream.toString());

        assertThat(gate.refresh()).isEmpty();
        assertThat(gate.behind(landed))
                .isEqualTo(
                        new GitGate.Behind(
                                null, "the upstream's main branch moved while it was asked"));
        assertThat(gate.refresh()).isEmpty();
        assertThat(gate.behind(landed)).isEqualTo(new GitGate.Behind(2, null));
    }

    @Test
    void whatTheGateAcceptedIsHiddenFromEveryTaskAndNoPushWritesIt() throws Exception {
        // Harm: a task marks its own unsigned work as accepted.
        assertThat(advertised("reader", List.of("foo-1")).keySet())
                .as("it may be work of any task")
                .noneMatch(ref -> ref.startsWith(GitGate.ACCEPTED));
        final String mark = GitGate.ACCEPTED + held;
        final TaskToken token = TaskToken.mint();
        final GitHttpServer server =
                new GitHttpServer(
                        new InetSocketAddress(InetAddress.getLoopbackAddress(), 0),
                        (from, here) -> true,
                        mirror,
                        token,
                        new GitSubprocess(),
                        GitGate.INCOMING + "foo-10");
        server.start();
        try (server) {
            final String url =
                    "http://"
                            + InetAddress.getLoopbackAddress().getHostAddress()
                            + ":"
                            + server.port()
                            + "/mirror.git";
            assertThat(receive(url, token, "0".repeat(40), held, mark)).contains("ng " + mark);
        }
        assertThat(gate().accepted(held)).isFalse();
    }

    @Test
    void onlyTheVeryCommitIsAcceptedOrOneOnTheMainBranch() {
        assertThat(gate().accepted(landed)).as("a person approved it").isTrue();
        assertThat(gate().accepted(held)).as("what follows it was not").isFalse();
        assertThat(gate().accepted(git(work, "rev-parse", "origin/main"))).as("main").isTrue();
        gate().recordAccepted(held);
        assertThat(gate().accepted(held)).isTrue();
    }

    @Test
    void anApprovalOfWorkOnAnUnacceptedBaseDoesNotAcceptThatBase() {
        // Harm: a certified task that reads the approved work leaves the base, which no judge and
        // no person ever took, out of its own signature check.
        final GitGate gate = gate();
        final String onHeld = workOn(held);
        for (final String name : List.of("next", "next" + GitGate.RESCUED)) {
            gate.keepBase("next", held);
            waiting(name, onHeld);
            gate.approve(name, "porelo/" + name, onHeld);
            assertThat(gate.accepted(onHeld)).as(name).isFalse();
            assertThat(gate.accepted(held)).as(name).isFalse();
        }

        gate.recordAccepted(held);
        waiting("next", onHeld);
        gate.approve("next", "porelo/next-2", onHeld);
        assertThat(gate.accepted(onHeld)).as("on a base somebody accepted").isTrue();
    }

    @Test
    void whatTheJudgeAcceptedIsAcceptedWithItsBase() {
        // The judge of a certified task checked an unaccepted base itself.
        gate().keepBase("next", held);
        final String onHeld = workOn(held);
        waiting("next", onHeld);

        gate().recordAccepted("next", onHeld);

        assertThat(gate().accepted(onHeld)).isTrue();
    }

    @Test
    void removingATaskNamedLikeARescueLeavesAnotherTasksRescuedWork() {
        // Harm: work that waits for a person goes with a task that never made it.
        waiting("fix" + GitGate.RESCUED, held);

        gate().forget("fix" + GitGate.RESCUED);

        assertThat(gate().commitAt(GitGate.RESCUES + "fix")).isEqualTo(held);
    }

    private String workOn(final String base) {
        git(work, "checkout", "-q", "--detach", base);
        git(work, "commit", "--allow-empty", "-q", "-m", "work on a base");
        return git(work, "rev-parse", "HEAD");
    }

    @Test
    void aLookupGitCannotAnswerIsNoAnswer() {
        // Harm: a git that failed is read as an answer.
        final GitGate gate =
                new GitGate(
                        command ->
                                command.arguments().contains("rev-list")
                                        ? new org.fuin.porelo.core.process.CommandResult(
                                                command, 128, "", "fatal")
                                        : runner.run(command),
                        mirror,
                        GateMode.GATEKEEPING,
                        upstream.toString());

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> gate.accepted(held))
                .isInstanceOf(GateException.class);
    }

    @Test
    void aBaseIsTakenBackOnlyWhileItIsTheOneItsStartKept() {
        gate().keepBase("next", held);
        gate().takeBackBase("next", landed);
        assertThat(git(mirror, "rev-parse", GitGate.BASE + "next")).isEqualTo(held);

        gate().takeBackBase("next", held);
        assertThat(gate().baseRef("next")).isNull();
        gate().takeBackBase("next", held);
    }

    @Test
    void aBaseIsShownToItsOwnTaskAlone() {
        gate().keepBase("next-1", landed);

        assertThat(advertised("next-1", List.of())).containsEntry(GitGate.BASE + "next-1", landed);
        for (final String other : List.of("next", "next-10", "foo-1")) {
            assertThat(advertised(other, List.of("foo-1", "next-1")).keySet())
                    .as("%s, even when it names the task", other)
                    .noneMatch(ref -> ref.startsWith(GitGate.BASE));
        }
    }

    @Test
    void aTasksPushThatWritesOrDeletesItsBaseIsRefused() throws Exception {
        // Its review and its signature check would otherwise compare with what it chose itself.
        gate().keepBase("foo-10", landed);
        final String base = GitGate.BASE + "foo-10";
        final TaskToken token = TaskToken.mint();
        final GitHttpServer server =
                new GitHttpServer(
                        new InetSocketAddress(InetAddress.getLoopbackAddress(), 0),
                        (from, here) -> true,
                        mirror,
                        token,
                        new GitSubprocess(),
                        GitGate.INCOMING + "foo-10");
        server.start();
        try (server) {
            final String url =
                    "http://"
                            + InetAddress.getLoopbackAddress().getHostAddress()
                            + ":"
                            + server.port()
                            + "/mirror.git";
            assertThat(receive(url, token, landed, held, base)).contains("ng " + base);
            assertThat(receive(url, token, landed, "0".repeat(40), base)).contains("ng " + base);
        }

        assertThat(git(mirror, "rev-parse", base)).isEqualTo(landed);
    }

    @Test
    void aRemovedTasksBaseStaysWhileItsWorkWaitsForReview() {
        gate().keepBase("foo-10", landed);
        gate().keepBase("done", landed);

        gate().releaseBase("foo-10");
        gate().releaseBase("done");

        assertThat(gate().baseRef("foo-10"))
                .as("its review still compares against it")
                .isEqualTo(GitGate.BASE + "foo-10");
        assertThat(gate().baseRef("done")).as("nothing of it waits").isNull();
        git(mirror, "update-ref", "-d", GitGate.INCOMING + "foo-10");
        gate().releaseBase("foo-10");
        assertThat(gate().baseRef("foo-10")).isNull();
    }

    private static void refused(
            final org.assertj.core.api.ThrowableAssert.ThrowingCallable start,
            final boolean moved,
            final String says) {
        org.assertj.core.api.Assertions.assertThatThrownBy(start)
                .hasMessageContaining(says)
                .isInstanceOfSatisfying(
                        LandedBaseRefused.class,
                        refused -> assertThat(refused.moved()).isEqualTo(moved));
    }

    @Test
    void forgettingWhereATaskLandedKeepsItsWaitingWorkAndEveryOtherTasks() {
        // A new task of an earlier one's name: in a guarded project the earlier one's ref may hold
        // work nobody reviewed yet, and only where it landed is no longer the name's.
        waiting("foo-1", held);
        gate().recordLanded("foo-10", "porelo/foo-10", landed);

        gate().forgetLanded("foo-1");

        assertThat(GitGate.landedIn(mirror, "foo-1"))
                .as("the new task of the name has landed nothing")
                .isEmpty();
        assertThat(gate().resolves(GitGate.INCOMING + "foo-1"))
                .as("work waiting at the gate under the name is never lost")
                .isTrue();
        assertThat(GitGate.landedIn(mirror, "foo-10"))
                .as("foo-1 is not foo-10")
                .containsExactly(new GitGate.Landed("porelo/foo-10", landed));
    }

    @Test
    void aReadersPushThatCreatesUpdatesOrDeletesTheWorkItReadsIsRefused() throws Exception {
        // A reader rewriting what a person reviewed would hand every later reader other work.
        final String landedRef = GitGate.LANDED + "foo-1/porelo/foo-1";
        // Its work landed on a second branch too, so the delete does not hang on the update.
        final String secondRef = GitGate.LANDED + "foo-1/second";
        gate().recordLanded("foo-1", "second", landed);
        final TaskToken token = TaskToken.mint();
        final GitHttpServer server =
                new GitHttpServer(
                                new InetSocketAddress(InetAddress.getLoopbackAddress(), 0),
                                (from, here) -> true,
                                mirror,
                                token,
                                new GitSubprocess(),
                                GitGate.INCOMING + "reader")
                        .reading(List.of("foo-1"));
        server.start();
        try (server) {
            final String url =
                    "http://"
                            + InetAddress.getLoopbackAddress().getHostAddress()
                            + ":"
                            + server.port()
                            + "/mirror.git";
            git(work, "config", "http.extraHeader", "Authorization: " + token.basicAuthorization());
            git(work, "commit", "--allow-empty", "-q", "-m", "the reader's rewrite");

            final org.assertj.core.api.SoftAssertions softly =
                    new org.assertj.core.api.SoftAssertions();
            softly.assertThatThrownBy(
                            () ->
                                    git(
                                            work,
                                            "push",
                                            url,
                                            "HEAD:" + GitGate.LANDED + "foo-1/porelo/other"))
                    .as("a new ref beside the work it reads, pushed by git")
                    .hasMessageContaining("rejected");
            // git sends no update or delete of a ref its push was not shown, so these are sent as
            // a client that knows the ref would send them; the new commit is one the mirror holds.
            softly.assertThat(receive(url, token, landed, held, landedRef))
                    .as("the work it reads, replaced")
                    .contains("ng " + landedRef);
            softly.assertThat(receive(url, token, landed, "0".repeat(40), secondRef))
                    .as("the work it reads, deleted")
                    .contains("ng " + secondRef);
            softly.assertAll();
        }

        assertThat(GitGate.landedIn(mirror, "foo-1"))
                .as("what the reader reads is what was reviewed, and nothing beside it")
                .containsExactly(
                        new GitGate.Landed("porelo/foo-1", landed),
                        new GitGate.Landed("second", landed));
    }

    @Test
    void onlyWhatReceivePackWroteIsJudgedAndAJudgeThatFailsRefuses() throws Exception {
        // A task's own client sends these: a command receive-pack refused moved nothing, and its
        // words must reach no judge, no put-back and no upstream.
        final String ref = GitGate.INCOMING + "foo-10";
        final List<String> judged = new ArrayList<>();
        final boolean[] failing = {false};
        final TaskToken token = TaskToken.mint();
        final GitHttpServer server =
                new GitHttpServer(
                                new InetSocketAddress(InetAddress.getLoopbackAddress(), 0),
                                (from, here) -> true,
                                mirror,
                                token,
                                new GitSubprocess(),
                                ref)
                        .judging(
                                (old, commit) -> {
                                    judged.add(old + " " + commit);
                                    if (failing[0]) {
                                        throw new java.io.IOException("git log exited 128");
                                    }
                                    return null;
                                });
        server.start();
        try (server) {
            final String url =
                    "http://"
                            + InetAddress.getLoopbackAddress().getHostAddress()
                            + ":"
                            + server.port()
                            + "/mirror.git";

            receive(url, token, landed, landed, ref);
            assertThat(judged).as("a stale command receive-pack refused").isEmpty();
            receive(url, token, landed, "--no-deref", ref);
            assertThat(judged).as("a command whose side is no object name").isEmpty();
            assertThat(git(mirror, "rev-parse", ref)).as("the ref did not move").isEqualTo(held);

            failing[0] = true;
            assertThat(receive(url, token, held, landed, ref))
                    .as("not judged is not taken")
                    .contains("could not be judged");
            assertThat(judged).as("this one was written, and asked").hasSize(1);
        }
        assertThat(git(mirror, "rev-parse", ref)).as("the ref went back").isEqualTo(held);
    }

    @Test
    void aPushCommandWhoseSidesAreNoObjectNamesIsRefusedBeforeGitSeesThem() {
        // Each side reaches git's arguments when the push is judged or put back.
        for (final String command :
                List.of(
                        held + " --no-deref " + GitGate.INCOMING + "foo-10",
                        "-d " + held + " " + GitGate.INCOMING + "foo-10",
                        held.toUpperCase(java.util.Locale.ROOT) + " " + held + " refs/x")) {
            final byte[] request = (pkt(command + "\n") + "0000").getBytes(StandardCharsets.UTF_8);
            org.assertj.core.api.Assertions.assertThatThrownBy(
                            () -> GitHttpServer.commands(request))
                    .as(command)
                    .isInstanceOf(GateException.class);
        }
        assertThat(
                        GitHttpServer.commands(
                                (pkt(held + " " + landed + " refs/x\n") + "0000")
                                        .getBytes(StandardCharsets.UTF_8)))
                .as("a command git sends")
                .hasSize(1);
    }

    /** Sends one receive-pack command as git would, with an empty pack unless it deletes. */
    private static String receive(String url, TaskToken token, String old, String now, String ref)
            throws Exception {
        final java.io.ByteArrayOutputStream body = new java.io.ByteArrayOutputStream();
        body.writeBytes(
                (pkt(old + " " + now + " " + ref + "\0report-status delete-refs\n") + "0000")
                        .getBytes(StandardCharsets.UTF_8));
        if (!now.equals("0".repeat(40))) {
            final byte[] header = {'P', 'A', 'C', 'K', 0, 0, 0, 2, 0, 0, 0, 0};
            body.writeBytes(header);
            body.writeBytes(java.security.MessageDigest.getInstance("SHA-1").digest(header));
        }
        return HttpClient.newHttpClient()
                .send(
                        HttpRequest.newBuilder(URI.create(url + "/git-receive-pack"))
                                .header("Authorization", token.basicAuthorization())
                                .header("Content-Type", "application/x-git-receive-pack-request")
                                .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray()))
                                .build(),
                        HttpResponse.BodyHandlers.ofString())
                .body();
    }

    private static String pkt(final String payload) {
        return String.format("%04x", payload.getBytes(StandardCharsets.UTF_8).length + 4) + payload;
    }

    private Map<String, String> advertised(String task, List<String> reads) {
        final List<String> command = new ArrayList<>(List.of("git"));
        command.addAll(
                GitHttpServer.hidingOthers(
                        GitGate.INCOMING + task,
                        reads,
                        "upload-pack",
                        "--stateless-rpc",
                        "--advertise-refs",
                        mirror.toString()));
        final Map<String, String> refs = new java.util.LinkedHashMap<>();
        for (final String line :
                runner.runOrFail(Command.of(command)).standardOutput().split("\n")) {
            // pkt-line: four hex digits of length, then "<commit> <ref>", capabilities after a NUL.
            if (line.length() > 4 + 41) {
                final String body = line.substring(4).split("\0")[0].strip();
                final int space = body.indexOf(' ');
                if (space == 40) {
                    refs.put(body.substring(space + 1), body.substring(0, space));
                }
            }
        }
        return refs;
    }

    private GitGate.Landed base(
            final String task, final String from, final String branch, final String commit) {
        return GitGate.landedBase(mirror, task, from, branch, commit);
    }

    private GitGate gate() {
        return new GitGate(runner, mirror, GateMode.GATEKEEPING, upstream.toString());
    }

    private void waiting(String task, String commit) {
        git(work, "push", "-q", "--force", mirror.toString(), commit + ":" + GitGate.refOf(task));
    }

    private String git(Path in, String... args) {
        final List<String> all = new ArrayList<>(List.of("git", "-C", in.toString()));
        all.addAll(List.of(args));
        return runner.runOrFail(Command.of(all)).standardOutput().strip();
    }
}
