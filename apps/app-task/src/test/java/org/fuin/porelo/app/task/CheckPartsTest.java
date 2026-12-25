package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.StepLog;
import org.junit.jupiter.api.Test;

/**
 * Tests {@link CheckParts}. Harm: a part that ended in an exception reads as one still running, and
 * one that was called off as one that failed.
 */
class CheckPartsTest {

    private final List<String> lines = new ArrayList<>();

    @Test
    void aPartThatThrowsEndsAsFailedOrCanceledAndTheFailureGoesOn() {
        final IllegalStateException failed = new IllegalStateException("marker");
        final CommandException canceled =
                CommandException.cancelled(Command.of("echo", "marker"), "");

        try (StepLog.Installed _ = StepLog.install(StepLog.of("porelod", lines::add))) {
            assertThatThrownBy(() -> throwing(CheckParts.WRITTEN, failed)).isSameAs(failed);
            assertThatThrownBy(() -> throwing(CheckParts.WRITTEN, canceled)).isSameAs(canceled);
            assertThatThrownBy(() -> throwing(CheckParts.UNWRITTEN, failed)).isSameAs(failed);
        }

        assertThat(lines).hasSize(4);
        assertThat(lines.get(1)).contains(" step=1 task=- check-machine end result=failed ");
        assertThat(lines.get(3)).contains(" step=2 task=- check-machine end result=canceled ");
        assertThat(lines).noneMatch(line -> line.contains("marker"));
    }

    private static String throwing(final CheckParts parts, final RuntimeException failure) {
        return parts.part(
                StepLog.Name.CHECK_MACHINE,
                () -> {
                    throw failure;
                },
                answer -> true);
    }
}
