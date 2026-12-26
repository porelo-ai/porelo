package org.fuin.porelo.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.telemetry.Span;
import org.fuin.porelo.testing.RecordedHere;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests for the podman commands started as processes of their own. Harm guarded: a run in a task
 * missing from the trace that caused it, or one that carries what it was called with.
 */
class PodmanSpansTest {

    private static final String TASK = "porelo-uc-one";

    private static final String ID = "a".repeat(64);

    private static final String PLANTED = "marker-value";

    @TempDir Path dir;

    @AfterEach
    void clearTheStandIn() {
        StandInPodman.cleared();
    }

    private Podman podman(final String... answers) {
        final StandInPodman standIn = new StandInPodman(dir, ID, List.of(answers));
        standIn.named();
        final ProcessCommandRunner starting = new ProcessCommandRunner();
        // The question for which runtime a container was made is answered here, no run of its own.
        return new Podman(
                        command ->
                                command.arguments().contains("{{.OCIRuntime}}")
                                        ? new CommandResult(command, 0, "crun\n", "")
                                        : starting.run(command))
                .recognizing(Map.of(TASK, ID)::get);
    }

    @Test
    void everyOneIsRecordedInTheTraceOfTheWorkWithoutItsArguments() {
        final Podman podman = podman("echo) exit 4;;", "sh) exit 3;;");
        try (RecordedHere recorded = new RecordedHere()) {
            final String traceId;
            try (Span work = recorded.span()) {
                traceId = String.valueOf(work.trace()).split("-")[1];
                podman.commands()
                        .execute(
                                TASK,
                                Map.of("PLANTED", PLANTED),
                                List.of("echo", PLANTED),
                                dir.resolve("log"),
                                Duration.ofSeconds(20),
                                null);
                podman.commands().asRoot(TASK, List.of("echo", PLANTED), null);
                podman.files().read(TASK, "/" + PLANTED, 10, dir.resolve("read"));
            }

            final var programs =
                    recorded.spans().stream().filter(span -> !span.name().equals("work")).toList();
            assertThat(programs)
                    .hasSize(3)
                    .allSatisfy(
                            span -> {
                                assertThat(span.traceId()).isEqualTo(traceId);
                                assertThat(span.name()).isEqualTo("podman exec");
                                assertThat(span.attributes())
                                        .containsEntry("process.executable.name", "podman")
                                        .containsEntry("porelo.command", "exec");
                            })
                    .extracting(span -> span.attributes().get("process.exit.code"))
                    .containsExactly(4L, 4L, 3L);
            assertThat(programs)
                    .extracting(span -> span.attributes().get("porelo.task"))
                    .containsExactly(TASK, null, TASK);
            assertThat(recorded.spans() + " " + recorded.measures()).doesNotContain(PLANTED);
        }
    }

    @Test
    void theRunsThatWriteAFileOrGoOnByThemselvesAreRecordedToo() throws Exception {
        final Podman podman = podman("mkdir) exit 0;;", "sh) exit 0;;", "chmod) exit 5;;");
        final Path content = java.nio.file.Files.writeString(dir.resolve("content"), PLANTED);
        try (RecordedHere recorded = new RecordedHere()) {
            podman.files().write(TASK, "/" + PLANTED, content, "0600");
            podman.commands().asRootDetached(TASK, List.of("sh", PLANTED));

            assertThat(recorded.spans())
                    .as("the directory, the file, its mode and the detached run")
                    .hasSize(4)
                    .allSatisfy(span -> assertThat(span.name()).isEqualTo("podman exec"));
            assertThat(recorded.spans().get(2).attributes()).containsEntry("process.exit.code", 5L);
            assertThat(recorded.spans() + " " + recorded.measures()).doesNotContain(PLANTED);
        }
    }

    @Test
    void aRunThatTookTooLongSaysSo() {
        final Podman podman = podman("echo) exec sleep 30;;");
        try (RecordedHere recorded = new RecordedHere()) {
            assertThatThrownBy(
                            () ->
                                    podman.commands()
                                            .execute(
                                                    TASK,
                                                    Map.of(),
                                                    List.of("echo"),
                                                    dir.resolve("log"),
                                                    Duration.ofMillis(300),
                                                    null))
                    .isInstanceOf(RunTimedOut.class);

            assertThat(recorded.spans())
                    .singleElement()
                    .satisfies(
                            span ->
                                    assertThat(span.attributes())
                                            .containsEntry("error.type", "TimedOut"));
        }
    }
}
