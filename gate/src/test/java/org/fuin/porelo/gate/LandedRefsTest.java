package org.fuin.porelo.gate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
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
        git(work, "push", "--quiet", mirror.toString(), "HEAD:" + GitGate.RESCUES + "task-1");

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
        assertThat(gate.resolves(GitGate.RESCUES + "task-1")).isTrue();
        assertThat(
                        gate(GateMode.GATEKEEPING, upstream.toString())
                                .waiting("task-1" + GitGate.RESCUED)
                                .subject())
                .as("guarded names what waits")
                .contains("add agent.txt");
    }

    @Test
    void aPushArrivingAsTheTaskIsForgottenStaysAndForgetRefuses() throws IOException {
        // Deleted with no expected value, a push that came between the read and the delete was
        // gone before anybody saw it.
        final Path upstream = upstreamWithMain();
        final GitGate plain = gate(GateMode.ONLINE, upstream.toString());
        git(root, "clone", "--quiet", mirror.toString(), work.toString());
        makeCommit("agent.txt", "written by the agent");
        git(work, "push", "--quiet", mirror.toString(), "HEAD:" + GitGate.INCOMING + "task-1");
        final String passed = git(work, "rev-parse", "HEAD").trimmedOutput();
        final String forwarded = GitGate.FORWARDED + "task-1/main";
        git(root, "--git-dir", mirror.toString(), "update-ref", forwarded, passed);
        final String[] newer = {null};
        final org.fuin.porelo.core.process.CommandRunner racing =
                command -> {
                    if (newer[0] == null
                            && command.arguments().contains("update-ref")
                            && command.arguments().contains("-d")) {
                        try {
                            makeCommit("newer.txt", "pushed while the task was forgotten");
                        } catch (IOException ex) {
                            throw new java.io.UncheckedIOException(ex);
                        }
                        git(
                                work,
                                "push",
                                "--quiet",
                                mirror.toString(),
                                "HEAD:" + GitGate.INCOMING + "task-1");
                        newer[0] = git(work, "rev-parse", "HEAD").trimmedOutput();
                    }
                    return runner.run(command);
                };
        final GitGate gate = new GitGate(racing, mirror, GateMode.ONLINE, upstream.toString());

        assertThatThrownBy(() -> gate.forget("task-1"))
                .isInstanceOf(GateException.NewerPush.class)
                .hasMessageContaining("newer push arrived under 'task-1'")
                .hasMessageContaining("stays at the gate");

        assertThat(newer[0]).as("the newer push really arrived").isNotNull();
        assertThat(plain.commitAt(GitGate.INCOMING + "task-1"))
                .as("the newer push waits")
                .isEqualTo(newer[0]);
        assertThat(plain.resolves(forwarded)).as("nothing else of the task was forgotten").isTrue();
    }

    @Test
    void aPushPassedOnRightAfterTheTasksRefWentKeepsWhatWasSentForItAndItsLease()
            throws IOException {
        // Forgotten by name, what was sent for the newer push and the lease its next push takes
        // went with the removed task's.
        final Path upstream = upstreamWithMain();
        final String passed = passedOn(upstream);
        final String forwarded = GitGate.FORWARDED + "task-1/main";
        final Path record = mirror.resolve(GitGate.HOST_PUSHED).resolve("task-1");
        final String[] newer = {null};
        final org.fuin.porelo.core.process.CommandRunner racing =
                command -> {
                    final var result = runner.run(command);
                    if (newer[0] == null
                            && command.arguments().contains("update-ref")
                            && command.arguments().contains("-d")
                            && command.arguments().contains(GitGate.INCOMING + "task-1")) {
                        try {
                            makeCommit("newer.txt", "passed on right after");
                            git(
                                    work,
                                    "push",
                                    "--quiet",
                                    mirror.toString(),
                                    "HEAD:" + GitGate.INCOMING + "task-1");
                            newer[0] = git(work, "rev-parse", "HEAD").trimmedOutput();
                            git(
                                    root,
                                    "--git-dir",
                                    mirror.toString(),
                                    "update-ref",
                                    forwarded,
                                    newer[0]);
                            Files.writeString(record, newer[0] + "\n");
                        } catch (IOException ex) {
                            throw new java.io.UncheckedIOException(ex);
                        }
                    }
                    return result;
                };
        final GitGate gate =
                new GitGate(racing, mirror, GateMode.ONLINE, upstream.toString())
                        .lockingHostPushes(LOCK);

        gate.forget("task-1");

        assertThat(newer[0]).as("the newer push really was passed on").isNotNull();
        assertThat(newer[0]).isNotEqualTo(passed);
        assertThat(gate.commitAt(GitGate.INCOMING + "task-1")).isEqualTo(newer[0]);
        assertThat(gate.commitAt(forwarded)).as("what was sent for it").isEqualTo(newer[0]);
        assertThat(Files.readString(record).strip()).as("its lease").isEqualTo(newer[0]);
    }

    @Test
    void aLeaseRecordedWhileForgetWaitsForThePassOnsLockIsKept() throws IOException {
        // Checked and deleted apart from the pass-on's lock, a lease the pass-on recorded between
        // the check and the delete went with the removed task's.
        final Path upstream = upstreamWithMain();
        final String passed = passedOn(upstream);
        final Path record = mirror.resolve(GitGate.HOST_PUSHED).resolve("task-1");
        final String newer = commitInMirror("passed on while forget waited");
        final List<Path> held = new java.util.ArrayList<>();
        // The pass-on holds the lock, records its lease and lets go; only then does forget hold
        // it.
        final GitGate.HostPushLock passOnFirst =
                (lock, locked) -> {
                    held.add(lock);
                    Files.writeString(record, newer + "\n");
                    LOCK.holding(lock, locked);
                };
        final GitGate gate =
                new GitGate(runner, mirror, GateMode.ONLINE, upstream.toString())
                        .lockingHostPushes(passOnFirst);

        gate.forget("task-1");

        assertThat(held)
                .as("the lock the host's pass-on holds for porelo/task-1")
                .containsExactly(GitGate.hostPushLock(mirror, "porelo/task-1"));
        assertThat(held.getFirst().getFileName()).hasToString(".task-1.lock");
        assertThat(Files.readString(record).strip()).as("the newer lease").isEqualTo(newer);
        assertThat(newer).isNotEqualTo(passed);
        assertThat(gate.resolves(GitGate.INCOMING + "task-1")).isFalse();
    }

    @Test
    void aTaskRefGoneBeforeItsCompareDeleteIsForgottenAllTheSame() throws IOException {
        // Nothing newer waits under the name: what was checked is gone, and so goes the rest.
        final Path upstream = upstreamWithMain();
        passedOn(upstream);
        final String forwarded = GitGate.FORWARDED + "task-1/main";
        final Path record = mirror.resolve(GitGate.HOST_PUSHED).resolve("task-1");
        final boolean[] gone = {false};
        final org.fuin.porelo.core.process.CommandRunner racing =
                command -> {
                    if (!gone[0]
                            && command.arguments().contains("update-ref")
                            && command.arguments().contains("-d")
                            && command.arguments().contains(GitGate.INCOMING + "task-1")) {
                        git(
                                root,
                                "--git-dir",
                                mirror.toString(),
                                "update-ref",
                                "-d",
                                GitGate.INCOMING + "task-1");
                        gone[0] = true;
                    }
                    return runner.run(command);
                };
        final GitGate gate =
                new GitGate(racing, mirror, GateMode.ONLINE, upstream.toString())
                        .lockingHostPushes(LOCK);

        gate.forget("task-1");

        assertThat(gone[0]).as("the ref really went before the delete").isTrue();
        assertThat(gate.resolves(GitGate.INCOMING + "task-1")).isFalse();
        assertThat(gate.resolves(forwarded)).isFalse();
        assertThat(record).doesNotExist();
    }

    @Test
    void aForgetWhoseDeleteFailsWhileTheRefStaysFailsLoudAndForgetsNothing() throws IOException {
        // Not a move: the delete itself failed.
        final Path upstream = upstreamWithMain();
        final String passed = passedOn(upstream);
        final org.fuin.porelo.core.process.CommandRunner failing =
                command ->
                        command.arguments().contains("update-ref")
                                        && command.arguments().contains("-d")
                                ? new org.fuin.porelo.core.process.CommandResult(
                                        command, 128, "", "fatal: the disk said no")
                                : runner.run(command);
        final GitGate gate = new GitGate(failing, mirror, GateMode.ONLINE, upstream.toString());

        assertThatThrownBy(() -> gate.forget("task-1"))
                .isInstanceOf(GateException.class)
                .isNotInstanceOf(GateException.NewerPush.class)
                .hasMessageContaining("the disk said no");
        assertThat(gate.commitAt(GitGate.INCOMING + "task-1")).isEqualTo(passed);
        assertThat(gate.resolves(GitGate.FORWARDED + "task-1/main")).isTrue();
        assertThat(mirror.resolve(GitGate.HOST_PUSHED).resolve("task-1")).exists();
    }

    @Test
    void aForgetWhoseReadAgainFailsKeepsTheFailedDeleteBesideIt() throws IOException {
        final Path upstream = upstreamWithMain();
        passedOn(upstream);
        final boolean[] deleteFailed = {false};
        final org.fuin.porelo.core.process.CommandRunner failing =
                command -> {
                    if (command.arguments().contains("update-ref")
                            && command.arguments().contains("-d")) {
                        deleteFailed[0] = true;
                        return new org.fuin.porelo.core.process.CommandResult(
                                command, 128, "", "fatal: the disk said no");
                    }
                    if (deleteFailed[0] && command.arguments().contains("rev-parse")) {
                        return new org.fuin.porelo.core.process.CommandResult(
                                command, 128, "", "fatal: nor could it be read");
                    }
                    return runner.run(command);
                };
        final GitGate gate = new GitGate(failing, mirror, GateMode.ONLINE, upstream.toString());

        assertThatThrownBy(() -> gate.forget("task-1"))
                .hasMessageContaining("nor could it be read")
                .satisfies(
                        thrown ->
                                assertThat(thrown.getSuppressed())
                                        .singleElement()
                                        .isInstanceOf(GateException.class)
                                        .extracting(Throwable::getMessage)
                                        .asString()
                                        .contains("the disk said no"));
    }

    /**
     * An online task's push, passed on: its ref, what was sent for it to main, and the host's
     * record of it.
     */
    private String passedOn(final Path upstream) throws IOException {
        gate(GateMode.ONLINE, upstream.toString());
        git(root, "clone", "--quiet", mirror.toString(), work.toString());
        makeCommit("agent.txt", "written by the agent");
        git(work, "push", "--quiet", mirror.toString(), "HEAD:" + GitGate.INCOMING + "task-1");
        final String passed = git(work, "rev-parse", "HEAD").trimmedOutput();
        git(
                root,
                "--git-dir",
                mirror.toString(),
                "update-ref",
                GitGate.FORWARDED + "task-1/main",
                passed);
        final Path pushed = Files.createDirectories(mirror.resolve(GitGate.HOST_PUSHED));
        Files.writeString(pushed.resolve("task-1"), passed + "\n");
        return passed;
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

    // Harm: a start that goes on in a branch waits ten minutes for a silent host.
    @Test
    @org.junit.jupiter.api.Timeout(30)
    void aStartThatGoesOnInABranchLeavesASilentHostAtTheLimitOfTheAccount() throws Exception {
        try (java.net.ServerSocket host =
                new java.net.ServerSocket(0, 10, java.net.InetAddress.getLoopbackAddress())) {
            final GitGate gate =
                    new GitGate(
                                    withGitConfig(Path.of("/dev/null")),
                                    upstreamWithMain(),
                                    GateMode.ONLINE,
                                    "http://127.0.0.1:" + host.getLocalPort() + "/acme/repo.git")
                            .limitedBy(org.fuin.porelo.wire.LimitFactors.parse("services=0.1"));

            assertThatThrownBy(() -> gate.goOnIn("task-1", "topic", "0".repeat(40)))
                    .isInstanceOf(GateException.class)
                    .hasMessageContaining("did not answer within 3 s");
        }
    }
}
