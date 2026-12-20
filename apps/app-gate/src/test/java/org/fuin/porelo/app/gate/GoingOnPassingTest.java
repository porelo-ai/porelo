package org.fuin.porelo.app.gate;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.app.model.TaskBase;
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

/** Harm: work of a task that goes on in a pull request goes elsewhere, or is lost when refused. */
class GoingOnPassingTest {

    private static final String BRANCH = "porelo/old";

    @TempDir Path dir;

    private final CommandRunner runner = new ProcessCommandRunner();

    private final List<String> passed = new ArrayList<>();

    private @Nullable String forge;

    private Path upstream;

    private GitGate gate;

    private String head;

    private String next;
    private @Nullable String failing;

    @BeforeEach
    void aBranchAtTheUpstreamAndAPushInTheMirror() {
        upstream = dir.resolve("upstream.git");
        git(dir, "init", "-q", "--bare", "-b", "main", upstream.toString());
        head = commit("head");
        next = commit("next", "-p", head);
        git(upstream, "update-ref", "refs/heads/main", head);
        git(upstream, "update-ref", "refs/heads/" + BRANCH, head);
        gate = new GitGate(runner, dir.resolve("mirror.git"), GateMode.ONLINE, upstream.toString());
        gate.initialize();
        git(upstream, "push", "-q", gate.mirror().toString(), next + ":refs/porelo/incoming/fix");
    }

    private GoingOnPassing passing(final String branch, final boolean recorded) {
        return new GoingOnPassing(
                gate,
                "fix",
                branch,
                recorded,
                new GitHttpServer.Upstream() {
                    @Override
                    public void refresh() {
                        passed.add("refresh");
                    }

                    @Override
                    public @Nullable String passOn(final String ref, final String commit) {
                        passed.add(commit);
                        if (failing != null) throw new org.fuin.porelo.gate.GateException(failing);
                        return forge;
                    }
                });
    }

    @Test
    void aRefusedPushIsKeptForThePersonAndGoneOnceItWent() {
        gate.goOnIn("fix", BRANCH, head);
        forge = "the forge said no";

        assertThat(passing(BRANCH, false).passOn("ref", next))
                .isEqualTo(
                        "the forge said no; the work is kept at the gate and waits for the person");
        assertThat(gate.rescuedWork("fix")).isNotNull();
        assertThat(gate.pending()).containsExactly("fix" + GitGate.RESCUED);

        forge = null;
        assertThat(passing(BRANCH, false).passOn("ref", next)).isNull();
        assertThat(gate.rescuedWork("fix")).isNull();
    }

    @Test
    void aGateThatDoesNotKnowTheBranchSendsNothingAndKeepsTheWork() throws IOException {
        final String unknown = "does not know the branch";
        assertThat(passing(BRANCH, true).passOn("ref", next))
                .as("its command line says it goes on in one")
                .contains(unknown)
                .contains("waits for the person");
        new TaskBase(BRANCH, TaskBase.PULL_REQUEST).writeForGate(gate.mirror(), "fix");
        assertThat(passing(BRANCH, false).passOn("ref", next))
                .as("its start's record says so")
                .contains(unknown);

        gate.goOnIn("fix", BRANCH, head);
        assertThat(passing("porelo/fix", false).passOn("ref", next)).contains(unknown);

        final String record =
                git(gate.mirror(), "for-each-ref", "--format=%(refname)", "refs/porelo/going-on/");
        Files.writeString(gate.mirror().resolve(record), "no commit\n");
        assertThat(passing(BRANCH, false).passOn("ref", next))
                .contains("could not pass the work on");

        assertThat(passed).as("nothing was sent").isEmpty();
        assertThat(gate.rescuedWork("fix")).isNotNull();
    }

    @Test
    void whatAFailedGitSaysDoesNotReachTheAgent() {
        // Harm: the agent reads the person's home directory and the upstream's own words.
        gate.goOnIn("fix", BRANCH, head);
        failing = "'git --git-dir " + gate.mirror() + " push' failed: remote: inner text";

        assertThat(passing(BRANCH, false).passOn("ref", next))
                .isEqualTo(
                        "the gate could not pass the work on; the work is kept at the gate and"
                                + " waits for the person");
        assertThat(passing(BRANCH, false).passOn("ref", "0".repeat(39) + "1"))
                .isEqualTo(
                        "the gate could not pass the work on; and the gate could not keep the"
                                + " work");
    }

    @Test
    void theBranchIsTheSameForAGateStartedAnew() {
        gate.goOnIn("fix", BRANCH, head);
        gate = new GitGate(runner, gate.mirror(), GateMode.ONLINE, upstream.toString());

        assertThat(passing(BRANCH, false).passOn("ref", next)).isNull();
        assertThat(passed).containsExactly(next);
    }

    @Test
    void anyOtherTasksPushGoesThroughAndItsRefusalKeepsNothing() {
        forge = "the forge said no";

        assertThat(passing("porelo/fix", false).passOn("ref", next)).isEqualTo(forge);

        assertThat(passed).containsExactly(next);
        assertThat(gate.rescuedWork("fix")).isNull();
    }

    private String commit(final String message, final String... parents) {
        final List<String> all =
                new ArrayList<>(
                        List.of(
                                "-c",
                                "user.name=T",
                                "-c",
                                "user.email=t@example.com",
                                "commit-tree",
                                git(upstream, "hash-object", "-w", "-t", "tree", "/dev/null"),
                                "-m",
                                message));
        all.addAll(List.of(parents));
        return git(upstream, all.toArray(String[]::new));
    }

    private String git(final Path where, final String... arguments) {
        final List<String> all = new ArrayList<>(List.of("git", "-C", where.toString()));
        all.addAll(List.of(arguments));
        return runner.runOrFail(Command.of(all)).standardOutput().strip();
    }
}
