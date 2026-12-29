package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.OutputStream;
import java.io.PrintStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.fuin.porelo.core.process.ReadTimings;
import org.fuin.porelo.core.process.RunningTelemetry;
import org.fuin.porelo.core.process.ServedTask;
import org.fuin.porelo.core.process.StepLog;
import org.fuin.porelo.telemetry.Telemetry;
import org.fuin.porelo.telemetry.TelemetryInMemory;
import org.fuin.porelo.telemetry.TelemetryInMemory.FinishedSpan;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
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

    private final List<String> tasks = new ArrayList<>();

    private final List<String> services = new ArrayList<>();

    private int opened;

    private Ending ends = Ending.NON_ZERO;

    private boolean reading;

    private enum Ending {
        WELL,
        NON_ZERO,
        THROWS
    }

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
    void aCommandThatEndsNonZeroIsAFailedSpanAndItsTimeIsMeasured() {
        line("task", "list").execute("task", "list", "marker-value");

        final FinishedSpan span = telemetry.spans().getFirst();
        assertThat(span.failed()).isTrue();
        assertThat(span.attributes())
                .containsEntry("process.exit.code", 3L)
                .containsEntry("error.type", "NonZeroExit");
        assertThat(telemetry.measures())
                .singleElement()
                .satisfies(
                        measure -> {
                            assertThat(measure.name()).isEqualTo("porelo.command.duration");
                            assertThat(measure.attributes())
                                    .containsEntry("porelo.command", "task list")
                                    .containsEntry("process.exit.code", 3L)
                                    .containsEntry("error.type", "NonZeroExit");
                        });
        assertThat(telemetry.measures().toString()).doesNotContain("marker-value");
    }

    @Test
    void aCommandThatThrowsIsAFailedSpanByTheExceptionsClassAlone() {
        ends = Ending.THROWS;

        assertThat(line("task", "list").execute("task", "list")).isEqualTo(1);

        final FinishedSpan span = telemetry.spans().getFirst();
        assertThat(span.failed()).isTrue();
        assertThat(span.attributes()).containsEntry("error.type", "IllegalStateException");
        assertThat(telemetry.measures())
                .singleElement()
                .satisfies(
                        measure ->
                                assertThat(measure.attributes())
                                        .containsEntry("error.type", "IllegalStateException"));
        assertThat(telemetry.spans() + " " + telemetry.measures())
                .as("an exception's message may hold anything")
                .doesNotContain("marker-value");
    }

    @Test
    void aCommandThatEndsWellIsNoFailure() {
        ends = Ending.WELL;

        assertThat(line("task", "list").execute("task", "list")).isZero();

        assertThat(telemetry.spans().getFirst().failed()).isFalse();
        assertThat(telemetry.measures().getFirst().attributes())
                .containsEntry("process.exit.code", 0L)
                .doesNotContainKey("error.type");
    }

    @Test
    void allReadsOfOneCommandProduceOneSummaryAndTheNextCommandStartsEmpty() {
        final List<String> logged = new ArrayList<>();
        try (var journal = StepLog.install(StepLog.of("porelo", logged::add))) {
            reading = true;
            ends = Ending.WELL;
            assertThat(line("project", "show").execute("project", "show", "marker-value")).isZero();
            assertThat(logged)
                    .singleElement()
                    .asString()
                    .contains("command=\"project show\"", "outcome=success exit=0")
                    .doesNotContain("marker-value");
            reading = false;
            assertThat(line("project", "list").execute("project", "list")).isZero();
            assertThat(logged).hasSize(1);
        }
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "--help",
                "--version",
                "task --help",
                "task list --help",
                "task list --version",
                "vault serve --help",
                "help task"
            })
    void helpAndVersionAtAnyLevelLookForNoCollector(final String typed) {
        final CommandLine porelo =
                CommandTelemetry.recording(
                        new CommandLine(new PoreloCli())
                                .addSubcommand(new CommandLine.HelpCommand()),
                        () -> {
                            throw new AssertionError("a command's telemetry is opened");
                        },
                        service -> {
                            throw new AssertionError("a service's telemetry is opened");
                        },
                        null);
        final java.io.StringWriter said = new java.io.StringWriter();
        porelo.setOut(new java.io.PrintWriter(said));
        porelo.setErr(new java.io.PrintWriter(said));

        assertThat(porelo.execute(typed.split(" "))).as("%s", said).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"telemetry", "telemetry export"})
    void aGroupThatChoosesWhereTaskRecordsGoLooksForNoCollectorEither(final String typed) {
        final int[] asked = {0};
        final CommandLine porelo =
                CommandTelemetry.recording(
                        new CommandLine(new PoreloCli()),
                        () -> {
                            asked[0]++;
                            return telemetry;
                        },
                        service -> telemetry,
                        null);
        porelo.setErr(new java.io.PrintWriter(new java.io.StringWriter()));

        porelo.execute(typed.split(" "));

        assertThat(asked[0]).as("how often a collector was looked for").isZero();
    }

    @Test
    void theProcessRecordsNothingAnyMoreOnceTheCommandEnded() {
        final Telemetry before = RunningTelemetry.current();

        line("task", "list").execute("task", "list");

        assertThat(RunningTelemetry.current()).isSameAs(before);
    }

    @ParameterizedTest
    @ValueSource(strings = {"shield read", "task port-relay"})
    void aCommandInATasksNetworkOpensNone(final String name) {
        final String[] words = name.split(" ");

        assertThat(line(words[0], words[1]).execute(words)).isEqualTo(3);

        assertThat(opened).as("how often a collector was looked for").isZero();
        assertThat(traces).as("the command ran").hasSize(1);
    }

    @ParameterizedTest
    @CsvSource({
        "vault serve, porelo-vault",
        "vault repositories, porelo-repositories",
        "gate serve, porelo-gate",
        "shield watch, porelo-clearance",
        "shield serve, porelo-egress",
        "task watch-builds, porelo-builds"
    })
    void aCommandThatServesATaskOpensItsServicesTelemetryAndNoSpanForItsWholeLife(
            final String name, final String service) {
        final String[] words = name.split(" ");

        assertThat(line(words[0], words[1]).execute(words)).isEqualTo(3);

        assertThat(services).containsExactly(service);
        assertThat(opened).as("the telemetry of a command").isZero();
        assertThat(telemetry.spans()).isEmpty();
        assertThat(traces).as("a trace current while it serves").containsExactly("null");
        assertThat(tasks).as("the trace its calls link").containsExactly(STARTED);
        assertThat(ServedTask.trace()).as("put back").isNull();
    }

    @Test
    void everyCommandNamedHereIsOneOfTheCommandLine() {
        final CommandLine porelo = new CommandLine(PoreloCli.class);

        final Set<String> named = new HashSet<>(CommandTelemetry.UNOPENED);
        named.addAll(CommandTelemetry.SERVING.keySet());
        assertThat(named)
                .as("a renamed command would open one unseen")
                .allSatisfy(
                        name -> {
                            CommandLine at = porelo;
                            for (final String word : name.split(" ")) {
                                assertThat(at.getSubcommands()).containsKey(word);
                                at = at.getSubcommands().get(word);
                            }
                        });
    }

    private CommandLine line(final String group, final String command) {
        final CommandSpec asked =
                CommandSpec.wrapWithoutInspection(
                        (java.util.concurrent.Callable<Integer>)
                                () -> {
                                    traces.add(String.valueOf(RunningTelemetry.trace()));
                                    tasks.add(String.valueOf(ServedTask.trace()));
                                    if (reading) {
                                        ReadTimings.measure(ReadTimings.Phase.CHECK, () -> null);
                                        ReadTimings.measure(ReadTimings.Phase.READ, () -> null);
                                    }
                                    return switch (ends) {
                                        case WELL -> 0;
                                        case NON_ZERO -> 3;
                                        case THROWS ->
                                                throw new IllegalStateException("marker-value");
                                    };
                                });
        asked.addPositional(PositionalParamSpec.builder().arity("0..1").type(String.class).build());
        final CommandSpec root = CommandSpec.create().name("porelo");
        root.addSubcommand(group, CommandSpec.create().addSubcommand(command, asked));
        return CommandTelemetry.recording(
                new CommandLine(root),
                () -> {
                    opened++;
                    return telemetry;
                },
                service -> {
                    services.add(service);
                    return telemetry;
                },
                STARTED);
    }
}
