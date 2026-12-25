package org.fuin.porelo.app.egress;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.clearance.Blocked;
import org.fuin.porelo.clearance.ClearanceHub;
import org.fuin.porelo.clearance.Verdict;
import org.fuin.porelo.testing.StepLines;
import org.junit.jupiter.api.Test;
import picocli.CommandLine;

/**
 * Tests which clearance questions {@link ShieldWatchCommand} writes as waits. Harm: a watcher that
 * answers by itself reads as one a person kept waiting.
 */
class ShieldWatchWaitTest {

    private static final Blocked BLOCKED = new Blocked("1.1.1.1", 443, "tcp", "marker:443");

    private static List<String> linesOf(final Verdict answer, final String... more) {
        final ShieldWatchCommand command = new ShieldWatchCommand();
        final List<String> arguments =
                new ArrayList<>(
                        List.of("--project", "example", "--pid", "42", "--pid-started", "1"));
        arguments.addAll(List.of(more));
        new CommandLine(command).parseArgs(arguments.toArray(String[]::new));
        final ClearanceHub hub =
                new ClearanceHub("example", "work", request -> answer, address -> {});
        try (StepLines steps = new StepLines()) {
            command.logWaits(hub);
            hub.handle(BLOCKED);
            hub.handle(BLOCKED);
            return steps.lines();
        }
    }

    @Test
    void aQuestionToAPersonIsOneWaitOfItsTask() {
        assertThat(linesOf(Verdict.DENY, "--container", "porelo-example_work"))
                .isEqualTo(StepLines.pair("porelo-example_work", "wait-clearance", "ok"));
        assertThat(linesOf(Verdict.TIMEOUT))
                .isEqualTo(StepLines.pair("-", "wait-clearance", "canceled"));
    }

    @Test
    void aFixedAnswerOrNoTimeToAnswerIsNoWait() {
        assertThat(linesOf(Verdict.ALLOW, "--allow-all")).isEmpty();
        assertThat(linesOf(Verdict.DENY, "--deny-all")).isEmpty();
        assertThat(linesOf(Verdict.TIMEOUT, "--timeout", "0")).isEmpty();
    }

    @Test
    void aQuestionThatBrokeIsAFailureOnAnInterruptedThreadToo() {
        final ShieldWatchCommand command = new ShieldWatchCommand();
        final Error broken = new Error("marker");
        final ClearanceHub hub =
                new ClearanceHub(
                        "example",
                        "work",
                        request -> {
                            Thread.currentThread().interrupt();
                            throw broken;
                        },
                        address -> {});
        try (StepLines steps = new StepLines()) {
            command.logWaits(hub);

            org.assertj.core.api.Assertions.assertThatThrownBy(() -> hub.handle(BLOCKED))
                    .isSameAs(broken);

            assertThat(steps.lines()).isEqualTo(StepLines.pair("-", "wait-clearance", "failed"));
        } finally {
            Thread.interrupted();
        }
    }
}
