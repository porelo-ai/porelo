package org.fuin.porelo.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests for {@link StalePause} and for what {@link Podman} does about it. */
class StalePauseTest {

    private static final String SAID =
            "Error: cannot re-exec process to join the existing user namespace\n";

    /** Above the kernel's largest process id, so nothing ever runs under it. */
    private static final String DEAD = "999999999";

    @TempDir Path runtimeDirectory;

    @TempDir Path proc;

    private final FakeCommandRunner runner = new FakeCommandRunner();

    private Path file;

    @BeforeEach
    void podmansDirectories() throws IOException {
        Files.createDirectory(proc.resolve("1"));
        file = Files.createDirectories(runtimeDirectory.resolve("libpod/tmp")).resolve("pause.pid");
    }

    private Podman podman() {
        return new Podman(
                runner,
                "podman",
                null,
                name -> "XDG_RUNTIME_DIR".equals(name) ? runtimeDirectory.toString() : null);
    }

    private boolean stale(final String said) {
        return StalePause.in(said, runtimeDirectory.toString(), proc).isPresent();
    }

    @Test
    void aDeadProcessInTheFileIsNamedWithTheFile() throws Exception {
        Files.writeString(file, DEAD);

        assertThat(StalePause.in(SAID, runtimeDirectory.toString(), proc))
                .as("the sentence together with a dead pid")
                .contains(new StalePause(file, 999999999L));
        assertThat(stale("Error: something else\n")).as("another failure").isFalse();
    }

    @Test
    void aProcessThatRunsIsNeverCalledDead() throws Exception {
        Files.createDirectory(proc.resolve("4711"));
        Files.writeString(file, "4711\n");
        assertThat(stale(SAID)).as("the process is there").isFalse();

        // /proc mounted with hidepid shows no process of anybody else, so absence says nothing.
        Files.writeString(file, DEAD);
        Files.delete(proc.resolve("1"));
        assertThat(stale(SAID)).as("a /proc that hides processes").isFalse();
    }

    @Test
    void aFileThatIsNoPidIsNotRead() throws Exception {
        assertThat(stale(SAID)).as("no file").isFalse();
        for (final String content :
                List.of("", "0", "-1", "../1", "12 34", "9".repeat(11), "1".repeat(100_000))) {
            Files.writeString(file, content);
            assertThat(stale(SAID)).as("content of %s characters", content.length()).isFalse();
        }
    }

    @Test
    void noLinkIsFollowed() throws Exception {
        final Path elsewhere = Files.writeString(runtimeDirectory.resolve("elsewhere"), DEAD);
        Files.createSymbolicLink(file, elsewhere);
        assertThat(stale(SAID)).as("the file is a link").isFalse();

        Files.delete(file);
        Files.writeString(file, DEAD);
        assertThat(stale(SAID)).as("the same file itself, for contrast").isTrue();
        final Path libpod = runtimeDirectory.resolve("libpod");
        Files.move(libpod, runtimeDirectory.resolve("moved"));
        Files.createSymbolicLink(libpod, runtimeDirectory.resolve("moved"));
        assertThat(stale(SAID)).as("its directory is a link").isFalse();
    }

    @Test
    void aRuntimeDirectoryThatIsNotAnAbsolutePathIsNotLookedIn() {
        assertThat(StalePause.in(SAID, "run/user", proc)).isEmpty();
        assertThat(StalePause.in(SAID, "\0", proc)).isEmpty();
    }

    @Test
    void everyFailedListingNamesTheFileToRemoveAndLeavesIt() throws Exception {
        Files.writeString(file, DEAD);
        runner.failing("podman ps", 125, SAID);
        final Podman podman = podman();

        final List<Runnable> listings =
                List.of(
                        podman::poreloTasks,
                        podman::poreloContainers,
                        podman::containerStates,
                        () -> podman.loginContainers("x"));
        for (final Runnable listing : listings) {
            assertThatThrownBy(listing::run)
                    .isInstanceOf(CommandException.class)
                    .hasMessageContaining(SAID.strip())
                    .hasMessageContaining("remove the file " + file);
        }
        assertThat(file).as("Porelo removes nothing of podman's").hasContent(DEAD);
    }

    @Test
    void aListingThatFailsOtherwiseNamesNoFile() throws Exception {
        Files.writeString(file, DEAD);
        runner.failing("podman ps", 125, "Error: database is locked\n");

        assertThatThrownBy(() -> podman().poreloTasks())
                .isInstanceOf(CommandException.class)
                .hasMessageEndingWith("Error: database is locked");
    }

    @Test
    void theFirstCallAloneIsWrapped() {
        final Podman podman = podman();

        podman.startNamespace(
                command -> {
                    final List<String> wrapped = new ArrayList<>(List.of("systemd-run", "--"));
                    wrapped.addAll(command);
                    return wrapped;
                });
        podman.poreloContainers();

        assertThat(runner.lines())
                .containsExactly(
                        "systemd-run -- podman ps --quiet", "podman ps --all --format {{.Names}}");
    }

    @Test
    void theFirstCallIsMadeAsItIsWhereThereIsNoScope() {
        // Scopes are switched off for unit tests, as they are absent without a user manager.
        podman().startNamespace();

        assertThat(runner.lines()).containsExactly("podman ps --quiet");
    }
}
