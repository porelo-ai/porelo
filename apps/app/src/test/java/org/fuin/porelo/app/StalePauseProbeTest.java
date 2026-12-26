package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.identity.Probe;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests that the doctor names the file that keeps podman from joining its namespace. */
class StalePauseProbeTest {

    private static final String SAID =
            "Error: cannot re-exec process to join the existing user namespace";

    @TempDir Path dir;

    @Test
    void aDeadPauseProcessIsMissingAndTheFileIsNamedAndLeft() throws Exception {
        final Path file = pauseFile("999999999");

        final Probe probe = probe(new FakeCommandRunner().failing("podman ps", 125, SAID));

        assertThat(probe.state()).isEqualTo(Probe.State.MISSING);
        assertThat(probe.action()).isEqualTo("remove the file " + file);
        assertThat(DoctorCommand.exit(List.of(probe), true))
                .as("a podman that fails every call fails the doctor")
                .isEqualTo(69);
        assertThat(file).as("Porelo removes nothing of podman's").hasContent("999999999");
    }

    @Test
    void aPauseProcessThatRunsIsNotReported() throws Exception {
        pauseFile(Long.toString(ProcessHandle.current().pid()));

        final Probe probe =
                probe(
                        new FakeCommandRunner()
                                .failing("podman ps", 125, SAID)
                                .answering("podman version", "5.7.0\n"));

        assertThat(probe.state()).isEqualTo(Probe.State.OK);
    }

    private Path pauseFile(final String content) throws IOException {
        return Files.writeString(
                Files.createDirectories(dir.resolve("libpod/tmp")).resolve("pause.pid"), content);
    }

    private Probe probe(final FakeCommandRunner runner) {
        final DoctorCommand doctor = new DoctorCommand();
        doctor.setContext(
                new PoreloContext(
                                runner,
                                new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin")),
                                arguments -> 0,
                                name -> "XDG_RUNTIME_DIR".equals(name) ? dir.toString() : null)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN));
        return doctor.probes().stream()
                .filter(found -> "podman".equals(found.name()))
                .findFirst()
                .orElseThrow();
    }
}
