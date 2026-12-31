package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.app.base.PoreloContext;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * A start that names a directory of the host. Harm: a task gets a person's directory nobody was
 * reminded about, or a person believes a task has one that was dropped.
 */
class HostDirectoryStartTest extends TaskRunCommandSupport {

    private final List<String> asked = new ArrayList<>();

    /** A person at a terminal who answers the reminder with this. */
    private void atATerminal(final @Nullable String answer) {
        startSet =
                start -> {
                    start.terminal = () -> true;
                    start.remindingBy(
                            question -> {
                                asked.add(question);
                                return answer;
                            });
                };
    }

    private int start(final Path dir, final Path directory, final String... more)
            throws IOException {
        final PoreloContext context = context(dir, true);
        return start(context, projectFile(dir, MINIMAL), directory, more);
    }

    private int start(
            final PoreloContext context,
            final String project,
            final Path directory,
            final String... more) {
        final List<String> args =
                new ArrayList<>(
                        List.of(
                                "task",
                                "start",
                                "shell",
                                "-p",
                                project,
                                "--detach",
                                "--attach",
                                "shell",
                                "--host-directory",
                                directory.toString()));
        args.addAll(List.of(more));
        return execute(context, args.toArray(String[]::new));
    }

    private void nothingWasMade() {
        assertThat(runner.lines())
                .as("nothing is built, made or started")
                .noneMatch(line -> line.contains("podman build"))
                .noneMatch(line -> line.contains("podman create"))
                .noneMatch(line -> line.contains("podman start"));
    }

    @Test
    void aScriptThatDoesNotAcceptTheReminderMakesNothingAndIsToldHow(@TempDir final Path dir)
            throws IOException {
        final Path shared = Files.createDirectory(dir.resolve("shared"));

        assertThat(start(dir, shared, "--yes")).as("said: %s", err).isEqualTo(64);

        assertThat(err.toString())
                .as("how to accept, and what")
                .contains("--accept-reminder", shared.toString());
        nothingWasMade();
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "n", "maybe"})
    void onlyAYesAcceptsTheReminder(final @Nullable String answer, @TempDir final Path dir)
            throws IOException {
        final Path shared = Files.createDirectory(dir.resolve("shared"));
        atATerminal(answer);

        // The general yes does not answer it either.
        assertThat(start(dir, shared, "--yes")).as("said: %s", err).isEqualTo(64);

        assertThat(asked).as("the person was asked").hasSize(1);
        assertThat(err.toString())
                .as("which directory of which host")
                .contains(shared.toString(), org.fuin.porelo.app.account.MachineName.hostName());
        nothingWasMade();
    }

    // The directory is not there, so the launch itself says that both reached it.
    @Test
    void anAcceptedDirectoryIsHandedToTheLaunch(@TempDir final Path dir) throws IOException {
        final Path gone = dir.resolve("gone");
        atATerminal("y");

        assertThat(start(dir, gone)).as("said: %s", err).isEqualTo(64);

        assertThat(asked).as("asked once").hasSize(1);
        assertThat(err.toString()).contains(gone + " of this host is not mounted: nothing is");
        nothingWasMade();
    }

    @Test
    void theOptionAcceptsForAScriptWithoutAQuestion(@TempDir final Path dir) throws IOException {
        final Path gone = dir.resolve("gone");

        assertThat(start(dir, gone, "--accept-reminder")).as("said: %s", err).isEqualTo(64);

        assertThat(err.toString()).contains(gone + " of this host is not mounted: nothing is");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aTaskThatIsThereTakesNoneAndNobodyIsAsked(final boolean running, @TempDir final Path dir)
            throws IOException {
        final PoreloContext context = context(dir, true);
        existing(running ? RUNNING_SHELL : STOPPED_SHELL);
        final Path shared = Files.createDirectory(dir.resolve("shared"));
        atATerminal("y");

        assertThat(start(context, projectFile(dir, MINIMAL), shared))
                .as("said: %s", err)
                .isEqualTo(64);

        assertThat(refusedWith).containsExactly(StartRefusal.TASK_KEPT_AS_MADE);
        assertThat(err.toString())
                .as("stopping it would not help")
                .doesNotContain("task stop")
                .contains("--host-directory");
        assertThat(asked).as("no reminder for a start that is refused").isEmpty();
        assertThat(execCalls).as("nothing gone into").isEmpty();
        nothingWasMade();
    }

    // Harm: a script believes that the acceptance adds the directory to the task that is there.
    @Test
    void anAcceptanceAddsNoDirectoryToATaskThatIsThere(@TempDir final Path dir) throws IOException {
        final PoreloContext context = context(dir, true);
        existing(STOPPED_SHELL);
        final Path shared = Files.createDirectory(dir.resolve("shared"));

        assertThat(start(context, projectFile(dir, MINIMAL), shared, "--accept-reminder"))
                .as("said: %s", err)
                .isEqualTo(64);

        assertThat(refusedWith).containsExactly(StartRefusal.TASK_KEPT_AS_MADE);
        nothingWasMade();
    }

    // Harm: every start of the morning asks again, until nobody reads the reminder.
    @Test
    void aStartThatNamesNoDirectoryAsksNothing(@TempDir final Path dir) throws IOException {
        final PoreloContext context = context(dir, true);
        existing(STOPPED_SHELL);
        atATerminal("n");

        execute(context, "task", "start", "shell", "-p", projectFile(dir, MINIMAL), "--detach");

        assertThat(asked).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"shared", "/srv/a:b"})
    void aPathThatCannotBeMountedIsRefusedBeforeAnyQuestion(
            final String path, @TempDir final Path dir) throws IOException {
        atATerminal("y");

        assertThat(start(dir, Path.of(path))).as("said: %s", err).isEqualTo(64);

        assertThat(asked).isEmpty();
        nothingWasMade();
    }

    // Harm: the tasks a restart took down come back without the directory the person named.
    @Test
    void bringingTasksBackTakesNoDirectory(@TempDir final Path dir) throws IOException {
        final PoreloContext context = context(dir, true);

        final picocli.CommandLine cli = org.fuin.porelo.app.PoreloCli.commandLine(context);
        cli.setOut(new java.io.PrintWriter(out));
        cli.setErr(new java.io.PrintWriter(err));

        assertThat(cli.execute("task", "start", "--restarted", "--host-directory", "/srv/shared"))
                .isEqualTo(64);
        assertThat(err.toString()).contains("--host-directory");
    }

    // Harm: another host's start asks nobody and is refused, or mounts what nobody accepted.
    @Test
    void aStartOnAHostTakesTheDirectoryUnjudgedAndTheAcceptanceOnce(@TempDir final Path dir)
            throws IOException {
        final String[] start = {
            "task", "start", "fix", "-p", "uc", "--host", "a@h", "--host-directory", "only/there"
        };

        assertThat(hostArguments(dir, start))
                .contains("--host-directory=only/there")
                .noneMatch(argument -> argument.startsWith("--accept-reminder"));
        final List<String> refusing = new ArrayList<>(List.of(start));
        refusing.add("--accept-reminder=false");
        assertThat(hostArguments(dir, true, refusing.toArray(String[]::new)))
                .as("a yes here is what the host is told, and nothing against it")
                .containsOnlyOnce("--accept-reminder")
                .doesNotContain("--accept-reminder=false")
                .endsWith("--", "fix");
    }

    @Test
    void aStartOnAHostIsNotMadeWithoutTheAcceptance(@TempDir final Path dir) throws IOException {
        final PoreloContext context =
                context(dir, true, name -> "SSH_AUTH_SOCK".equals(name) ? "/no/agent" : null);
        final String[] start = {
            "task",
            "start",
            "fix",
            "-p",
            "uc",
            "--host",
            "alice@build.example",
            "--host-directory",
            "/srv/shared"
        };
        startSet = given -> given.organization = asking -> reached();

        assertThat(execute(context, start)).as("a script: %s", err).isEqualTo(64);
        assertThat(err.toString()).contains("--accept-reminder", "alice@build.example");

        err.getBuffer().setLength(0);
        startSet =
                given -> {
                    given.organization = asking -> reached();
                    given.terminal = () -> true;
                    given.remindingBy(
                            question -> {
                                asked.add(question);
                                return "n";
                            });
                };
        assertThat(execute(context, start)).as("a person who says no: %s", err).isEqualTo(64);
        assertThat(asked).hasSize(1);
        assertThat(err.toString())
                .as("which directory of which host")
                .contains("/srv/shared", "alice@build.example");
    }

    private static <T> T reached() {
        throw new AssertionError("the start went on to the host");
    }
}
