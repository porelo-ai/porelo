package org.fuin.porelo.app.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.TransportFixture;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.mailbox.TransportDirectory;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Starts only harmless local scripts to pin the moved execution and diagnostic boundary. */
class TransportRunTest {
    @TempDir Path dir;

    private TransportRun execution(String body) throws Exception {
        final PoreloContext context =
                new PoreloContext(
                                TransportTestRunner.processes(
                                        new ProcessCommandRunner(Duration.ofSeconds(20)),
                                        dir.resolve("tools")),
                                new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin")),
                                arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        final var transports = TransportDirectory.of(context.paths().messaging());
        final Path root = Files.createDirectories(transports.locations().getFirst());
        final Path adapter = TransportFixture.standInFile(root, "chat");
        Files.writeString(adapter, TransportFixture.standIn(adapter) + body);
        return new TransportRun(
                TransportLifecycle.Parts.of(context),
                transports,
                new TransportVerbs(
                        context.runner(),
                        TransportVerbs.programs(context.runner()),
                        context.limits()),
                (scheme, settings) -> null);
    }

    private static TransportDescription description() {
        return new TransportDescription(false, List.of(), "", List.of("setup"));
    }

    @Test
    void aHarmlessProgramPrintsTheSamePrefixedLineAndReturnsItsJson() throws Exception {
        final TransportRun execution =
                execution("cat > /dev/null\necho marker >&2\necho '{\"ok\":true}'\n");
        final List<String> said = new ArrayList<>();
        execution.saying(said::add);

        assertThat(execution.run("chat", description(), Map.of(), Map.of(), "setup").get("ok"))
                .isEqualTo(Boolean.TRUE);
        assertThat(said).containsExactly("chat: marker");
    }

    @Test
    void aSuppliedSecretInProgramOutputIsWithheldFromEverySaidLine() throws Exception {
        final TransportRun execution =
                execution("cat > /dev/null\necho \"marker $PORELO_TOKEN\" >&2\necho '{}'\n");
        final List<String> said = new ArrayList<>();
        execution.saying(said::add);

        execution.run(
                "chat",
                description(),
                Map.of(),
                Map.of("PORELO_TOKEN", "fixture-value-for-withholding"),
                "setup");

        assertThat(said).containsExactly("chat: marker [withheld]");
    }

    @Test
    void aNonJsonAnswerIsRefusedWithTheSameMessageAndCode() throws Exception {
        final TransportRun execution = execution("cat > /dev/null\necho marker\n");

        assertThatThrownBy(() -> execution.run("chat", description(), Map.of(), Map.of(), "setup"))
                .isInstanceOfSatisfying(
                        TransportLifecycle.Refused.class,
                        refused -> {
                            assertThat(refused.code()).isEqualTo(76);
                            assertThat(refused.getMessage())
                                    .isEqualTo(
                                            "the chat transport answered setup with something that"
                                                    + " is not a JSON object");
                        });
    }

    @Test
    void aSecretPrintedByARefusingProgramIsWithheldFromItsRefusal() throws Exception {
        final TransportRun execution =
                execution(
                        "cat > /dev/null\n"
                                + "echo '{\"secrets\":{\"TOKEN\":\"fixture-returned-value\"}}'\n"
                                + "echo 'failed fixture-returned-value' >&2\n"
                                + "exit 77\n");

        assertThatThrownBy(() -> execution.run("chat", description(), Map.of(), Map.of(), "setup"))
                .isInstanceOfSatisfying(
                        TransportLifecycle.Refused.class,
                        refused -> {
                            assertThat(refused.code()).isEqualTo(77);
                            assertThat(refused.getMessage())
                                    .isEqualTo(
                                            "the chat transport could not setup (exit 77): failed"
                                                    + " [withheld]");
                            assertThat(refused.cause()).doesNotContain("fixture-returned-value");
                        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"OTEL_EXPORTER_OTLP_ENDPOINT", "OTEL_X", "TRACEPARENT", "TRACESTATE"})
    void aSecretThatWouldSetTelemetryIsNotKept(final String name) throws Exception {
        // Harm: what a transport hands back to keep decides where its telemetry goes.
        final TransportRun execution = execution("exit 0\n");

        assertThatThrownBy(() -> execution.keep("chat", "account", Map.of(name, "marker-value")))
                .isInstanceOf(TransportLifecycle.Refused.class)
                .hasMessageContaining(name)
                .hasMessageNotContaining("marker-value");
    }
}
