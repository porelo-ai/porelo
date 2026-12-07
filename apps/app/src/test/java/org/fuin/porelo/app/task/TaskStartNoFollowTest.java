package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.app.PoreloCli;
import org.fuin.porelo.app.testsupport.NoAccount;
import org.junit.jupiter.api.Test;
import picocli.CommandLine;

/** What a start on a host does about central is not the caller's to switch. */
class TaskStartNoFollowTest {

    // Harm: an option that lets a caller skip or force the follow brings back a start on a copy
    // that misses central's newest main, or makes every start wait for a pass nobody asked for.
    @Test
    void theStartAndRunCommandsHoldNoOptionThatNamesAFollow() {
        final CommandLine task =
                PoreloCli.commandLine(NoAccount.context()).getSubcommands().get("task");
        final List<String> named = new ArrayList<>();
        final List<String> read = new ArrayList<>();

        for (final String command : List.of("start", "run")) {
            final CommandLine found = task.getSubcommands().get(command);
            if (found == null) {
                continue;
            }
            read.add(command);
            found.getCommandSpec()
                    .options()
                    .forEach(
                            option ->
                                    java.util.Arrays.stream(option.names())
                                            .filter(name -> name.toLowerCase().contains("follow"))
                                            .forEach(name -> named.add(command + " " + name)));
        }

        assertThat(read).as("the commands the scan read").contains("start");
        assertThat(named).as("options naming a follow").isEmpty();
    }
}
