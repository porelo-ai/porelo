package org.fuin.porelo.app.vault;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.fuin.porelo.agent.api.AgentDefinition;
import org.fuin.porelo.agent.api.AgentDefinitionReader;
import org.fuin.porelo.app.account.FileLocks;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.runtime.container.ContainerRuntime;
import org.fuin.porelo.runtime.container.RuntimeFacts;
import org.fuin.porelo.runtime.container.RuntimeHost;
import org.fuin.porelo.runtime.container.TaskCommands;
import org.fuin.porelo.runtime.container.TaskContainers;
import org.fuin.porelo.runtime.container.TaskFiles;
import org.fuin.porelo.runtime.container.TaskImages;
import org.fuin.porelo.runtime.container.TaskNetwork;
import org.fuin.porelo.runtime.container.TaskProcesses;
import org.fuin.porelo.runtime.container.TaskRestarts;
import org.fuin.porelo.runtime.container.TaskSessions;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.vault.VaultFile;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LoginRunTest {

    @Test
    void runsOnlyTheDeclaredCommandInAHostNetworkContainerWithMemoryForItsConfig(
            @TempDir Path dir) {
        // The login has exited: the runtime names no run for it.
        final FakeCommandRunner runner = new FakeCommandRunner();
        final RecordingRuntime recorded = new RecordingRuntime();
        final List<List<String>> executed = new ArrayList<>();
        final var context =
                new PoreloContext(
                                runner,
                                new PoreloPaths(
                                        XdgPaths.of(
                                                name ->
                                                        "XDG_RUNTIME_DIR".equals(name)
                                                                ? dir.resolve("run").toString()
                                                                : null,
                                                dir),
                                        dir.resolve("bin")),
                                command -> {
                                    executed.add(List.copyOf(command));
                                    return 0;
                                })
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN)
                        .withLimits(LimitFactors.parse("polling=0.1"));
        final var definition = definition();

        final var acquired = new AtomicInteger();
        final var result =
                new LoginRun(
                                context,
                                withRuntime(
                                        context,
                                        () -> {
                                            acquired.incrementAndGet();
                                            assertThat(executed)
                                                    .as(
                                                            "the image build precedes runtime acquisition")
                                                    .hasSize(1);
                                            assertThat(executed.getFirst()).contains("build");
                                            try (var copies =
                                                    java.nio.file.Files.list(
                                                            LoginSweeps.copiesBase(context))) {
                                                final Path held =
                                                        copies.findFirst()
                                                                .orElseThrow()
                                                                .resolve(LoginSweeps.HELD);
                                                assertThat(FileLocks.free(held))
                                                        .as("the copies lock is already held")
                                                        .isFalse();
                                            } catch (java.io.IOException ex) {
                                                throw new java.io.UncheckedIOException(ex);
                                            }
                                            return askedOf(context.runtime(), recorded);
                                        }))
                        .run(
                                new AgentLogin.Signing(
                                        "example", definition, path -> Optional.empty()),
                                List.of("echo", "marker"),
                                "~/.example",
                                VaultFile.Opener.passphrase("fake-passphrase".toCharArray()),
                                null,
                                null,
                                new PrintWriter(new StringWriter()));

        assertThat(result.outcome())
                .as(result.detail())
                .isEqualTo(AgentLogin.Outcome.NOTHING_TO_COLLECT);
        assertThat(acquired).hasValue(1);
        final var run =
                executed.stream().filter(line -> line.contains("run")).findFirst().orElseThrow();
        assertThat(run)
                .containsSubsequence(
                        "run",
                        "--detach-keys",
                        "ctrl-]",
                        "--interactive",
                        "--tty",
                        "--log-driver",
                        "none",
                        "--network",
                        "host",
                        "--label",
                        "porelo.login.agent=example");
        assertThat(run)
                .containsSubsequence(
                        "--mount",
                        "type=tmpfs,destination=/home/agent/.example,tmpfs-mode=0700,chown");
        assertThat(run.subList(run.size() - 2, run.size())).containsExactly("echo", "marker");
        assertThat(run).doesNotContain("--annotation", "--env", "--volume");
        assertThat(LoginSweeps.copiesBase(context)).isEmptyDirectory();
    }

    @Test
    void aLoginWhoseRunCannotBeAskedStoresNothingFailsAndRemovesItsContainer(@TempDir Path dir) {
        // The login's exit was not seen, and whether it still runs cannot be asked.
        final FakeCommandRunner runner = new FakeCommandRunner();
        final RecordingRuntime recorded = new RecordingRuntime();
        recorded.state().refusing.put("markOf", "the runtime does not answer");
        final var context =
                new PoreloContext(
                                runner,
                                new PoreloPaths(
                                        XdgPaths.of(
                                                name ->
                                                        "XDG_RUNTIME_DIR".equals(name)
                                                                ? dir.resolve("run").toString()
                                                                : null,
                                                dir),
                                        dir.resolve("bin")),
                                command -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN)
                        .withLimits(LimitFactors.parse("polling=0.1"));

        final var result =
                new LoginRun(
                                context,
                                withRuntime(context, () -> askedOf(context.runtime(), recorded)))
                        .run(
                                new AgentLogin.Signing(
                                        "example", definition(), path -> Optional.empty()),
                                List.of("echo", "marker"),
                                "~/.example",
                                VaultFile.Opener.passphrase("fake-passphrase".toCharArray()),
                                null,
                                null,
                                new PrintWriter(new StringWriter()));

        assertThat(result.outcome()).as(result.detail()).isEqualTo(AgentLogin.Outcome.FAILED);
        assertThat(result.detail())
                .contains("could not be asked of the runtime")
                .contains("nothing was stored");
        assertThat(recorded.state().asked)
                .as("its container is removed")
                .anyMatch(asked -> asked.startsWith("remove "));
    }

    @Test
    void anImageBuildFailureDoesNotAcquireTheContainerRuntime(@TempDir Path dir) {
        final var context =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin")),
                                command -> 17)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);

        final var result =
                new LoginRun(
                                context,
                                withRuntime(
                                        context,
                                        () -> {
                                            throw new AssertionError(
                                                    "the container runtime must wait for the image"
                                                            + " build");
                                        }))
                        .run(
                                new AgentLogin.Signing(
                                        "example", definition(), path -> Optional.empty()),
                                List.of("echo", "marker"),
                                "~/.example",
                                VaultFile.Opener.passphrase("fake-passphrase".toCharArray()),
                                null,
                                null,
                                new PrintWriter(new StringWriter()));

        assertThat(result.outcome()).isEqualTo(AgentLogin.Outcome.FAILED);
        assertThat(result.detail()).contains("podman exited with 17");
    }

    /** Podman's runtime, but for its containers, which the recording runtime answers for. */
    private static ContainerRuntime askedOf(
            final ContainerRuntime machine, final RecordingRuntime recorded) {
        return new ContainerRuntime() {
            @Override
            public TaskContainers containers() {
                return recorded.containers();
            }

            @Override
            public Optional<TaskRestarts> restarts() {
                return machine.restarts();
            }

            @Override
            public TaskCommands commands() {
                return machine.commands();
            }

            @Override
            public TaskFiles files() {
                return machine.files();
            }

            @Override
            public TaskSessions sessions() {
                return machine.sessions();
            }

            @Override
            public java.util.Optional<TaskImages> images() {
                return machine.images();
            }

            @Override
            public RuntimeFacts facts() {
                return machine.facts();
            }

            @Override
            public java.util.Optional<TaskProcesses> processes() {
                return machine.processes();
            }

            @Override
            public java.util.Optional<RuntimeHost> host() {
                return machine.host();
            }

            @Override
            public TaskNetwork network() {
                return machine.network();
            }
        };
    }

    /** The machine's own parts, but for the container runtime. */
    private static AgentLogin.Parts withRuntime(
            final PoreloContext context,
            final java.util.function.Supplier<org.fuin.porelo.runtime.container.ContainerRuntime>
                    runtime) {
        final AgentLogin.Parts own = AgentLogin.Parts.of(context);
        return new AgentLogin.Parts(
                own.agents(), own.vault(), own.opening(), runtime, own.tokens());
    }

    private static AgentDefinition definition() {
        return AgentDefinitionReader.read(
                new StringReader(
                        """
                        name: example
                        binary: echo
                        git_identity:
                          name: Example
                          email: noreply@example.com
                        headless:
                          prompt_flag: '-p'
                        config_dir: ~/.example
                        login:
                          arguments: [marker]
                          flow: paste-code
                                """),
                "test.yaml");
    }
}
