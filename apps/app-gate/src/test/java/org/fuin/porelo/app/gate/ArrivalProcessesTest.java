package org.fuin.porelo.app.gate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.signing.AllowedSigner;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ArrivalProcessesTest {

    @Test
    void gitGetsOnlyTheFixedEnvironmentAndTheThreeQuarantineValues(@TempDir Path repository) {
        final Map<String, String> environment =
                Map.of(
                        "PATH",
                        "/chosen/bin",
                        "GIT_QUARANTINE_PATH",
                        "/quarantine",
                        "GIT_OBJECT_DIRECTORY",
                        "/objects",
                        "GIT_ALTERNATE_OBJECT_DIRECTORIES",
                        "/alternate",
                        "HOME",
                        "/untrusted",
                        "GIT_CONFIG_COUNT",
                        "1",
                        "TZ",
                        "other");
        final FakeCommandRunner runner = new FakeCommandRunner();
        final ArrivalProcesses processes =
                new ArrivalProcesses(runner, repository, environment::get);

        processes.gitWithInput("public input", "rev-list", "--stdin");

        final var command = runner.invocations().getFirst();
        assertThat(command.inheritsEnvironment()).isFalse();
        assertThat(command.environment())
                .containsExactlyInAnyOrderEntriesOf(
                        Map.of(
                                "PATH",
                                "/chosen/bin",
                                "LC_ALL",
                                "C",
                                "GIT_CONFIG_NOSYSTEM",
                                "1",
                                "GIT_CONFIG_GLOBAL",
                                "/dev/null",
                                "GIT_ATTR_NOSYSTEM",
                                "1",
                                "GIT_NO_REPLACE_OBJECTS",
                                "1",
                                "GIT_TERMINAL_PROMPT",
                                "0",
                                "GIT_QUARANTINE_PATH",
                                "/quarantine",
                                "GIT_OBJECT_DIRECTORY",
                                "/objects",
                                "GIT_ALTERNATE_OBJECT_DIRECTORIES",
                                "/alternate"));
        assertThat(command.arguments())
                .containsExactly(
                        "git",
                        "--no-replace-objects",
                        "-c",
                        "core.hooksPath=/dev/null",
                        "--git-dir",
                        repository.toAbsolutePath().toString(),
                        "rev-list",
                        "--stdin");
        assertThat(command.input()).isEqualTo("public input");
    }

    @Test
    void keygenGetsPathCLocaleAndUtcOnly(@TempDir Path repository) {
        final FakeCommandRunner runner = new FakeCommandRunner();
        final ArrivalProcesses processes = new ArrivalProcesses(runner, repository, name -> null);

        processes.keygen("-Y", "verify");

        assertThat(runner.invocations().getFirst().environment())
                .containsExactlyInAnyOrderEntriesOf(
                        Map.of("PATH", "/usr/bin:/bin", "LC_ALL", "C", "TZ", "UTC"));
        assertThat(runner.invocations().getFirst().inheritsEnvironment()).isFalse();
    }

    @Test
    void removesTheDirectoryAndEveryPublicScratchFile(@TempDir Path base) {
        final Path scratch = ArrivalProcesses.scratchDirectory(base);
        final Path key = ArrivalProcesses.scratchFile(scratch, "public-", "public material");
        assertThat(key).hasContent("public material");

        ArrivalProcesses.remove(scratch);

        assertThat(scratch).doesNotExist();
    }

    @Test
    void signerLinesRunsKeygenWithItsChosenEnvironmentAndRemovesItsScratchFile(@TempDir Path base)
            throws Exception {
        final Path file = base.resolve("allowed-signers");
        Files.writeString(file, "task:demo:* cert-authority,namespaces=\"git\" ssh-ed25519 AAAA\n");
        final FakeCommandRunner runner = new FakeCommandRunner();
        final Path scratch = ArrivalProcesses.scratchDirectory(base);

        final var lines =
                ArrivalProcesses.signerLines(
                        runner, file, name -> "PATH".equals(name) ? "/chosen/bin" : null, scratch);

        assertThat(lines)
                .containsExactly(
                        new AllowedSigner(
                                "task:demo:*",
                                "ssh-ed25519 AAAA",
                                List.of("cert-authority", "namespaces=\"git\"")));
        assertThat(runner.invocations()).hasSize(1);
        final var command = runner.invocations().getFirst();
        assertThat(command.arguments())
                .containsExactly(
                        "ssh-keygen",
                        "-Y",
                        "match-principals",
                        "-I",
                        "porelo",
                        "-f",
                        command.arguments().getLast());
        assertThat(command.environment())
                .containsExactlyInAnyOrderEntriesOf(
                        Map.of("PATH", "/chosen/bin", "LC_ALL", "C", "TZ", "UTC"));
        assertThat(command.inheritsEnvironment()).isFalse();
        assertThat(Path.of(command.arguments().getLast()).getParent()).isEqualTo(scratch);
        assertThat(scratch).isEmptyDirectory();
    }

    @Test
    void aSignerReadFailureNamesTheInputAndKeepsItsCause(@TempDir Path base) throws Exception {
        final Path missing = base.resolve("missing-signers");

        assertThatThrownBy(
                        () ->
                                ArrivalProcesses.signerLines(
                                        new FakeCommandRunner(), missing, name -> null, base))
                .isInstanceOf(IOException.class)
                .hasMessageStartingWith(missing + ": ")
                .hasCauseInstanceOf(IOException.class);
    }
}
