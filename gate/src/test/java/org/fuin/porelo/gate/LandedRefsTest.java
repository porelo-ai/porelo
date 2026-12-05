package org.fuin.porelo.gate;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/** Where a task landed its work, and forgetting it. */
class LandedRefsTest extends GitGateFixture {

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
}
