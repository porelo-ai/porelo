package org.fuin.porelo.app.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloPaths;
import org.fuin.porelo.app.model.ProjectNames;
import org.fuin.porelo.core.config.XdgPaths;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Guards the lifetime and nesting of the shared project, label and task reads. */
@Tag("slow")
class WatchPeersTest {
    @TempDir Path dir;
    private final TransportTestRunner runner = new TransportTestRunner();

    private WatchPeers peers() {
        final PoreloContext context =
                new PoreloContext(
                                runner,
                                new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin")),
                                arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        return new WatchPeers(MessageWatch.Parts.of(context));
    }

    @Test
    void labelsAreReusedForFiveSecondsAndReadAgainAfterTheyExpire() throws Exception {
        final WatchPeers peers = peers();
        final long started = System.nanoTime();
        final ProjectNames.Read first = peers.read();
        final int reads = runner.invocations().size();
        Thread.sleep(50);

        assertThat(peers.read()).isSameAs(first);
        assertThat(runner.invocations()).hasSize(reads);

        final long end = System.nanoTime() + Duration.ofSeconds(8).toNanos();
        ProjectNames.Read after = peers.read();
        while (after == first && System.nanoTime() < end) {
            Thread.sleep(20);
            after = peers.read();
        }
        assertThat(after).as("the five-second label cache expired").isNotSameAs(first);
        assertThat(System.nanoTime() - started)
                .as("the label cache was kept for its full interval")
                .isGreaterThanOrEqualTo(Duration.ofSeconds(5).minusMillis(10).toNanos());
        assertThat(runner.invocations().size()).isGreaterThan(reads);
    }

    @Test
    void onePassReusesItsProjectsLabelsAndTasksIncludingInsideANestedPass() {
        final WatchPeers peers = peers();
        peers.readOnce(
                () -> {
                    final var projects = peers.projects();
                    final ProjectNames.Read labels = peers.read();
                    final var tasks = peers.tasks();
                    assertThat(tasks).isNotNull();
                    final int reads = runner.invocations().size();
                    peers.readOnce(
                            () -> {
                                assertThat(peers.projects()).isSameAs(projects);
                                assertThat(peers.read()).isSameAs(labels);
                                assertThat(peers.tasks()).isSameAs(tasks);
                                assertThat(runner.invocations()).hasSize(reads);
                                return Boolean.TRUE;
                            });
                    assertThat(peers.read()).isSameAs(labels);
                    return Boolean.TRUE;
                });
        assertThat(peers.tasks()).as("the thread keeps no task read between passes").isNull();
    }

    @Test
    void aFailedPassLeavesNoReadOnItsThread() {
        final WatchPeers peers = peers();
        final AtomicReference<ProjectNames.Read> during = new AtomicReference<>();
        assertThatThrownBy(
                        () ->
                                peers.readOnce(
                                        () -> {
                                            during.set(peers.read());
                                            throw new IllegalStateException("the pass failed");
                                        }))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("the pass failed");

        assertThat(peers.tasks()).isNull();
        assertThat(peers.read()).isNotSameAs(during.get());
    }
}
