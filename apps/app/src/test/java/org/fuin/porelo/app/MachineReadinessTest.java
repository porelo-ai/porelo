package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloPaths;
import org.fuin.porelo.app.base.Probe;
import org.junit.jupiter.api.Test;

/** A readiness answer must use the same findings it returns. */
class MachineReadinessTest {
    @Test
    void readinessAndFindingsComeFromOneImmutableReading() {
        final AtomicInteger calls = new AtomicInteger();
        final List<Probe> findings =
                new ArrayList<>(List.of(Probe.missing("git", "absent", "install git")));
        final var result =
                MachineReadiness.assess(
                        () -> {
                            calls.incrementAndGet();
                            return findings;
                        });
        findings.clear();
        assertThat(result.ready()).as("missing dependencies refuse readiness").isFalse();
        assertThat(result.probes())
                .as("the returned findings cannot drift after assessment")
                .hasSize(1);
        assertThat(calls.get()).as("one observation supplies both fields").isEqualTo(1);
    }

    @Test
    void degradedAndUnknownFindingsDoNotPreventWork() {
        final var result =
                MachineReadiness.assess(
                        () ->
                                List.of(
                                        Probe.degraded("one", "degraded", "inspect"),
                                        Probe.unknown("two", "unknown", "inspect")));
        assertThat(result.ready())
                .as("the readiness rule preserves usable degraded machines")
                .isTrue();
    }

    @org.junit.jupiter.api.io.TempDir java.nio.file.Path dir;

    @Test
    void aProjectWhoseFileDoesNotReadIsNamedWithItsErrorAndIsNoLeftover() throws Exception {
        final var xdg =
                org.fuin.porelo.core.config.XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        final var context =
                new PoreloContext(
                                new org.fuin.porelo.testing.FakeCommandRunner(),
                                new PoreloPaths(xdg, dir.resolve("bin")),
                                arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        final var file =
                java.nio.file.Files.createDirectories(dir.resolve("hand")).resolve("project.yml");
        java.nio.file.Files.writeString(file, "image:\n  from: \"ubuntu:24.04\"\n");
        java.nio.file.Files.writeString(
                java.nio.file.Files.createDirectories(context.paths().projects().projectRegistry())
                        .resolve("handmade"),
                file + "\n");
        final var readiness = new MachineReadiness(context);

        final Probe projects = readiness.projects();
        final Probe leftovers = readiness.leftovers();

        assertThat(projects.state()).isEqualTo(Probe.State.DEGRADED);
        assertThat(projects.detail())
                .contains("handmade does not read: ", "'project' is required")
                .doesNotContain("unreadable");
        assertThat(projects.action()).isEqualTo("correct " + file);
        assertThat(projects.detail()).as("one line").doesNotContain("\n");
        assertThat(leftovers.state()).isEqualTo(Probe.State.OK);
        assertThat(leftovers.detail()).doesNotContain("handmade", "left over");
    }
}
