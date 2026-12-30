package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.fuin.porelo.app.NoPodman;
import org.fuin.porelo.app.OwnPorelo;
import org.fuin.porelo.app.base.PoreloContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

/** What {@code porelo task start} leaves in the account's list of starts. */
@ExtendWith({OwnPorelo.class, NoPodman.class})
class TaskRunCommandStartsTest extends TaskRunCommandSupport {

    // Harm: a preview shows as a start, or takes the failed one's place.
    @Test
    void aDryRunAndAWrongUseAreNoStart(@TempDir final Path dir) throws Exception {
        final PoreloContext context = context(dir, true);
        final String file = projectFile(dir, MINIMAL);

        assertThat(execute(context, "task", "start", "-p", file, "--dry-run")).isZero();
        assertThat(execute(context, "task", "start", "-p", file, "--json", "--attach", "shell"))
                .isEqualTo(64);

        assertThat(context.paths().xdg().state().resolve("starts")).doesNotExist();
    }

    // Harm: a start of a terminal that waits before its launch cannot be ended from the window.
    @Test
    void aStartStoppedByItsIdBeforeItsLaunchEndsAndSaysSo(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = hostInTestMode(dir, TEST_MODE);
        final java.util.concurrent.CompletableFuture<StartsUnderWay.Stopping> stopping =
                new java.util.concurrent.CompletableFuture<>();
        uncertifiedAnswer =
                question -> {
                    final String id = StartsUnderWay.of(context).list().getFirst().id();
                    Thread.ofPlatform()
                            .daemon()
                            .start(
                                    () -> {
                                        try {
                                            stopping.complete(StartsUnderWay.of(context).stop(id));
                                        } catch (final Exception ex) {
                                            stopping.completeExceptionally(ex);
                                        }
                                    });
                    try {
                        Thread.sleep(java.time.Duration.ofSeconds(60));
                    } catch (final InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        throw new org.fuin.porelo.core.process.CalledOff(ex);
                    }
                    return "n";
                };

        final int code =
                startAt(context, true, "--attach", "shell", "-p", projectFile(dir, MINIMAL));

        assertThat(code).as("%s", err).isEqualTo(70);
        assertThat(err.toString()).contains("was stopped while it was being started");
        assertThat(stopping.get(20, java.util.concurrent.TimeUnit.SECONDS).outcome())
                .isEqualTo(StartsUnderWay.Outcome.STOPPED);
        assertThat(StartsUnderWay.of(context).list()).isEmpty();
        assertThat(Thread.currentThread().isInterrupted()).isFalse();
    }

    // Harm: a start refused before its first step is nowhere to be seen for whoever waits for it.
    @Test
    void aRefusedStartIsListedOnceWithItsReasonAndExitCode(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir, true);
        final Path file = Files.writeString(dir.resolve("broken.yml"), "project: [\n");

        final int code =
                execute(context, "task", "start", "t9", "--attach", "shell", "-p", file.toString());

        assertThat(code).as("%s", err).isNotZero();
        assertThat(StartsUnderWay.of(context).list())
                .singleElement()
                .satisfies(
                        start -> {
                            assertThat(start.state()).isEqualTo(StartEntry.State.FAILED);
                            assertThat(start.described().task()).isEqualTo("t9");
                            assertThat(start.exitCode()).isEqualTo(code);
                            assertThat(start.reason()).isNotBlank();
                            assertThat(start.detail()).isNotEmpty();
                        });
    }
}
