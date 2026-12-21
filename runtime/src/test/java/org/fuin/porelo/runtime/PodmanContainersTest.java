package org.fuin.porelo.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.runtime.container.TaskContainers;
import org.fuin.porelo.runtime.container.TaskContainersContract;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;

/** Runs the {@link TaskContainers} contract against podman, over a fake command runner. */
class PodmanContainersTest extends TaskContainersContract {

    @Test
    void aRuntimeThatCannotBeStartedKeepsItsCauseAndDiagnostic() {
        final CommandException failure =
                new CommandException(
                        Command.of("podman"),
                        new java.io.IOException("runtime executable is missing"),
                        "runtime start diagnostic");
        final TaskContainers containers =
                new Podman(
                                command -> {
                                    throw failure;
                                })
                        .recognizing(name -> "a1b2c3")
                        .containers();

        assertThatThrownBy(() -> containers.idOf("porelo-p-real"))
                .isInstanceOf(RuntimeUnreachable.class)
                .hasMessageContaining("runtime start diagnostic")
                .hasCause(failure);
    }

    @Test
    void aSuccessfulInspectWithoutAnIdDoesNotConfirmAbsence() {
        final TaskContainers containers =
                new Podman(new FakeCommandRunner()).recognizing(name -> "a1b2c3").containers();

        assertThatThrownBy(() -> containers.idOf("porelo-p-real"))
                .isInstanceOf(RuntimeUnreachable.class)
                .hasMessageContaining("no container id");
    }

    @Test
    void aFailedInspectKeepsTheRuntimesDiagnosticAndResult() {
        final FakeCommandRunner runner =
                new FakeCommandRunner().failing("{{.Id}}", 125, "runtime socket is offline");
        final TaskContainers containers =
                new Podman(runner).recognizing(name -> "a1b2c3").containers();

        assertThatThrownBy(() -> containers.idOf("porelo-p-real"))
                .isInstanceOf(RuntimeUnreachable.class)
                .hasMessageContaining("runtime socket is offline")
                .cause()
                .isInstanceOfSatisfying(
                        CommandException.class,
                        failure -> {
                            assertThat(failure.standardError())
                                    .isEqualTo("runtime socket is offline");
                            assertThat(failure.getResult()).isNotNull();
                        });
    }

    @Test
    void aConfirmedMissingRecordedContainerHasNoId() {
        final FakeCommandRunner runner =
                new FakeCommandRunner().failing("{{.Id}}", 125, "Error: no such container a1b2c3");
        final TaskContainers containers =
                new Podman(runner).recognizing(name -> "a1b2c3").containers();

        assertThat(containers.idOf("porelo-p-real")).isEmpty();
    }

    @Override
    protected TaskContainers givenRuntimeUnreachable(final Row row, final String problem) {
        final FakeCommandRunner runner = new FakeCommandRunner().failing("{{.Id}}", 125, problem);
        return new Podman(runner)
                .recognizing(name -> row.name().equals(name) ? row.id() : null)
                .containers();
    }

    @Override
    protected TaskContainers given(final List<Row> rows, final Map<String, String> logins) {
        final FakeCommandRunner runner = new FakeCommandRunner();
        final StringBuilder tasks = new StringBuilder();
        final StringBuilder names = new StringBuilder();
        final StringBuilder states = new StringBuilder();
        final Map<String, String> recorded = new HashMap<>();
        for (final Row row : rows) {
            // Names, Status, StartedAt, ExitedAt, project, class, repository, commit, ID, task.
            tasks.append(row.name())
                    .append('\t')
                    .append(row.running() ? "Up 1 minute" : "Exited (0) 1 minute ago")
                    .append("\t1700000000\t1700000060\t")
                    .append(row.project() == null ? "" : row.project())
                    .append("\tguarded\t\t\t")
                    .append(row.id())
                    .append("\t\n");
            names.append(row.name()).append('\n');
            states.append(row.id()).append('\t').append(row.running() ? "running" : "exited");
            states.append('\n');
            if (row.recorded()) {
                recorded.put(row.name(), row.id());
            }
        }
        final StringBuilder loginLines = new StringBuilder();
        logins.forEach(
                (name, value) -> {
                    loginLines.append(name).append('\t').append(value).append('\n');
                    // podman ps --all lists a login container among the identities too.
                    states.append("login-").append(Math.abs(name.hashCode())).append("\texited\n");
                });
        names.append(String.join("\n", logins.keySet())).append('\n');

        // Matched by the first entry the command line contains, so the longer formats go first.
        runner.answering("{{.StartedAt}}", tasks.toString());
        runner.answering(
                "{{.Names}}\t{{index .Labels \"" + LOGIN_LABEL + "\"}}", loginLines.toString());
        runner.answering("{{.ID}}\t{{.State}}", states.toString());
        for (final Row row : rows) {
            runner.answering("{{.State.Pid}} " + row.id(), row.running() ? "4242" : "0");
            runner.answering("{{.State.Status}} " + row.id(), row.running() ? "running" : "exited");
            runner.answering("{{.Id}} " + row.id(), row.id());
        }
        runner.failing("{{.State.Status}}", 125, "Error: no such container");
        runner.failing("{{.Id}}", 125, "Error: no such container");
        runner.failing("rm --force", 125, "Error: no such container");
        runner.answering(" create ", "c0ffee");
        runner.answering("--format {{.Names}}", names.toString());
        return new Podman(runner).recognizing(recorded::get).containers();
    }
}
