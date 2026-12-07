package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Locale;
import org.junit.jupiter.api.Test;
import picocli.CommandLine;

/** What a start's help says about the input a task is given. */
class TaskRunHelpTest {

    // Harm: the help sends the person to an option that porelo no longer reads, or
    // names the service an extra file came from.
    @Test
    void theHelpOfAStartNamesNoIssueAndSaysWhatPromptAndGivenDo() {
        final String help = new CommandLine(new TaskRunCommand()).getUsageMessage();

        assertThat(help.toLowerCase(Locale.ROOT))
                .doesNotContain("--issue")
                .doesNotContain("issue ")
                .doesNotContain("issues");
        assertThat(help)
                .contains("--prompt")
                .contains("Runs the agent with this prompt")
                .contains("--given")
                .contains("/run/porelo/given/<name>");
    }
}
