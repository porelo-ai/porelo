package org.fuin.porelo.gate;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.project.BranchScheme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A setting changed after the gate was first used is what the next call sees: the classes behind
 * the gate read it from the gate, they never copy it.
 */
class GateSettersAfterUseTest {

    private static final String UPSTREAM = "https://forge.invalid/project.git";

    private static final String COMMIT = "a".repeat(40);

    @TempDir private Path root;

    private final List<Command> asked = new ArrayList<>();

    private final CommandRunner recording =
            command -> {
                asked.add(command);
                return new CommandResult(command, 0, "", "");
            };

    private GitGate onlineGate() {
        return new GitGate(recording, root.resolve("mirror.git"), GateMode.ONLINE, UPSTREAM)
                .using(url -> GitCredentials.Lease.EMPTY);
    }

    private Duration lastPushTimeout() {
        return asked.stream()
                .filter(command -> command.arguments().contains("push"))
                .reduce((first, second) -> second)
                .orElseThrow()
                .timeout();
    }

    @Test
    void aPassOnLimitSetAfterAFirstPassOnHoldsForTheNext() {
        final GitGate gate = onlineGate();

        gate.passOn("porelo/task-1", COMMIT);
        final Duration first = lastPushTimeout();
        gate.passingOnWithin(Duration.ofSeconds(7));
        gate.passOn("porelo/task-1", COMMIT);

        assertThat(first).isGreaterThan(Duration.ofSeconds(7));
        assertThat(lastPushTimeout())
                .as("what asking the upstream left of the limit")
                .isBetween(Duration.ofSeconds(1), Duration.ofSeconds(7));
    }

    @Test
    void aRefusalSetAfterAFirstAnswerIsTheNextAnswer() {
        final GitGate gate = onlineGate();

        assertThat(gate.forwardRefusal()).isNull();
        assertThat(gate.passOn("porelo/task-1", COMMIT)).isNull();
        gate.refusingForward("not carried here");

        assertThat(gate.forwardRefusal()).isEqualTo("not carried here");
        assertThat(gate.passOn("porelo/task-1", COMMIT)).isEqualTo("not carried here");
    }

    @Test
    void aLendingSetAfterAFirstPassOnIsAskedByTheNext() {
        final GitGate gate = onlineGate();
        final List<String> first = new ArrayList<>();
        final List<String> second = new ArrayList<>();

        gate.using(
                url -> {
                    first.add(url);
                    return GitCredentials.Lease.EMPTY;
                });
        gate.passOn("porelo/task-1", COMMIT);
        gate.using(
                url -> {
                    second.add(url);
                    return GitCredentials.Lease.EMPTY;
                });
        gate.passOn("porelo/task-1", COMMIT);

        assertThat(first).containsExactly(UPSTREAM);
        assertThat(second).containsExactly(UPSTREAM);
    }

    @Test
    void aBranchSchemeSetAfterAFirstUseIsTheOneTheNextCallJudgesBy() throws IOException {
        Files.createDirectories(root.resolve("mirror.git/objects"));
        final GitGate gate =
                new GitGate(recording, root.resolve("mirror.git"), GateMode.GATEKEEPING, null);
        final Path checkout = root.resolve("checkout");

        final String before = gate.followCheckout(checkout, "bugfix/porelo/x");
        gate.taskBranches(new BranchScheme("bugfix/porelo/{task}", "^bugfix/porelo/.+$"));
        final String after = gate.followCheckout(checkout, "bugfix/porelo/x");

        assertThat(before).as("not a task's branch under today's names").isEmpty();
        assertThat(after).contains("a task's branch");
    }
}
