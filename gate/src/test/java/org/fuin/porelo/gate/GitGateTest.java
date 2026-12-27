package org.fuin.porelo.gate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.junit.jupiter.api.Test;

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
class GitGateTest extends GitGateFixture {

    @Test
    void aTaskMayPushToItsOwnRefAndToNothingElseInTheMirror() throws IOException {

        // Measured on 2026-09-29: a plain push landed in the mirror's refs/heads, which is the
        // history the next task clones from and the base every review compares against.
        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        final TaskToken token = TaskToken.mint();
        final GitHttpServer server =
                new GitHttpServer(
                        new InetSocketAddress(InetAddress.getLoopbackAddress(), 0),
                        (from, here) -> true,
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
            // an agent as "an authentication problem on the git server", and it gave up (measured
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
            // Its rescue, apart from every task's ref: pushed through this same gate when the task
            // is removed with
            // work it never handed back. Refused until 2026-09-30, so every rescue failed.
            git(work, "push", url(server), "HEAD:" + GitGate.RESCUES + "task-1");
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
    void anotherAccountWithTheTasksTokenFetchesAndPushesNothing() throws Exception {
        // Harm: a program of another account that got the token reads the task's work, or hands in
        // its own as the task's.
        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        final TaskToken token = TaskToken.mint();
        final String own = GitGate.INCOMING + "task-1";
        final AtomicBoolean another = new AtomicBoolean(true);
        try (GitHttpServer server =
                new GitHttpServer(
                        new InetSocketAddress(InetAddress.getLoopbackAddress(), 0),
                        (from, here) -> !another.get(),
                        mirror,
                        token,
                        new GitSubprocess(),
                        own)) {
            server.start();
            git(root, "init", work.toString());
            git(work, "config", "http.extraHeader", "Authorization: " + token.basicAuthorization());
            makeCommit("agent.txt", "written by the agent");

            assertThatThrownBy(() -> git(work, "ls-remote", url(server)))
                    .as("a fetch")
                    .isInstanceOf(RuntimeException.class);
            assertThatThrownBy(() -> git(work, "push", url(server), "HEAD:" + own))
                    .as("a push")
                    .isInstanceOf(RuntimeException.class);
            assertThat(gate.resolves(own)).as("whether the push arrived").isFalse();

            another.set(false);
            git(work, "push", url(server), "HEAD:" + own);
            assertThat(gate.resolves(own)).as("this account's push").isTrue();
        }
    }

    @Test
    void aCallerIsCheckedBeforeItTakesAPlaceAndBeforeItsToken() throws Exception {
        // Harm: another account keeps the task from its gate by asking it for more than it serves.
        final TaskToken token = TaskToken.mint();
        final Set<Integer> others = ConcurrentHashMap.newKeySet();
        final CountDownLatch checked = new CountDownLatch(GitHttpServer.AT_ONCE + 1);
        final CountDownLatch goOn = new CountDownLatch(1);
        final List<Socket> asking = new ArrayList<>();
        try (GitHttpServer server =
                new GitHttpServer(
                        new InetSocketAddress(InetAddress.getLoopbackAddress(), 0),
                        (from, here) -> {
                            if (!others.contains(from.getPort())) {
                                return true;
                            }
                            checked.countDown();
                            try {
                                goOn.await();
                            } catch (final InterruptedException ex) {
                                Thread.currentThread().interrupt();
                            }
                            return false;
                        },
                        mirror,
                        token,
                        (arguments, input) -> new byte[0])) {
            server.start();
            for (int i = 0; i < GitHttpServer.AT_ONCE + 1; i++) {
                final Socket other = new Socket();
                asking.add(other);
                other.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
                others.add(other.getLocalPort());
                asked(other, server, null);
            }
            assertThat(checked.await(30, TimeUnit.SECONDS)).as("all of them ask").isTrue();

            try (Socket own = new Socket()) {
                asked(own, server, token);
                assertThat(read(own)).as("this account's request").startsWith("HTTP/1.1 200");
            }
            goOn.countDown();

            for (final Socket each : asking) {
                assertThat(read(each)).as("neither 503 nor 401").isEmpty();
            }
        } finally {
            goOn.countDown();
            for (final Socket each : asking) {
                each.close();
            }
        }
    }

    /** Asks for the gate's refs, with a token or none. */
    private static void asked(
            final Socket client, final GitHttpServer server, final TaskToken token)
            throws IOException {
        client.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), server.port()));
        client.setSoTimeout(30_000);
        client.getOutputStream()
                .write(
                        ("GET /mirror.git/info/refs?service=git-upload-pack HTTP/1.1\r\nHost: gate"
                                        + "\r\nConnection: close\r\n"
                                        + (token == null
                                                ? ""
                                                : "Authorization: "
                                                        + token.basicAuthorization()
                                                        + "\r\n")
                                        + "\r\n")
                                .getBytes(StandardCharsets.US_ASCII));
    }

    /** Reads an answer to its end; a connection closed without one reads empty. */
    private static String read(final Socket client) throws IOException {
        try {
            return new String(client.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        } catch (final SocketException ex) {
            return "";
        }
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
                                (from, here) -> true,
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
                                (from, here) -> true,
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
                        (from, here) -> true,
                        mirror,
                        token,
                        new GitSubprocess(),
                        GitGate.INCOMING + "task-1")) {
            // Judges every commit from the old side onwards, as the signature and trailer judges
            // walk: refused wherever the refused commit is among them.
            server.judging(
                    (old, commit) -> {
                        if (!commit.equals(refused)) {
                            secondJudged.countDown();
                            final String walked =
                                    git(
                                                    root,
                                                    "--git-dir",
                                                    mirror.toString(),
                                                    "rev-list",
                                                    commit,
                                                    SignedArrivals.ZERO.equals(old)
                                                            ? "--not"
                                                            : "^" + old)
                                            .standardOutput();
                            return walked.contains(refused)
                                    ? "commit " + refused + " is refused"
                                    : null;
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
        assertThat(gate.taken("bugfix/porelo/other", true)).as("gone on from").isNull();
        assertThat(gate.taken("bugfix/porelo/new")).isNull();

        final GitGate wide =
                gate(GateMode.ONLINE, upstream.toString())
                        .taskBranches(
                                new org.fuin.porelo.core.project.BranchScheme("{task}", ".+"));
        assertThat(wide.taken("new")).contains("default branch 'main'");
        assertThat(wide.taken("new", true)).contains("default branch 'main'");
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
                        (from, here) -> true,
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
}
