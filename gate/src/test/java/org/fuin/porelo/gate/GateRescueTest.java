package org.fuin.porelo.gate;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;

/**
 * Tests that work rescued from a task waits where no task's ref reaches it, driving real git:
 * nobody judged its signatures, so no task may push onto it or take it for its own.
 */
class GateRescueTest extends GitGateFixture {

    private final TaskToken token = TaskToken.mint();

    private final List<String> judged = new CopyOnWriteArrayList<>();

    @Test
    void aTaskNamedLikeARescuePushesToItsOwnRefAndNeverOntoThatTasksRescuedWork() throws Exception {
        // Harm: a task named fix-rescued pushed onto fix's rescued work, had its push judged
        // from that unjudged commit, and could replace or remove it.
        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        git(root, "init", "--quiet", work.toString());
        git(work, "config", "http.extraHeader", "Authorization: " + token.basicAuthorization());
        makeCommit("rescued.txt", "left in fix's container");
        final String rescued = head();
        try (GitHttpServer fix = server("fix")) {
            fix.start();
            git(work, "push", url(fix), "HEAD:" + GitGate.RESCUES + "fix");
        }
        makeCommit("own.txt", "the other task's own work");
        final String own = head();

        try (GitHttpServer named = server("fix" + GitGate.RESCUED)) {
            named.start();
            git(work, "push", url(named), "HEAD:" + GitGate.INCOMING + "fix" + GitGate.RESCUED);
        }

        assertThat(judged)
                .as("judged as a first push, never from the rescued work")
                .containsExactly(SignedArrivals.ZERO + " " + own);
        assertThat(gate.commitAt(GitGate.RESCUES + "fix")).as("fix's rescue").isEqualTo(rescued);
        assertThat(gate.waiting("fix" + GitGate.RESCUED))
                .as("what a person reviews as fix-rescued")
                .extracting(GitGate.Waiting::commit)
                .isEqualTo(rescued);
        assertThat(gate.pending())
                .as("the task named like a rescue is not listed as that rescue")
                .containsExactly("fix" + GitGate.RESCUED);
    }

    @Test
    void anotherTaskNeitherListsNorFetchesRescuedWork() throws Exception {
        // Harm: an agent read work rescued from another task, which nobody had seen.
        gate(GateMode.GATEKEEPING, null);
        git(root, "init", "--quiet", work.toString());
        makeCommit("rescued.txt", "left in fix's container");
        final String rescued = head();
        git(work, "push", "-q", mirror.toString(), "HEAD:" + GitGate.RESCUES + "fix");

        try (GitHttpServer other = server("other")) {
            other.start();
            final String listed =
                    git(
                                    root,
                                    "-c",
                                    "http.extraHeader=Authorization: " + token.basicAuthorization(),
                                    "ls-remote",
                                    url(other))
                            .standardOutput();
            assertThat(listed).doesNotContain(GitGate.RESCUES).doesNotContain(rescued);
        }
    }

    private GitHttpServer server(final String task) {
        return new GitHttpServer(
                        new InetSocketAddress(InetAddress.getLoopbackAddress(), 0),
                        (from, here) -> true,
                        mirror,
                        token,
                        new GitSubprocess(),
                        GitGate.INCOMING + task)
                .judging(
                        (old, commit) -> {
                            judged.add(old + " " + commit);
                            return null;
                        });
    }

    private String head() {
        return git(work, "rev-parse", "HEAD").standardOutput().strip();
    }
}
