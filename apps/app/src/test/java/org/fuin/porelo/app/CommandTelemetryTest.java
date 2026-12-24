package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.OutputStream;
import java.io.PrintStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.core.process.RunningTelemetry;
import org.fuin.porelo.telemetry.Telemetry;
import org.fuin.porelo.telemetry.TelemetryInMemory;
import org.fuin.porelo.telemetry.TelemetryInMemory.FinishedSpan;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import picocli.CommandLine;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Model.PositionalParamSpec;

/**
 * Tests for {@link CommandTelemetry}. Harm guarded: an argument of a person's command reaching a
 * collector, and a command in a task's network finding the task's own listener as its collector.
 */
class CommandTelemetryTest {

    private static final String STARTED = "00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01";

    private final List<String> traces = new ArrayList<>();

    private int opened;

    private final TelemetryInMemory telemetry =
            TelemetryInMemory.process(
                    "porelo",
                    "1",
                    Map.of("TRACEPARENT", STARTED),
                    new PrintStream(OutputStream.nullOutputStream()));

    @Test
    void aCommandIsOneSpanByItsNameAloneInTheTraceItWasStartedWith() {
        assertThat(line("task", "list").execute("task", "list", "marker-value")).isEqualTo(3);

        assertThat(telemetry.spans()).hasSize(1);
        final FinishedSpan span = telemetry.spans().getFirst();
        assertThat(span.name()).isEqualTo("task list");
        assertThat(span.attributes()).containsEntry("porelo.command", "task list");
        assertThat(span.toString()).as("what the person typed").doesNotContain("marker-value");
        assertThat(span.traceId()).isEqualTo(STARTED.substring(3, 35));
        assertThat(traces)
                .as("what a program started by the command is handed")
                .containsExactly("00-" + span.traceId() + "-" + span.spanId() + "-01");
    }

    @Test
    void theProcessRecordsNothingAnyMoreOnceTheCommandEnded() {
        final Telemetry before = RunningTelemetry.current();

        line("task", "list").execute("task", "list");

        assertThat(RunningTelemetry.current()).isSameAs(before);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "vault relay",
                "shield read",
                "task port-relay",
                "vault serve",
                "vault repositories"
            })
    void aCommandInATasksNetworkOrServingATaskOpensNone(final String name) {
        final String[] words = name.split(" ");

        assertThat(line(words[0], words[1]).execute(words)).isEqualTo(3);

        assertThat(opened).as("how often a collector was looked for").isZero();
        assertThat(traces).as("the command ran").hasSize(1);
    }

    @Test
    void everyCommandThatOpensNoneIsOneOfTheCommandLine() {
        final CommandLine porelo = new CommandLine(PoreloCli.class);

        assertThat(CommandTelemetry.UNOPENED)
                .as("a renamed command would open one unseen")
                .allSatisfy(
                        name -> {
                            final String[] words = name.split(" ");
                            assertThat(porelo.getSubcommands().get(words[0]).getSubcommands())
                                    .containsKey(words[1]);
                        });
    }

    private CommandLine line(final String group, final String command) {
        final CommandSpec asked =
                CommandSpec.wrapWithoutInspection(
                        (java.util.concurrent.Callable<Integer>)
                                () -> {
                                    traces.add(String.valueOf(RunningTelemetry.trace()));
                                    return 3;
                                });
        asked.addPositional(PositionalParamSpec.builder().arity("0..1").type(String.class).build());
        final CommandSpec root = CommandSpec.create().name("porelo");
        root.addSubcommand(group, CommandSpec.create().addSubcommand(command, asked));
        return CommandTelemetry.recording(
                new CommandLine(root),
                () -> {
                    opened++;
                    return telemetry;
                });
    }
}
