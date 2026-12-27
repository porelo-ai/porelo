package org.fuin.porelo.app.gate;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.gate.GateMode;
import org.fuin.porelo.gate.GitGate;
import org.fuin.porelo.gate.GitHttpServer;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** What the gate keeps as accepted of a task that works on top of a pinned pull request. */
class RecordedArrivalTest {

    private static final String OWN = GitGate.INCOMING + "fix";

    private final CommandRunner runner = new ProcessCommandRunner();

    private final List<String> goneOn = new ArrayList<>();

    @TempDir Path dir;

    private Path work;

    private GitGate gate;

    @BeforeEach
    void aGate() {
        final Path upstream = dir.resolve("upstream.git");
        work = dir.resolve("work");
        git(dir, "init", "--bare", "-q", "-b", "main", upstream.toString());
        git(dir, "clone", "-q", upstream.toString(), work.toString());
        git(work, "config", "user.name", "Developer");
        git(work, "config", "user.email", "developer@example.org");
        git(work, "commit", "-q", "--allow-empty", "-m", "base");
        git(work, "push", "-q", "origin", "main");
        gate =
                new GitGate(
                        runner,
                        dir.resolve("mirror.git"),
                        GateMode.GATEKEEPING,
                        upstream.toString());
        gate.initialize();
    }

    // Harm: another task started on this work leaves out the pull request's commits with it.
    @Test
    void workAboveAPullRequestNobodyAcceptedIsNeverKeptAsAcceptedAndStillGoesOn() {
        final String head = commit("somebody else's");
        final String change = commit("the task's");

        assertThat(arrival(head, "refused by the forge").passOn(OWN, change))
                .as("what the forge said")
                .isEqualTo("refused by the forge");

        assertThat(goneOn).as("what went on").containsExactly(change);
        assertThat(gate.accepted(change)).as("the task's work").isFalse();
        assertThat(gate.accepted(head)).as("the pull request's").isFalse();
    }

    @Test
    void workAboveAcceptedWorkIsKeptAsAccepted() {
        final String head = commit("accepted before");
        gate.recordAccepted(head);
        final String change = commit("the task's");

        assertThat(arrival(head, null).passOn(OWN, change)).isNull();

        assertThat(gate.accepted(change)).as("the task's work").isTrue();
    }

    private GitHttpServer.Upstream arrival(final String head, final @Nullable String answer) {
        return new GateServeCommand.RecordedArrival(
                gate,
                "fix",
                () -> head,
                new GitHttpServer.Upstream() {
                    @Override
                    public void refresh() {
                        throw new IllegalStateException("nothing is fetched");
                    }

                    @Override
                    public @Nullable String passOn(final String ref, final String commit) {
                        goneOn.add(commit);
                        return answer;
                    }
                });
    }

    private String commit(final String subject) {
        git(work, "commit", "-q", "--allow-empty", "-m", subject);
        git(
                work,
                "push",
                "-q",
                "--force",
                dir.resolve("mirror.git").toString(),
                "HEAD:refs/porelo/arriving/fix");
        return git(work, "rev-parse", "HEAD");
    }

    private String git(final Path in, final String... args) {
        final List<String> all = new ArrayList<>(List.of("git", "-C", in.toString()));
        all.addAll(List.of(args));
        return runner.runOrFail(Command.of(all)).standardOutput().strip();
    }
}
