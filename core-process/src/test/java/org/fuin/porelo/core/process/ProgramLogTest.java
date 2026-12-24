package org.fuin.porelo.core.process;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.fuin.porelo.telemetry.Span;
import org.fuin.porelo.telemetry.Telemetry;
import org.fuin.porelo.telemetry.TelemetryInMemory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * Tests for the lines a program writes to its log. Harm guarded: a secret another program printed
 * reaches the collector, or a person no longer reads what went wrong.
 */
class ProgramLogTest {

    private static final String PLANTED = "marker-value";

    private final ByteArrayOutputStream printed = new ByteArrayOutputStream();

    private final PrintStream stream = new PrintStream(printed, true, StandardCharsets.UTF_8);

    private final TelemetryInMemory recorded =
            TelemetryInMemory.service("test", "1", Map.of(), stream);

    private final Telemetry before = RunningTelemetry.install(recorded);

    @AfterEach
    void putBack() {
        RunningTelemetry.install(before);
        recorded.close();
    }

    private String printed() {
        return printed.toString(StandardCharsets.UTF_8);
    }

    @Test
    void aSecretInAFailingCommandsArgumentAndErrorIsPrintedAndReachesNoExporter() {
        final CommandException failure =
                catchThrowableOfType(
                        CommandException.class,
                        () ->
                                new ProcessCommandRunner()
                                        .runOrFail(
                                                Command.of(
                                                        "sh",
                                                        "-c",
                                                        "echo \"$1 on stderr\" >&2; exit 3",
                                                        "sh",
                                                        PLANTED)));
        final String line = "porelod: it failed: " + failure.getMessage() + failure.standardError();
        assertThat(line).as("the case holds the secret").contains(PLANTED + " on stderr");

        ProgramLog.line(line, "it failed");
        ProgramLog.failed(line, "it failed", failure);
        ProgramLog.lines("porelod: ", "a part said a line").accept(failure.standardError());
        try (PrintWriter writer = ProgramLog.writer("a part printed a line")) {
            writer.println(line);
        }

        final String end = System.lineSeparator();
        assertThat(printed())
                .as("each as it was printed before")
                .isEqualTo(
                        line
                                + end
                                + line
                                + end
                                + "porelod: "
                                + failure.standardError()
                                + end
                                + line
                                + end);
        assertThat(recorded.lines())
                .extracting(TelemetryInMemory.ExportedLine::text)
                .startsWith("it failed", "it failed: CommandException", "a part said a line")
                .allSatisfy(text -> assertThat(text).doesNotContain(PLANTED, "exit 3"));
        assertThat(recorded.spans() + "" + recorded.measures()).doesNotContain(PLANTED);
    }

    @Test
    void aLineCarriesTheTraceOfTheWorkThatSaysItAlsoOnAnotherThread() throws Exception {
        try (Span work = recorded.span("work").start()) {
            ProgramLog.line("here");
            final Thread other =
                    new Thread(RunningTelemetry.carried(() -> ProgramLog.line("there")));
            other.start();
            other.join();
            assertThat(work.trace()).isNotNull();
        }
        ProgramLog.line("after");

        final TelemetryInMemory.FinishedSpan span = recorded.spans().getFirst();
        assertThat(recorded.lines().subList(0, 2))
                .allSatisfy(
                        line -> {
                            assertThat(line.traceId()).isEqualTo(span.traceId());
                            assertThat(line.spanId()).isEqualTo(span.spanId());
                        });
        assertThat(recorded.lines().get(2).traceId()).as("outside of any work").isNull();
    }

    @Test
    void withTelemetryOffALineIsPrintedAndNothingElseHappens() {
        try (TelemetryInMemory off =
                TelemetryInMemory.service(
                        "test", "1", Map.of("OTEL_SDK_DISABLED", "true"), stream)) {
            RunningTelemetry.install(off);

            ProgramLog.line("porelod: whole", "fixed");

            assertThat(off.lines()).isEmpty();
        }
        assertThat(recorded.lines()).isEmpty();
        assertThat(printed()).isEqualTo("porelod: whole" + System.lineSeparator());
    }

    @Test
    void aProgramThatOpenedNoTelemetryPrintsToStandardErrorAsItIsNow() {
        RunningTelemetry.install(before);
        final PrintStream original = System.err;
        System.setErr(stream);
        try {
            ProgramLog.line("porelo: whole", "fixed");
        } finally {
            System.setErr(original);
        }

        assertThat(printed()).isEqualTo("porelo: whole" + System.lineSeparator());
    }

    @Test
    void aPrintedLineIsExportedOnceItIsWholeAndTheLastOneAtTheEnd() {
        try (PrintWriter writer = ProgramLog.writer("a part printed a line")) {
            writer.print("first ");
            writer.flush();
            assertThat(printed()).as("half a line").isEmpty();
            writer.println("line");
            writer.print("last");
        }

        assertThat(printed().lines()).containsExactly("first line", "last");
        assertThat(recorded.lines()).hasSize(2);
    }
}
