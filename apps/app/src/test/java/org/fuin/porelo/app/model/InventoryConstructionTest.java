package org.fuin.porelo.app.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.account.ProjectSource;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.RealAccount;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Composition waits until an operation needs the guarded account or container runtime. */
class InventoryConstructionTest {

    @Test
    void anAbsentImageDoesNotReadGuardedPaths() {
        assertThatThrownBy(PoreloContext.UNSET::paths).isInstanceOf(RealAccount.Refused.class);

        assertThat(ProjectInventory.readiness(PoreloContext.UNSET, "demo", null, false))
                .isEqualTo(Readiness.ABSENT);
    }

    @Test
    void anImageWithoutAFileDoesNotReadGuardedPaths() {
        assertThat(ProjectInventory.readiness(PoreloContext.UNSET, "demo", null, true))
                .isEqualTo(Readiness.UNKNOWN);
    }

    @Test
    void projectInventoryCompositionDoesNotReadGuardedPaths() {
        assertThatCode(() -> new ProjectInventory(ProjectInventory.Parts.of(PoreloContext.UNSET)))
                .doesNotThrowAnyException();
    }

    @Test
    void taskInventoryCompositionDoesNotReadGuardedPaths() {
        assertThatCode(() -> new TaskInventory(TaskInventory.Parts.of(PoreloContext.UNSET)))
                .doesNotThrowAnyException();
    }

    @Test
    void messageWatchCompositionDoesNotReadGuardedParts() {
        assertThatCode(
                        () ->
                                org.fuin.porelo.app.messaging.MessageWatch.Parts.of(
                                        PoreloContext.UNSET))
                .doesNotThrowAnyException();
    }

    @Test
    void taskStateCompositionDoesNotReadGuardedPaths() {
        assertThatCode(() -> new TaskState(PoreloContext.UNSET)).doesNotThrowAnyException();
    }

    @Test
    void activityReaderCompositionDoesNotReadGuardedPaths() {
        assertThatCode(() -> AgentWaiting.Parts.of(PoreloContext.UNSET)).doesNotThrowAnyException();
    }

    @Test
    void defaultProjectCompositionDoesNotReadGuardedPaths() {
        assertThatCode(() -> new DefaultProject(DefaultProject.Parts.of(PoreloContext.UNSET)))
                .doesNotThrowAnyException();
    }

    @Test
    void projectSourceCompositionDoesNotReadGuardedPaths() {
        assertThatCode(() -> ProjectSource.Parts.of(PoreloContext.UNSET))
                .doesNotThrowAnyException();
    }

    @Test
    void endingReaderCompositionDoesNotAcquireARuntime(@TempDir Path dir) {
        assertThatCode(() -> new AgentEnding(AgentEnding.Parts.of(contextWithoutRuntime(dir))))
                .doesNotThrowAnyException();
    }

    @Test
    void handInSummaryDoesNotAcquireARuntime(@TempDir Path dir) {
        final PoreloContext context = contextWithoutRuntime(dir);

        assertThat(new HandIns(HandIns.Parts.of(context)).summary("porelo-demo-work"))
                .isEqualTo(HandIns.Summary.none());
    }

    @Test
    void inventoryHandInReaderDoesNotAcquireARuntime(@TempDir Path dir) {
        final TaskInventory.Parts parts = TaskInventory.Parts.of(contextWithoutRuntime(dir));

        assertThat(parts.handIns().apply("porelo-demo-work")).isEqualTo(HandIns.Summary.none());
    }

    private static PoreloContext contextWithoutRuntime(final Path dir) {
        return new PoreloContext(
                new FakeCommandRunner(),
                new PoreloPaths(
                        new XdgPaths(
                                dir.resolve("config"),
                                dir.resolve("data"),
                                dir.resolve("state"),
                                dir.resolve("run"),
                                dir),
                        dir.resolve("bin")),
                arguments -> 0);
    }
}
