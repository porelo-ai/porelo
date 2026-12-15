package org.fuin.porelo.app.taskstate;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.runtime.Containerfile;
import org.fuin.porelo.runtime.Podman;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests for how a person's own tmux settings reach a task: copied in as root, so the agent reads
 * them and cannot change them, and nothing at all without the file.
 */
class AccountTmuxTest {

    private static PoreloPaths paths(final Path dir) {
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

    /**
     * Names a stand-in for podman that keeps each call's arguments, one per line, in {@code calls},
     * and what it read on standard input in {@code input}.
     */
    private static Path standIn(final Path dir) throws IOException {
        final Path podman = dir.resolve("podman");
        Files.writeString(
                podman,
                """
                #!/bin/sh
                printf '%%s\\n' "$*" >> '%1$s/calls'
                for a in "$@"; do
                  if [ "$a" = --interactive ]; then cat >> '%1$s/input'; fi
                done
                exit 0
                """
                        .formatted(dir),
                StandardCharsets.UTF_8);
        if (!podman.toFile().setExecutable(true)) {
            throw new IOException("cannot make the stand-in executable");
        }
        System.setProperty(Podman.NAMED, podman.toString());
        return dir.resolve("calls");
    }

    @AfterEach
    void clearTheStandIn() {
        System.clearProperty(Podman.NAMED);
    }

    @Test
    void theAccountsFileIsTheOneBesideItsOtherPoreloSettings(@TempDir final Path dir) {
        assertThat(paths(dir).tasks().accountTmux())
                .isEqualTo(dir.resolve("config/porelo/tmux.conf"));
    }

    @Test
    void withoutTheFileNothingIsCopied(@TempDir final Path dir) throws IOException {
        final Path calls = standIn(dir);
        final TaskRunner runner =
                new TaskRunner(
                        new FakeCommandRunner(),
                        paths(dir),
                        new org.fuin.porelo.runtime.Podman(new FakeCommandRunner()));

        runner.giveAccountTmux("porelo-p-t", new PrintWriter(new StringWriter()));

        assertThat(calls).doesNotExist();
    }

    @Test
    void theFileIsWrittenAsRootAndLeftReadableOnly(@TempDir final Path dir) throws IOException {
        final PoreloPaths paths = paths(dir);
        Files.createDirectories(paths.tasks().accountTmux().getParent());
        Files.writeString(paths.tasks().accountTmux(), "bind -n F5 display-message mine\n");
        final Path calls = standIn(dir);
        final TaskRunner runner =
                new TaskRunner(
                        new FakeCommandRunner(),
                        paths,
                        new org.fuin.porelo.runtime.Podman(new FakeCommandRunner()));

        runner.giveAccountTmux("porelo-p-t", new PrintWriter(new StringWriter()));

        final List<String> steps = Files.readAllLines(calls, StandardCharsets.UTF_8);
        assertThat(steps).hasSize(2);
        assertThat(steps.get(0))
                .contains("exec --user root --interactive")
                .endsWith("dd of=" + Containerfile.ACCOUNT_TMUX_CONF + " status=none");
        assertThat(steps.get(1))
                .contains("exec --user root ")
                .endsWith("chmod 0644 " + Containerfile.ACCOUNT_TMUX_CONF);
        assertThat(dir.resolve("input"))
                .as("the account's settings, on standard input")
                .content()
                .isEqualTo("bind -n F5 display-message mine\n");
    }
}
