package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests for the daemon's first podman call. */
class FirstPodmanCallTest {

    @Test
    void aFirstCallThatFailsIsSaidAndStopsNoStart(@TempDir final Path dir) {
        final FakeCommandRunner runner =
                new FakeCommandRunner().failing("podman ps", 1, "Failed to connect to bus");
        final ByteArrayOutputStream said = new ByteArrayOutputStream();

        PoreloDaemon.firstPodmanCall(
                new PoreloContext(
                                runner,
                                new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin")),
                                arguments -> 0,
                                name -> null)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN),
                new PrintStream(said, true, StandardCharsets.UTF_8));

        assertThat(runner.lines()).containsExactly("podman ps --quiet");
        assertThat(said.toString(StandardCharsets.UTF_8)).contains("Failed to connect to bus");
    }

    @Test
    void aRuntimeWithoutAHostStartsNoScopeAndSaysSo(@TempDir final Path dir) {
        final FakeCommandRunner runner = new FakeCommandRunner();
        final ByteArrayOutputStream said = new ByteArrayOutputStream();

        PoreloDaemon.firstPodmanCall(
                new PoreloContext(
                                runner,
                                new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin")),
                                arguments -> 0,
                                name -> null)
                        .withRuntimes(
                                settings -> new org.fuin.porelo.runtime.recording.BareRuntime()),
                new PrintStream(said, true, StandardCharsets.UTF_8));

        assertThat(runner.lines()).as("nothing ran").isEmpty();
        assertThat(said.toString(StandardCharsets.UTF_8))
                .isEqualTo(PoreloDaemon.NO_NAMESPACE + System.lineSeparator());
    }
}
