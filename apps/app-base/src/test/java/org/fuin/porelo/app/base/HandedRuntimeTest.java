package org.fuin.porelo.app.base;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.app.account.AccountConfig;
import org.fuin.porelo.app.account.VaultPrompt;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.runtime.container.ContainerRuntime;
import org.fuin.porelo.runtime.container.ExecWays;
import org.fuin.porelo.runtime.container.RuntimeSettings;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests that a context builds no container runtime of its own: it hands out the one its factory
 * builds, and one that was handed none refuses its first container act.
 */
class HandedRuntimeTest {

    @TempDir private Path dir;

    private PoreloContext context() {
        return new PoreloContext(
                command -> {
                    throw new AssertionError("no command runs here");
                },
                new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin")),
                arguments -> 0);
    }

    @Test
    void aContextHandedNoRuntimeRefusesItsFirstContainerActAndNamesTheMissingRuntime() {
        assertThatThrownBy(() -> context().containers())
                .as("no runtime of its own, and no silence")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("given no container runtime");
    }

    @Test
    void aContextHandsOutTheRuntimeItsFactoryBuildsWithItsSettings() {
        final List<RuntimeSettings> asked = new ArrayList<>();
        final ContainerRuntime built = new RecordingRuntime();
        final PoreloContext context =
                context()
                        .recognizingTasks()
                        .withRuntimes(
                                settings -> {
                                    asked.add(settings);
                                    return built;
                                });

        assertThat(context.runtime()).isSameAs(built);
        assertThat(asked)
                .singleElement()
                .satisfies(
                        settings -> {
                            assertThat(settings.runner()).isSameAs(context.runner());
                            assertThat(settings.networkConfiguration())
                                    .isEqualTo(context.paths().egress().networkConfiguration());
                            assertThat(settings.recorded())
                                    .as("a context that recognizes tasks hands on its records")
                                    .isNotNull();
                        });
    }

    @Test
    void everyCopyKeepsTheRuntimeItWasHanded() {
        final ContainerRuntime built = new RecordingRuntime();
        final PoreloContext context =
                context()
                        .withRuntimes(settings -> built)
                        .recognizingTasks()
                        .withLimits(org.fuin.porelo.wire.LimitFactors.DEFAULT)
                        .withAccount(AccountConfig.DEFAULT)
                        .asking(VaultPrompt.NOBODY)
                        .readingAccount();

        assertThat(context.runtime()).isSameAs(built);
        assertThat(new VaultSession().heldBy(context).runtime())
                .as("a context held by another session keeps its runtime")
                .isSameAs(built);
    }

    @Test
    void whatIsKnownOfTheTasksContainersOutlivesEachRuntimeAndGoesWithEveryCopy() {
        final List<ExecWays> handed = new ArrayList<>();
        final PoreloContext context =
                context()
                        .withRuntimes(
                                settings -> {
                                    handed.add(settings.ways());
                                    return new RecordingRuntime();
                                });

        context.runtime();
        context.runtime();
        context.recognizingTasks().withAccount(AccountConfig.DEFAULT).runtime();
        new VaultSession().heldBy(context).runtime();

        assertThat(handed).hasSize(4).allSatisfy(ways -> assertThat(ways).isSameAs(handed.get(0)));
    }
}
