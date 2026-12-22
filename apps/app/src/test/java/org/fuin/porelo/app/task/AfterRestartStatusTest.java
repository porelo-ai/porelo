package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Path;
import java.util.Map;
import org.fuin.porelo.app.NoPodman;
import org.fuin.porelo.app.OwnPorelo;
import org.fuin.porelo.app.PoreloCli;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

/**
 * Pins that {@code porelo task status --json} answers how a restart of the host left one task,
 * without List: HELD before Go on, BACK with when it came back, and nothing for a task no restart
 * took.
 */
@ExtendWith({OwnPorelo.class, NoPodman.class})
class AfterRestartStatusTest {

    private final FakeCommandRunner runner = new FakeCommandRunner();

    @Test
    void anInterruptedTaskReadsHeldThenBackAndAStoppedOneReadsNothing(@TempDir Path dir)
            throws Exception {
        final PoreloContext context = RestartReturnsTest.restarted(runner, dir);

        final Map<String, Object> held = status(context, RestartReturnsTest.UNATTENDED);

        assertThat(held).containsEntry("running", false).containsEntry("afterRestart", "HELD");
        assertThat(held.get("afterRestartWhy")).asString().contains("porelo lift restart");
        assertThat(held).as("the record's end").containsEntry("endedAt", null);
        assertThat(status(context, RestartReturnsTest.STOPPED))
                .doesNotContainKey("afterRestart")
                .extractingByKey("endedAt")
                .isNotNull();

        final StartsHolds holds = new StartsHolds(context);
        holds.lift(StartsHolds.RESTART, holds.holds().getFirst().id(), "test");
        new RestartReturns(context).bringBack(task -> new RestartReturns.Outcome(true, ""));

        final Map<String, Object> back = status(context, RestartReturnsTest.UNATTENDED);
        assertThat(back).containsEntry("afterRestart", "BACK").containsEntry("endedAt", null);
        assertThat(back.get("resumedAt")).isNotNull();
        assertThat(status(context, RestartReturnsTest.DRIVEN))
                .containsEntry("afterRestart", "PERSON");
    }

    private static Map<String, Object> status(final PoreloContext context, final String task) {
        final StringWriter out = new StringWriter();
        final CommandLine cli = PoreloCli.commandLine(context);
        cli.setOut(new PrintWriter(out));
        assertThat(cli.execute("task", "status", task, "--json")).isZero();
        return asMap(Json.parse(out.toString()));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(final Object parsed) {
        return (Map<String, Object>) parsed;
    }
}
