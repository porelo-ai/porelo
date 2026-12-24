package org.fuin.porelo.core.process;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.contracts.http.ClientCall;
import org.fuin.porelo.contracts.http.ContractOperation;
import org.fuin.porelo.telemetry.Span;
import org.fuin.porelo.telemetry.Telemetry;
import org.fuin.porelo.telemetry.TelemetryInMemory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests for what is recorded of a started program and of a call to an adapter. Harm guarded: an
 * argument, an output or an error's text that reaches the collector, which may be a secret.
 */
class ProgramSpanTest {

    private static final String PLANTED = "marker-value";

    @TempDir Path dir;

    private final TelemetryInMemory recorded =
            TelemetryInMemory.service(
                    "test", "1", Map.of(), new PrintStream(OutputStream.nullOutputStream()));

    private final ProcessCommandRunner runner = new ProcessCommandRunner();

    private Telemetry before = Telemetry.off();

    @BeforeEach
    void record() {
        before = RunningTelemetry.install(recorded);
    }

    @AfterEach
    void putBack() {
        RunningTelemetry.install(before);
        recorded.close();
    }

    /** A program of this name that does what the lines say. */
    private String program(final String name, final String lines) throws Exception {
        final Path file = dir.resolve(name);
        Files.writeString(file, "#!/bin/sh\n" + lines + "\n");
        assertThat(file.toFile().setExecutable(true)).isTrue();
        return file.toString();
    }

    @Test
    void aProgramIsRecordedByItsFileItsListedSubcommandAndItsExitCodeInTheTraceOfTheWork()
            throws Exception {
        final String git = program("git", "echo " + PLANTED + "; echo " + PLANTED + " >&2; exit 3");
        final String trace;
        try (Span work = recorded.span("work").start()) {
            trace = String.valueOf(work.trace());
            runner.run(Command.of(git, "-C", PLANTED, "fetch", PLANTED));
        }

        final var span = recorded.spans().getFirst();
        assertThat(span.name()).isEqualTo("git fetch");
        assertThat(span.kind()).isEqualTo(TelemetryInMemory.Kind.CLIENT);
        assertThat(trace).contains(span.traceId(), String.valueOf(span.parentId()));
        assertThat(span.attributes())
                .containsOnly(
                        Map.entry("process.executable.name", "git"),
                        Map.entry("porelo.command", "fetch"),
                        Map.entry("process.exit.code", 3L));
        assertThat(recorded.measures())
                .singleElement()
                .satisfies(
                        measured -> {
                            assertThat(measured.name()).isEqualTo("porelo.program.duration");
                            assertThat(measured.attributes()).isEqualTo(span.attributes());
                        });
        nothingPlanted();
    }

    @Test
    void aWordOnNoListIsNoSubcommand() throws Exception {
        for (final List<String> arguments :
                List.of(
                        List.of(program("git", "exit 0"), PLANTED, "fetch"),
                        List.of(program("podman", "exit 0"), "image", PLANTED),
                        List.of(program("other", "exit 0"), "fetch"))) {
            runner.run(Command.of(arguments));
        }

        assertThat(recorded.spans())
                .hasSize(3)
                .allSatisfy(
                        span -> assertThat(span.attributes()).doesNotContainKey("porelo.command"));
        nothingPlanted();
    }

    @Test
    void aSubcommandOfAGroupIsRecordedWithIt() throws Exception {
        runner.run(Command.of(program("podman", "exit 0"), "image", "exists", PLANTED));

        assertThat(recorded.spans().getFirst().attributes())
                .containsEntry("porelo.command", "image exists");
        nothingPlanted();
    }

    @Test
    void onlyAProgramThatRecordsItselfIsHandedTheTraceAndItIsThatOfItsOwnRun() throws Exception {
        final String prints = program("prints", "printf '%s' \"${TRACEPARENT-none}\"");
        try (Span work = recorded.span("work").start()) {
            final CommandResult told =
                    runner.run(
                            Command.of(prints)
                                    .withEnvironment(
                                            Map.of(
                                                    ProgramSpan.SERVICE,
                                                    "porelo-probe",
                                                    ProgramSpan.TRACE,
                                                    String.valueOf(work.trace()))));
            final CommandResult other =
                    runner.run(Command.of(prints).withChosenEnvironment(Map.of()));

            final var span = recorded.spans().getFirst();
            assertThat(told.standardOutput())
                    .startsWith("00-" + span.traceId() + "-" + span.spanId() + "-");
            assertThat(other.standardOutput()).isEqualTo("none");
        }
    }

    @Test
    void aRunThatGaveNoAnswerSaysWhyInOneWordOfItsOwn() throws Exception {
        final Command missing = Command.of(dir.resolve("missing").toString(), PLANTED);
        assertThatThrownBy(() -> runner.run(missing)).isInstanceOf(CommandException.class);
        final Command slow =
                Command.of(program("slow", "echo " + PLANTED + " >&2; exec sleep 30"))
                        .withTimeout(Duration.ofMillis(300));
        assertThatThrownBy(() -> runner.run(slow)).isInstanceOf(CommandException.class);

        assertThat(recorded.spans())
                .allSatisfy(span -> assertThat(span.failed()).isTrue())
                .extracting(span -> span.attributes().get("error.type"))
                .containsExactly("NotRun", "TimedOut");
        nothingPlanted();
    }

    @Test
    void threadsMadeForOneWorkGoOnWithItsTrace() throws Exception {
        final String traceId;
        try (Span work = recorded.span("work").start()) {
            final Thread thread =
                    RunningTelemetry.carrying(Thread.ofPlatform().factory())
                            .newThread(() -> runner.run(Command.of("true")));
            thread.start();
            thread.join();
            traceId = String.valueOf(work.trace()).split("-")[1];
        }

        assertThat(recorded.spans().getFirst().name()).isEqualTo("true");
        assertThat(recorded.spans().getFirst().traceId()).isEqualTo(traceId);
    }

    @Test
    void anAdaptersErrorIsRecordedByItsNameAndNoTextInItsPlaceIs() {
        for (final String error : List.of("NotFound", PLANTED + " in words")) {
            final ClientCall call =
                    AdapterCalls.to(Path.of("/adapters/probe/adapter")).begin(Probe.ASK);
            assertThat(call.trace()).isNotNull();
            call.ended(error);
        }

        assertThat(recorded.spans())
                .allSatisfy(
                        span ->
                                assertThat(span.attributes())
                                        .containsEntry("process.executable.name", "probe"))
                .extracting(span -> span.attributes().get("porelo.call.outcome"))
                .containsExactly("NotFound", "_OTHER");
        nothingPlanted();
    }

    private void nothingPlanted() {
        assertThat(recorded.spans() + " " + recorded.measures()).doesNotContain(PLANTED);
    }

    /** A contract's one call. */
    private enum Probe implements ContractOperation {
        ASK;

        @Override
        public String contract() {
            return "Probe";
        }

        @Override
        public String call() {
            return "Ask";
        }

        @Override
        public String function() {
            return "ask";
        }

        @Override
        public boolean streams() {
            return false;
        }

        @Override
        public java.util.Set<String> members() {
            return java.util.Set.of();
        }
    }
}
