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
import org.fuin.porelo.app.base.FileLocks;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.vault.VaultFile;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LoginRunTest {

    @Test
    void runsOnlyTheDeclaredCommandInAHostNetworkContainerWithMemoryForItsConfig(
            @TempDir Path dir) {
        final FakeCommandRunner runner = new FakeCommandRunner();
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
                LoginRun.run(
                        context,
                        () -> {
                            acquired.incrementAndGet();
                            assertThat(executed)
                                    .as("the image build precedes runtime acquisition")
                                    .hasSize(1);
                            assertThat(executed.getFirst()).contains("build");
                            try (var copies =
                                    java.nio.file.Files.list(LoginSweeps.copiesBase(context))) {
                                final Path held =
                                        copies.findFirst().orElseThrow().resolve(LoginSweeps.HELD);
                                assertThat(FileLocks.free(held))
                                        .as("the copies lock is already held")
                                        .isFalse();
                            } catch (java.io.IOException ex) {
                                throw new java.io.UncheckedIOException(ex);
                            }
                            return context.runtime();
                        },
                        new AgentLogin.Signing("example", definition, path -> Optional.empty()),
                        List.of("echo", "marker"),
                        "~/.example",
                        VaultFile.Opener.passphrase("fake-passphrase".toCharArray()),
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
    void anImageBuildFailureDoesNotAcquireTheContainerRuntime(@TempDir Path dir) {
        final var context =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin")),
                                command -> 17)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);

        final var result =
                LoginRun.run(
                        context,
                        () -> {
                            throw new AssertionError(
                                    "the container runtime must wait for the image build");
                        },
                        new AgentLogin.Signing("example", definition(), path -> Optional.empty()),
                        List.of("echo", "marker"),
                        "~/.example",
                        VaultFile.Opener.passphrase("fake-passphrase".toCharArray()),
                        null,
                        new PrintWriter(new StringWriter()));

        assertThat(result.outcome()).isEqualTo(AgentLogin.Outcome.FAILED);
        assertThat(result.detail()).contains("podman exited with 17");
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
