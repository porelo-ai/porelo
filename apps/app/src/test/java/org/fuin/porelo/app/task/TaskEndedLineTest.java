package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import org.fuin.porelo.app.model.AgentEnding;
import org.junit.jupiter.api.Test;

/** Tests for the line {@code porelo task status} says about how a task's agent ended. */
class TaskEndedLineTest {

    @Test
    void aProvidersRefusalIsNamedAsTheProvidersWithItsStatusAndText() {

        // The person must know to look at the provider - credits, key, limits - and not at Porelo.
        assertThat(
                        TaskStatusCommand.endedLine(
                                new AgentEnding.Ended(
                                        "2026-10-03T12:57:30Z",
                                        false,
                                        "This request requires more credits",
                                        "provider",
                                        402,
                                        0,
                                        "",
                                        false)))
                .isEqualTo(
                        "with an error at 2026-10-03T12:57:30Z: 402 from the provider - This request requires more"
                                + " credits");
    }

    @Test
    void aFinishedRunThatLeftWorkUnpushedSaysSoAndWhatToDo() {

        // It wrote its report and ended before pushing it: 'idle' pointed nowhere.
        assertThat(
                        TaskStatusCommand.endedLine(
                                new AgentEnding.Ended(
                                        "2026-10-03T13:05:00Z",
                                        true,
                                        "",
                                        "agent",
                                        null,
                                        1,
                                        "",
                                        false)))
                .isEqualTo(
                        "finished at 2026-10-03T13:05:00Z; 1 change never pushed to the gate - 'porelo task"
                                + " remove TASK --rescue' pushes it there");
        assertThat(
                        TaskStatusCommand.endedLine(
                                new AgentEnding.Ended(
                                        "t",
                                        false,
                                        "error_max_turns",
                                        "agent",
                                        null,
                                        0,
                                        "",
                                        false)))
                .isEqualTo("with an error at t: the agent - error_max_turns");
    }

    // Harm: a message's second line that starts the page's own way reads as what Porelo says of the
    // task, and an escape sequence in it rewrites the page.
    @Test
    void whatTheAgentSaidLastKeepsItsLinesUnderTheFirst() {
        assertThat(TaskStatusCommand.saidLines("done\nstate      stopped\u001b[2J\n"))
                .isEqualTo("done\n           state      stopped\\x1b[2J");
    }
}
