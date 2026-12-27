package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.app.PlantedLog;
import org.fuin.porelo.app.TaskProcessFixture;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.project.SecurityClass;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.HelperPid;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * What a start says when what holds a task's ports, or its resolver and proxy, does not come up.
 * Harm guarded: a start names a log its clean-up removes, or shows a secret of it.
 */
class FailedNetworkServicesTest {

    @TempDir Path dir;

    @Test
    void whatHoldsThePortsSaysWhyWithoutItsSecrets() {
        assertThatThrownBy(() -> start("hold"))
                .isInstanceOf(NetworkServices.Down.class)
                .hasMessageStartingWith(
                        "the task's ports on this host could not be held: it ended with exit code ")
                .satisfies(ex -> PlantedLog.assertSaidWithoutSecrets(ex.getMessage()));
    }

    @Test
    void theResolverAndProxySayWhyWithoutTheirSecrets() {
        assertThatThrownBy(() -> start("serve"))
                .isInstanceOf(NetworkServices.Down.class)
                .hasMessageStartingWith(
                        "the task's resolver and proxy did not come up: it ended with exit code ")
                .satisfies(ex -> PlantedLog.assertSaidWithoutSecrets(ex.getMessage()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"hold", "serve"})
    void aValueOfAnOpenVaultIsHiddenToo(final String failing) {
        final PoreloContext context = context();
        PlantedLog.store(context);
        PlantedLog.open(context);

        assertThatThrownBy(() -> start(failing, context))
                .isInstanceOf(NetworkServices.Down.class)
                .satisfies(ex -> PlantedLog.assertSaidWithoutVaultValues(ex.getMessage()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"hold", "serve"})
    void theirLinesAreSaidWhileTheVaultIsShutForTheyAreGivenNoCredential(final String failing) {
        final PoreloContext context = context();
        PlantedLog.store(context);

        assertThatThrownBy(() -> start(failing, context))
                .isInstanceOf(NetworkServices.Down.class)
                .satisfies(ex -> PlantedLog.assertSaidWithoutSecrets(ex.getMessage()));
    }

    /** Starts them with a script in the program's place that fails as the verb and serves else. */
    private void start(final String failing) {
        start(failing, context());
    }

    private void start(final String failing, final PoreloContext context) {
        NetworkServices.of(
                        context,
                        (name, command, environment, phase) -> {},
                        builder -> {
                            final List<String> words = List.copyOf(builder.command());
                            final boolean fails = words.contains(failing);
                            final Process begun =
                                    builder.command(
                                                    "/bin/sh",
                                                    "-c",
                                                    fails
                                                            ? PlantedLog.shell() + "\nexit 2"
                                                            : "exec sleep 60")
                                            .start();
                            if (!fails) {
                                HelperPid.record(
                                        Path.of(words.get(words.indexOf("--pid-file") + 1)),
                                        begun.toHandle());
                            }
                            return begun;
                        })
                .start(
                        "porelo-uc-1",
                        new NetworkServices.Names(
                                SecurityClass.GUARDED,
                                List.of("example.com"),
                                List.of(),
                                List.of()),
                        0);
    }

    private PoreloContext context() {
        return new PoreloContext(
                new FakeCommandRunner(),
                new PoreloPaths(
                        XdgPaths.of(TaskProcessFixture.inside(dir)::apply, dir),
                        dir.resolve("bin")),
                arguments -> 0);
    }
}
