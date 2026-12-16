package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.task.StartsHolds;
import org.fuin.porelo.app.taskstate.StartSpec;
import org.fuin.porelo.app.taskstate.TaskRunner;
import org.fuin.porelo.app.taskstate.TaskWiring;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.runtime.ImageLayers;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Pins that a start's container is made through its gate, after its image is built: the last moment
 * a start can still be refused with nothing made.
 */
class TaskCreationGateTest {

    private static final String CONTAINER = "porelo-local-limits";

    @TempDir Path dir;

    private final RecordingRuntime runtime = new RecordingRuntime();

    private List<String> asked() {
        return runtime.state().asked;
    }

    private long count(final String call) {
        return asked().stream().filter(line -> line.startsWith(call + " ")).count();
    }

    @Test
    void theGateIsAskedAfterTheImageIsBuiltAndBeforeTheContainerIsMade() throws IOException {
        final List<String> seen = new ArrayList<>();

        start(
                start -> {
                    seen.add(
                            "gate after "
                                    + count("build")
                                    + " build, "
                                    + count("create")
                                    + " create");
                    return start.run();
                });

        assertThat(seen).containsExactly("gate after 1 build, 0 create");
        assertThat(asked()).containsSubsequence("create " + CONTAINER, "start " + CONTAINER);
    }

    @Test
    void aGateThatRefusesLeavesNoContainer() {
        assertThatThrownBy(
                        () ->
                                start(
                                        start -> {
                                            throw new IllegalStateException("held");
                                        }))
                .hasMessage("held");

        assertThat(count("create")).isZero();
        assertThat(count("start")).isZero();
        assertThat(runtime.state().tasks).doesNotContainKey(CONTAINER);
    }

    @Test
    void aStopBetweenTheCreateAndTheStartFindsTheContainerStarted() throws Exception {
        final StartsHolds holds = holds(LimitFactors.DEFAULT);
        final List<String> order = java.util.Collections.synchronizedList(new ArrayList<>());
        final java.util.concurrent.atomic.AtomicReference<Thread> stop =
                new java.util.concurrent.atomic.AtomicReference<>();
        // A stop of every task comes while the container is made.
        runtime.state()
                .during
                .put(
                        "create",
                        () ->
                                stop.set(
                                        Thread.ofPlatform()
                                                .daemon()
                                                .start(
                                                        () -> {
                                                            holds.holdEmergency("person:cli");
                                                            order.add("held");
                                                        })));
        runtime.state()
                .during
                .put(
                        "start",
                        () -> {
                            if (stop.get() == null) {
                                return;
                            }
                            try {
                                // A stop that is not kept waiting has set its hold by now.
                                stop.get().join(1000);
                            } catch (InterruptedException ex) {
                                Thread.currentThread().interrupt();
                            }
                            order.add("started");
                        });

        start(
                start ->
                        holds.unlessHeld(
                                () -> {
                                    if (holds.emergency() != null) {
                                        throw new IOException("held");
                                    }
                                    return start.run();
                                }));
        stop.get().join(15000);

        assertThat(order)
                .as("the stop sets its hold after the container runs, so its list finds it")
                .containsExactly("started", "held");
    }

    @Test
    void aHoldWrittenPastItsBoundWhileTheContainerIsMadeRemovesItAndStartsNothing()
            throws Exception {
        final StartsHolds holds =
                holds(
                        new LimitFactors(
                                java.math.BigDecimal.ONE,
                                new java.math.BigDecimal("0.1"),
                                java.math.BigDecimal.ONE,
                                java.math.BigDecimal.ONE));
        // A stop that waited past its bound for the lock this start holds writes its hold without
        // it; the container's create comes back only after.
        runtime.state()
                .during
                .put(
                        "create",
                        () -> {
                            final Thread stop =
                                    Thread.ofPlatform()
                                            .daemon()
                                            .start(() -> holds.holdEmergency("person:cli"));
                            try {
                                stop.join(15000);
                            } catch (InterruptedException ex) {
                                Thread.currentThread().interrupt();
                            }
                        });
        final TaskRunner.StartGate gate =
                new TaskRunner.StartGate() {
                    @Override
                    public String starting(final Start start) throws IOException {
                        return holds.unlessHeld(
                                () -> {
                                    if (holds.emergency() != null) {
                                        throw new StartsHolds.Refused("held before");
                                    }
                                    return start.run();
                                });
                    }

                    @Override
                    public void created(final String container) {
                        if (holds.emergency() != null) {
                            throw new StartsHolds.Refused("held after create");
                        }
                    }
                };

        assertThatThrownBy(() -> start(gate))
                .isInstanceOf(StartsHolds.Refused.class)
                .hasMessage("held after create");

        assertThat(holds.emergency()).as("the stop's hold stands").isNotNull();
        assertThat(count("create")).as("the container was made").isEqualTo(1);
        assertThat(count("start")).as("nothing started").isZero();
        assertThat(asked())
                .as("the container it made is removed")
                .contains("forceRemove " + CONTAINER);
        assertThat(runtime.state().tasks).doesNotContainKey(CONTAINER);
    }

    private StartsHolds holds(final LimitFactors factors) {
        return new StartsHolds(
                new PoreloContext(new FakeCommandRunner(), paths(), arguments -> 0)
                        .withLimits(factors));
    }

    private PoreloPaths paths() {
        return new PoreloPaths(
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir),
                dir.resolve("bin"));
    }

    private void start(final TaskRunner.StartGate gate) throws IOException {
        final LimitFactors factors = LimitFactors.DEFAULT;
        final Project project =
                ProjectReader.read(
                        new StringReader(
                                """
                project:
                  name: local
                  security_class: guarded
                image:
                  from: ubuntu:24.04
                repositories:
                  backend:
                """),
                        "local.yml");
        new TaskRunner(new FakeCommandRunner(), paths(), runtime, () -> factors)
                .start(
                        StartSpec.builder()
                                .project(project)
                                .repository(project.repository("backend"))
                                .container(CONTAINER)
                                .layers(ImageLayers.none())
                                .environment(Map.of())
                                .allowedDomains(List.of())
                                .wiring(new TaskWiring("192.0.2.5", 9418, null))
                                .out(new PrintWriter(new StringWriter(), true))
                                .startGate(gate)
                                .build());
    }
}
