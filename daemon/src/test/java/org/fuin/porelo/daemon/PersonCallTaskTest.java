package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.telemetry.TelemetryInMemory.FinishedSpan;
import org.fuin.porelo.testing.DaemonClient;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.testing.RecordedHere;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Which task a person's call is recorded for. Harm guarded: a call about a task that cannot be
 * found by it, or any text a caller sent as a task's name reaching the collector.
 */
class PersonCallTaskTest {

    private static final String TASK = "porelo-uc-one";

    @TempDir Path dir;

    @ParameterizedTest
    @CsvSource({TASK + ", true", "porelo-uc-marker, false", "marker-value, false"})
    void aCallNamesTheTaskItIsAboutOnlyWhereThereIsOne(final String asked, final boolean named)
            throws Exception {
        final XdgPaths xdg =
                XdgPaths.of(
                        variable ->
                                switch (variable) {
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        final PoreloContext context =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(xdg, dir.resolve("bin")),
                                arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        Files.createDirectories(context.paths().tasks().taskRecord(TASK));
        try (RecordedHere recorded = new RecordedHere();
                DaemonSocket server = PoreloDaemon.serving(context, dir.resolve("porelod.sock"))) {
            Thread.ofVirtual().start(server);
            try (DaemonClient client = new DaemonClient(server.socket())) {
                client.call("Reach", Map.of("task", asked));
            } catch (final ContractException refused) {
                // What it answers is not looked at: a refused call is recorded as well.
                assertThat(refused).isNotNull();
            }

            final FinishedSpan call = recorded.finished(DaemonClient.path("Reach"));
            if (named) {
                assertThat(call.attributes()).containsEntry("porelo.task", TASK);
            } else {
                assertThat(call.attributes()).doesNotContainKey("porelo.task");
            }
            assertThat(recorded.spans() + " " + recorded.measures()).doesNotContain("marker");
            assertThat(recorded.measures().toString()).doesNotContain(TASK);
        }
    }
}
