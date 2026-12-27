package org.fuin.porelo.gate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/**
 * Tests that a task's ref at the gate holds only work its judge decided on, driving real git: a
 * gate that ends while it judges must leave nothing there that anyone would take as checked.
 */
class GateArrivalTest extends GitGateFixture {

    private static final String TASK = GitGate.INCOMING + "task-1";

    private final TaskToken token = TaskToken.mint();

    private final List<String> judged = new CopyOnWriteArrayList<>();

    @Test
    void whileAPushIsJudgedTheTasksRefStillHoldsOnlyWhatWasJudgedBefore() throws Exception {
        // Harm: a gate that ends here (killed, or out of memory) left unjudged work on the task's
        // ref, which a review showed, an approval accepted and the next push took as checked.
        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        final String first = pushed("first.txt");
        final String second = commitOnTop("second.txt");
        final CountDownLatch judging = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final ExecutorService pushes = Executors.newSingleThreadExecutor();
        try (GitHttpServer server =
                server().judging(
                                (old, commit) -> {
                                    judged.add(old + " " + commit);
                                    if (commit.equals(second)) {
                                        judging.countDown();
                                        try {
                                            release.await(30, TimeUnit.SECONDS);
                                        } catch (InterruptedException ex) {
                                            Thread.currentThread().interrupt();
                                        }
                                        return "commit " + commit + " is not signed";
                                    }
                                    return null;
                                })) {
            server.start();
            push(server, first);
            final Future<?> pushing = pushes.submit(() -> push(server, second));
            assertThat(judging.await(30, TimeUnit.SECONDS)).as("the judge was asked").isTrue();

            assertThat(gate.commitAt(TASK))
                    .as("what the task's ref holds while the second push is judged")
                    .isEqualTo(first);
            assertThat(gate.pending()).as("what waits for review").containsExactly("task-1");
            assertThat(gate.waiting("task-1")).extracting(GitGate.Waiting::commit).isEqualTo(first);

            release.countDown();
            assertThatThrownBy(() -> pushing.get(30, TimeUnit.SECONDS))
                    .hasMessageContaining("is not signed");
        } finally {
            release.countDown();
            pushes.shutdownNow();
        }
        assertThat(gate.commitAt(TASK)).as("after the refusal").isEqualTo(first);
        assertThat(gate.resolves(GitGate.ARRIVING + "task-1"))
                .as("nothing is left of the refused push")
                .isFalse();
    }

    @Test
    void aPushIsKnownToOthersUntilItsAnswerAndNoneIsTakenWhileAnotherKeepsTheGateFromIt()
            throws Exception {
        // Harm: the daemon ended the task and its gate under a push nothing showed yet.
        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        pushed("before.txt");
        final String first = commitOnTop("first.txt");
        final CountDownLatch judging = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final ExecutorService pushes = Executors.newSingleThreadExecutor();
        try (GitHttpServer server =
                server().judging(
                                (old, commit) -> {
                                    judging.countDown();
                                    try {
                                        release.await(30, TimeUnit.SECONDS);
                                    } catch (InterruptedException ex) {
                                        Thread.currentThread().interrupt();
                                    }
                                    return null;
                                })) {
            server.start();
            final Future<?> pushing = pushes.submit(() -> push(server, first));
            assertThat(judging.await(30, TimeUnit.SECONDS)).as("the judge was asked").isTrue();
            assertThat(PushesUnderWay.whileNone(mirror, TASK, () -> {}))
                    .as("while it is judged")
                    .isFalse();
            assertThat(PushesUnderWay.whileNone(mirror, GitGate.INCOMING + "task-2", () -> {}))
                    .as("another task's gate")
                    .isTrue();
            release.countDown();
            pushing.get(30, TimeUnit.SECONDS);
            assertThat(gate.commitAt(TASK)).isEqualTo(first);

            final String second = commitOnTop("second.txt");
            final List<Future<?>> waiting = new CopyOnWriteArrayList<>();
            assertThat(
                            PushesUnderWay.whileNone(
                                    mirror,
                                    TASK,
                                    () -> {
                                        waiting.add(pushes.submit(() -> push(server, second)));
                                        assertThatThrownBy(
                                                        () ->
                                                                waiting.getFirst()
                                                                        .get(2, TimeUnit.SECONDS))
                                                .isInstanceOf(
                                                        java.util.concurrent.TimeoutException
                                                                .class);
                                        assertThat(gate.commitAt(TASK)).isEqualTo(first);
                                    }))
                    .as("after its answer")
                    .isTrue();
            waiting.getFirst().get(30, TimeUnit.SECONDS);
            assertThat(gate.commitAt(TASK)).as("taken once it may be").isEqualTo(second);
        } finally {
            release.countDown();
            pushes.shutdownNow();
        }
    }

    @Test
    void aTasksRefThatMovesWhileAPushIsJudgedRefusesThePushAndKeepsWhatMovedIt() throws Exception {
        // Harm: an approval that took the task's ref while its next push was judged was undone,
        // and the push said it was taken while the gate kept none of it.
        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        final String first = pushed("first.txt");
        final String second = commitOnTop("second.txt");
        final CountDownLatch judging = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final List<String> taken = new CopyOnWriteArrayList<>();
        final ExecutorService pushes = Executors.newSingleThreadExecutor();
        try (GitHttpServer server =
                server().judging(
                                (old, commit) -> {
                                    if (commit.equals(second)) {
                                        judging.countDown();
                                        try {
                                            release.await(30, TimeUnit.SECONDS);
                                        } catch (InterruptedException ex) {
                                            Thread.currentThread().interrupt();
                                        }
                                    }
                                    return null;
                                })
                        .taking(taken::add)) {
            server.start();
            push(server, first);
            taken.clear();
            final Future<?> pushing = pushes.submit(() -> push(server, second));
            assertThat(judging.await(30, TimeUnit.SECONDS)).as("the judge was asked").isTrue();
            // What an approval does meanwhile: it takes the ref away.
            git(root, "--git-dir", mirror.toString(), "update-ref", "-d", TASK, first);

            release.countDown();
            assertThatThrownBy(() -> pushing.get(30, TimeUnit.SECONDS))
                    .hasMessageContaining("moved while this push was judged");
        } finally {
            release.countDown();
            pushes.shutdownNow();
        }
        assertThat(gate.resolves(TASK)).as("what the approval left").isFalse();
        assertThat(taken).as("nothing told as taken").isEmpty();
    }

    @Test
    void whatAnEndedGateLeftIsJudgedAgainByTheNextPushFromTheLastJudgedCommit() throws Exception {
        // Harm: the next push's judge was asked only from the unjudged commit onwards, and an
        // unsigned commit passed where commits must be signed.
        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        final String first = pushed("first.txt");
        final String left = commitOnTop("unsigned.txt");
        // What a gate that ended during the judgment of 'left' leaves in the mirror.
        git(work, "push", "-q", mirror.toString(), left + ":" + GitGate.ARRIVING + "task-1");
        final String next = commitOnTop("next.txt");
        try (GitHttpServer server = server().judging(this::accepting)) {
            server.start();
            git(work, "push", url(server), next + ":" + TASK);
        }
        assertThat(judged)
                .as("judged from the last judged commit")
                .containsExactly(first + " " + next);
        assertThat(gate.commitAt(TASK)).isEqualTo(next);
        assertThat(gate.resolves(GitGate.ARRIVING + "task-1")).isFalse();
    }

    @Test
    void anotherTasksArrivingWorkIsNeitherListedNorFetched() throws Exception {
        // Harm: an agent read another task's work that nobody had judged yet.
        gate(GateMode.GATEKEEPING, null);
        final String other = pushed("other.txt");
        git(root, "--git-dir", mirror.toString(), "update-ref", GitGate.ARRIVING + "task-2", other);
        git(root, "--git-dir", mirror.toString(), "update-ref", "-d", TASK);
        try (GitHttpServer server = server().judging(this::accepting)) {
            server.start();
            final String listed =
                    git(
                                    root,
                                    "-c",
                                    "http.extraHeader=Authorization: " + token.basicAuthorization(),
                                    "ls-remote",
                                    url(server))
                            .standardOutput();
            assertThat(listed).doesNotContain(GitGate.ARRIVING).doesNotContain(other);
            assertThatThrownBy(() -> git(work, "fetch", url(server), GitGate.ARRIVING + "task-2"))
                    .hasMessageContaining(GitGate.ARRIVING + "task-2");
        }
    }

    private String accepting(final String old, final String commit) {
        judged.add(old + " " + commit);
        return null;
    }

    private GitHttpServer server() {
        return new GitHttpServer(
                new InetSocketAddress(InetAddress.getLoopbackAddress(), 0),
                (from, here) -> true,
                mirror,
                token,
                new GitSubprocess(),
                TASK);
    }

    /** Pushes a first commit to the task's ref, past a judge that takes everything. */
    private String pushed(final String file) throws Exception {
        git(root, "init", "--quiet", work.toString());
        git(work, "config", "http.extraHeader", "Authorization: " + token.basicAuthorization());
        makeCommit(file, "written by the agent");
        final String head = git(work, "rev-parse", "HEAD").standardOutput().strip();
        try (GitHttpServer server = server().judging((old, commit) -> null)) {
            server.start();
            push(server, head);
        }
        return head;
    }

    private String commitOnTop(final String file) throws Exception {
        makeCommit(file, "more by the agent");
        return git(work, "rev-parse", "HEAD").standardOutput().strip();
    }

    private Object push(final GitHttpServer server, final String commit) {
        return git(work, "push", url(server), commit + ":" + TASK);
    }
}
