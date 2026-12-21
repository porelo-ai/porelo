package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.nio.file.Path;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.taskstate.TaskReservations;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A caller must choose another name without guessing ownership from terminal output. */
class StartNameErrorsTest {
    @Test
    void anUnknownOwnerIsAbsentRatherThanGuessed(@TempDir Path dir) throws Exception {
        final var context =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(
                                        new XdgPaths(
                                                dir.resolve("config"),
                                                dir.resolve("data"),
                                                dir.resolve("state"),
                                                dir.resolve("run"),
                                                dir),
                                        dir.resolve("bin")),
                                args -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN)
                        .withEnforcement(org.fuin.porelo.app.testsupport.RulesLoadedAsPrepared::of);
        java.nio.file.Files.createDirectories(context.paths().messaging().mailbox("porelo-web-x"));
        final var taken =
                catchThrowableOfType(
                        () ->
                                new TaskReservations(context)
                                        .reserve("web", "x", "porelo-web-x", "first"),
                        TaskReservations.ContainerNameTaken.class);
        assertThat(taken).isNotNull();
        final var error =
                catchThrowableOfType(
                        () -> TaskStart.containerNameRefused(taken), VarlinkException.class);
        assertThat(error).isNotNull();
        assertThat(error.getParameters())
                .isEqualTo(
                        Map.of(
                                "container",
                                "porelo-web-x",
                                "project",
                                "web",
                                "task",
                                "x",
                                "blocking",
                                context.paths().messaging().mailbox("porelo-web-x").toString()));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(
            strings = {"web.json", "it's.json", "one\nline.json"})
    void anUnrecognizedTransportRecordIsNamedAsBlockingInItsShownForm(
            final String file, @TempDir Path dir) throws Exception {
        final var context =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(
                                        new XdgPaths(
                                                dir.resolve("config"),
                                                dir.resolve("data"),
                                                dir.resolve("state"),
                                                dir.resolve("run"),
                                                dir),
                                        dir.resolve("bin")),
                                args -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN)
                        .withEnforcement(org.fuin.porelo.app.testsupport.RulesLoadedAsPrepared::of);
        final Path old =
                context.paths().xdg().state().resolve("transport/scheme/displays").resolve(file);
        java.nio.file.Files.createDirectories(old.getParent());
        java.nio.file.Files.writeString(old, "{}");
        final var taken =
                catchThrowableOfType(
                        () ->
                                new TaskReservations(context)
                                        .reserve("web", "x", "porelo-web-x", "first"),
                        TaskReservations.ContainerNameTaken.class);
        assertThat(taken).isNotNull();
        final var error =
                catchThrowableOfType(
                        () -> TaskStart.containerNameRefused(taken), VarlinkException.class);
        assertThat(error).isNotNull();
        final String shown = old.toString().replace('\n', '?');
        assertThat(error.getParameters())
                .isEqualTo(
                        Map.of(
                                "container",
                                "porelo-web-x",
                                "project",
                                "web",
                                "task",
                                "x",
                                "blocking",
                                shown));
        assertThat(taken.getMessage()).contains("held by " + shown).doesNotContain("\n");
    }

    @Test
    void aLegacyOverlapCarriesTheProvenOwner(@TempDir Path dir) throws Exception {
        final var context =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(
                                        new XdgPaths(
                                                dir.resolve("config"),
                                                dir.resolve("data"),
                                                dir.resolve("state"),
                                                dir.resolve("run"),
                                                dir),
                                        dir.resolve("bin")),
                                args -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN)
                        .withEnforcement(org.fuin.porelo.app.testsupport.RulesLoadedAsPrepared::of);
        final var reservations = new TaskReservations(context);
        try (var held = reservations.reserve("web", "app-x", "porelo-web-app-x", "first")) {
            final var taken =
                    catchThrowableOfType(
                            () -> reservations.reserve("web-app", "x", "porelo-web-app-x", "other"),
                            TaskReservations.ContainerNameTaken.class);
            assertThat(taken).isNotNull();
            final var error =
                    catchThrowableOfType(
                            () -> TaskStart.containerNameRefused(taken), VarlinkException.class);
            assertThat(error).isNotNull();
            assertThat(error.getErrorName())
                    .isEqualTo(PoreloDaemon.INTERFACE + ".ContainerNameTaken");
            assertThat(error.getParameters())
                    .isEqualTo(
                            Map.of(
                                    "container",
                                    "porelo-web-app-x",
                                    "project",
                                    "web-app",
                                    "task",
                                    "x",
                                    "ownerProject",
                                    "web",
                                    "ownerTask",
                                    "app-x"));
        }
    }
}
