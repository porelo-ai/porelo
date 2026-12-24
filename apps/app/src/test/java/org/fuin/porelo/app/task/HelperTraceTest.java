package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import org.fuin.porelo.app.TaskProcessFixture;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.taskstate.TaskRunner;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.gate.GateMode;
import org.fuin.porelo.gate.GitGate;
import org.fuin.porelo.runtime.TestRuntimes;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.fuin.porelo.telemetry.Span;
import org.fuin.porelo.testing.Adapters;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.testing.RecordedHere;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests for what a helper that serves a task is told of telemetry. Harm guarded: a helper that runs
 * as long as its task records itself under the name of a command, or in a trace of someone else.
 */
class HelperTraceTest {

    @TempDir Path dir;

    @ParameterizedTest
    @CsvSource({
        "vault, porelo-vault",
        "repository, porelo-repositories",
        "gate, porelo-gate",
        "watcher, porelo-clearance",
        "egress, porelo-egress",
        "builds, porelo-builds"
    })
    void aServingHelperIsToldItsNameAndTheTraceOfTheStart(final String helper, final String name) {
        final ProcessBuilder builder = new ProcessBuilder("true");
        builder.environment().put("OTEL_EXPORTER_OTLP_HEADERS", "marker-value");
        try (RecordedHere here = new RecordedHere();
                Span start = here.span()) {
            HelperStarts.traced(helper, builder);

            assertThat(builder.environment())
                    .containsEntry("OTEL_SERVICE_NAME", name)
                    .containsEntry("TRACEPARENT", start.trace())
                    .as("a header may hold a key")
                    .doesNotContainValue("marker-value");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"relay", "reader", "port-1"})
    void aHelperInTheTasksNetworkIsToldNothing(final String helper) {
        final ProcessBuilder builder = new ProcessBuilder("true");
        final Map<String, String> before = new HashMap<>(builder.environment());

        HelperStarts.traced(helper, builder);

        assertThat(builder.environment()).isEqualTo(before);
    }

    @Test
    void aTasksGateIsStartedWithItsNameAndTheTrace() throws Exception {
        final PoreloContext context =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(
                                        XdgPaths.of(TaskProcessFixture.inside(dir)::apply, dir),
                                        dir.resolve("bin")),
                                arguments -> 0)
                        .withRuntimes(TestRuntimes.PODMAN);
        final String container = "porelo-uc-example";
        Files.createDirectories(context.paths().tasks().containerState(container));
        final Map<String, String> told = new HashMap<>();
        final GateWiring wiring =
                new GateWiring(
                        context,
                        (name, command, environment, phase) -> {
                            throw new AssertionError("a gate that did not start is not recorded");
                        },
                        dir.resolve("project.yml"),
                        null,
                        null,
                        builder -> {
                            told.putAll(builder.environment());
                            throw new IOException("none is started here");
                        });
        try (RecordedHere here = new RecordedHere();
                Span start = here.span()) {
            final boolean started =
                    wiring.startGate(
                            TaskRunner.of(context),
                            TaskWorkspace.gated(
                                    new GitGate(
                                            new FakeCommandRunner(),
                                            dir.resolve("mirror.git"),
                                            GateMode.GATEKEEPING,
                                            null),
                                    "127.0.0.1"),
                            null,
                            container,
                            "example",
                            ProjectReader.read(
                                    new StringReader(
                                            """
                                            project:
                                              name: uc
                                              security_class: guarded
                                            image:
                                              from: ubuntu:24.04
                                            """),
                                    "test"),
                            null,
                            null,
                            new PrintWriter(Writer.nullWriter()),
                            new PrintWriter(new StringWriter()));

            assertThat(started).isFalse();
            assertThat(told)
                    .containsEntry("OTEL_SERVICE_NAME", "porelo-gate")
                    .containsEntry("TRACEPARENT", start.trace())
                    .containsKey("PORELO_GATE_TOKEN");
        }
    }

    @Test
    void aTasksFollowerOfBuildsIsStartedWithItsNameAndTheTrace() throws Exception {
        // Harm: the builds of a task are followed under the name of a command, in no trace.
        final String container = "porelo-uc-example";
        final RecordingRuntime runtime = new RecordingRuntime();
        final RecordingRuntime.Task task = new RecordingRuntime.Task(container, "c0ffee");
        task.running = true;
        runtime.state().tasks.put(container, task);
        final PoreloContext context =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(
                                        XdgPaths.of(TaskProcessFixture.inside(dir)::apply, dir),
                                        dir.resolve("bin")),
                                arguments -> 0)
                        .withRuntimes(settings -> runtime);
        Files.createDirectories(context.paths().tasks().containerState(container));
        Adapters.install(
                context.paths().adapterRoots().getFirst(), "some-forge", "#!/bin/sh\nexit 1\n");
        final Project project =
                ProjectReader.read(
                        new StringReader(
                                """
                                project:
                                  name: uc
                                  security_class: online
                                  upstream: https://forge.example/uc.git
                                image:
                                  from: ubuntu:24.04
                                builds:
                                  adapter: some-forge
                                  address: https://forge.example/
                                """),
                        "test");
        final Map<String, String> told = new HashMap<>();
        final StringWriter err = new StringWriter();
        final BuildsWiring wiring =
                new BuildsWiring(
                        context,
                        (name, command, environment, phase) -> {
                            throw new AssertionError("a helper that did not start is not recorded");
                        },
                        builder -> {
                            // These two alone: a failure prints them, and the rest may hold a key.
                            told.putAll(builder.environment());
                            told.keySet().retainAll(Set.of("OTEL_SERVICE_NAME", "TRACEPARENT"));
                            throw new IOException("none is started here");
                        });
        try (RecordedHere here = new RecordedHere();
                Span start = here.span()) {
            wiring.start(
                    project,
                    project.repository("uc"),
                    container,
                    "porelo/example",
                    null,
                    new PrintWriter(Writer.nullWriter()),
                    new PrintWriter(err, true));

            assertThat(told)
                    .as("said: %s", err)
                    .containsEntry("OTEL_SERVICE_NAME", "porelo-builds")
                    .containsEntry("TRACEPARENT", start.trace());
        }
    }
}
