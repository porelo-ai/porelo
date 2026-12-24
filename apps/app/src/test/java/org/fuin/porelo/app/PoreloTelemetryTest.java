package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.telemetry.Telemetry;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.testing.TestCollector;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Runs what the program's {@code main} runs, against a collector. Harm guarded: a command line that
 * is recorded in every test of its own and by no program.
 */
class PoreloTelemetryTest {

    @TempDir Path dir;

    @Test
    void theProgramSendsItsCommandAndNothingTypedBesideIt() throws Exception {
        assertThat(sent("task", "status", "porelo-uc-marker"))
                .contains("task status", "porelo.command.duration")
                .doesNotContain("marker");
    }

    @Test
    void aHelpTextSendsNothing() throws Exception {
        assertThat(sent("task", "status", "--help")).isEmpty();
    }

    /** What the collector was sent once the command ended. */
    private String sent(final String... words) throws Exception {
        final PoreloContext context =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin")),
                                arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        try (TestCollector collector = new TestCollector()) {
            PoreloCli.executed(
                    new PoreloCli.Started(context, words),
                    () -> Telemetry.process("porelo", "1", collector.settings()));
            return collector.received();
        }
    }
}
