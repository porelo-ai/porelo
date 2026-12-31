package org.fuin.porelo.gate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.junit.jupiter.api.Test;

/** The argument order of every call into a mirror, and how each helper words a failure. */
class MirrorAccessTest {

    private static final Path MIRROR = Path.of("/mirror/place.git");

    private final List<Command> asked = new ArrayList<>();

    private boolean failing;

    private final CommandRunner runner =
            command -> {
                asked.add(command);
                return new CommandResult(command, failing ? 1 : 0, "", failing ? "no" : "");
            };

    private static GitCredentials.Lease lease() {
        return new GitCredentials.Lease() {
            @Override
            public Map<String, String> environment() {
                return Map.of("KEY", "marker");
            }

            @Override
            public List<String> arguments() {
                return List.of("-c", "credential.helper=marker");
            }

            @Override
            public GateException failure(final CommandException failure) {
                return new GateException("the lease words it");
            }

            @Override
            public void close() {}
        };
    }

    @Test
    void aLeasesArgumentsComeBeforeTheGitDirAndTheVerb() {
        new MirrorAccess(runner, MIRROR).gitWith(lease(), "fetch", "--quiet");

        assertThat(asked.getFirst().arguments())
                .containsExactly(
                        "git",
                        "-c",
                        "credential.helper=marker",
                        "--git-dir",
                        MIRROR.toString(),
                        "fetch",
                        "--quiet");
        assertThat(asked.getFirst().environment()).containsEntry("KEY", "marker");
    }

    @Test
    void aCallWithoutALeaseNamesTheGitDirRightAfterGit() {
        new MirrorAccess(runner, MIRROR).gitIn("for-each-ref");

        assertThat(asked.getFirst().arguments())
                .containsExactly("git", "--git-dir", MIRROR.toString(), "for-each-ref");
    }

    @Test
    void aCallIntoACheckoutNamesItWithCAndAFailureIsLeftAsTheRunnerRaisesIt() {
        final MirrorAccess access = new MirrorAccess(runner, MIRROR);

        access.gitAt("/checkout", "status");
        failing = true;

        assertThat(asked.getFirst().arguments())
                .containsExactly("git", "-C", "/checkout", "status");
        assertThatThrownBy(() -> access.gitAt("/checkout", "status"))
                .isInstanceOf(CommandException.class);
    }

    @Test
    void aCallIntoACheckoutWithALeaseTakesTheLeasesArgumentsFirst() {
        new MirrorAccess(runner, MIRROR).gitAtWith(lease(), "/checkout", "push");

        assertThat(asked.getFirst().arguments())
                .containsExactly(
                        "git", "-c", "credential.helper=marker", "-C", "/checkout", "push");
    }

    @Test
    void aFailureIsWordedByTheHelperThatRanItAndByNoOtherOne() {
        final MirrorAccess access = new MirrorAccess(runner, MIRROR);
        failing = true;

        assertThatThrownBy(() -> access.gitWith(lease(), "fetch"))
                .as("through the lease")
                .isInstanceOf(GateException.class)
                .hasMessage("the lease words it");
        assertThatThrownBy(() -> access.gitIn("fetch"))
                .as("through the empty lease, which words it as the command's own")
                .isInstanceOf(GateException.class)
                .hasMessageNotContaining("the lease words it");
        assertThatThrownBy(() -> access.git("init"))
                .as("without a mirror")
                .isInstanceOf(GateException.class);
        assertThatThrownBy(() -> access.gitWithInput(lease(), "input", "cat-file"))
                .as("with input, worded as the command's own and not the lease's")
                .isInstanceOf(GateException.class)
                .hasMessageNotContaining("the lease words it");
    }

    @Test
    void anotherMirrorKeepsTheRunnerAndChangesOnlyThePlace() {
        final MirrorAccess there =
                new MirrorAccess(runner, MIRROR).withMirror(Path.of("/other.git"));

        there.gitIn("gc");

        assertThat(there.mirror()).isEqualTo(Path.of("/other.git"));
        assertThat(there.runner()).isSameAs(runner);
        assertThat(asked.getFirst().arguments())
                .containsExactly("git", "--git-dir", "/other.git", "gc");
    }

    // Harm: the settings of a checkout a person stands in run a program with the lent credential.
    @Test
    void aQuestionBeforeThereIsAMirrorIsAskedWhereNoRepositoryLies() {
        new MirrorAccess(runner, MIRROR)
                .askOutside(lease(), "ls-remote", "--end-of-options", "url");

        assertThat(asked.getFirst().workingDirectory()).isEqualTo(Path.of("/"));
        assertThat(asked.getFirst().arguments())
                .containsExactly(
                        "git",
                        "-c",
                        "credential.helper=marker",
                        "ls-remote",
                        "--end-of-options",
                        "url");
        assertThat(asked.getFirst().environment()).containsEntry("KEY", "marker");
    }
}
