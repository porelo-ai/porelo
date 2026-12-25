package org.fuin.porelo.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.runtime.container.TaskContainers;
import org.fuin.porelo.runtime.container.TaskContainersContract;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;

/** Runs the {@link TaskContainers} contract against podman, over a fake command runner. */
class PodmanContainersTest extends TaskContainersContract {

    /** When the first run's process started, as the host's process table says. */
    private static final long FIRST = 100;

    /** The runner of the machine given last, which the run questions' answers change on. */
    private FakeCommandRunner last = new FakeCommandRunner();

    /** The live ids Porelo recorded on the machine given last, by name. */
    private final Map<String, String> recorded = new HashMap<>();

    /** The start of a question about a container's run, its target following. */
    private static final String PID = "{{.State.Pid}} {{.ID}} ";

    /** The host's process table of the machine given last: each process id's start. */
    private final Map<Long, Long> table = new HashMap<>();

    @Override
    protected void stopped(final Row row) {
        last.answering(PID + row.id(), "0 " + row.id());
    }

    @Override
    protected void startedAgain(final Row row) {
        // The same process id again, as the host may give it: only its start tells the runs apart.
        last.answering(PID + row.id(), "4242 " + row.id());
        table.put(4242L, FIRST + 90);
    }

    @Override
    protected void removed(final Row row) {
        last.failing(PID + row.id(), 125, "Error: no such container " + row.id());
    }

    @Override
    protected void madeAgain(final Row row, final String id) {
        last.failing(PID + row.id(), 125, "Error: no such container " + row.id());
        last.answering(PID + id, "4242 " + id);
        last.answering(PID + row.name(), "4242 " + id);
        if (row.recorded()) {
            recorded.put(row.name(), id);
        }
    }

    @Override
    protected void unanswering(final String problem) {
        last.failing(PID + REAL.id(), 125, problem);
    }

    @Override
    protected void timingOut() {
        last.timingOut("{{.State.Pid}}");
    }

    @Test
    void aProcessIdThatChangedWhileTheMarkWasReadGivesNoMark() {
        final AtomicInteger asked = new AtomicInteger();
        final TaskContainers containers =
                new Podman(
                                command ->
                                        new CommandResult(
                                                command,
                                                0,
                                                asked.getAndIncrement() == 0
                                                        ? "4242 a1b2c3"
                                                        : "4343 a1b2c3",
                                                ""))
                        .recognizing(name -> "a1b2c3")
                        .startedBy(pid -> Optional.of(FIRST))
                        .containers();

        assertThatThrownBy(() -> containers.markOf("porelo-p-real"))
                .isInstanceOf(RuntimeUnreachable.class)
                .hasMessageContaining("changed while it was read");
    }

    @Test
    void aContainerMadeAgainWhileTheMarkWasReadGivesNoMark() {
        final AtomicInteger asked = new AtomicInteger();
        final TaskContainers containers =
                new Podman(
                                command ->
                                        new CommandResult(
                                                command,
                                                0,
                                                asked.getAndIncrement() == 0
                                                        ? "4242 a1b2c3"
                                                        : "4242 b9b9b9",
                                                ""))
                        .startedBy(pid -> Optional.of(FIRST))
                        .containers();

        assertThatThrownBy(() -> containers.markOf("porelo-login-1700000000000"))
                .isInstanceOf(RuntimeUnreachable.class)
                .hasMessageContaining("changed while it was read");
    }

    @Test
    void aRunsQuestionIsBoundedByTheQuestionsLimit() {
        final FakeCommandRunner runner =
                new FakeCommandRunner().answering("{{.State.Pid}}", "0 a1b2c3");

        new Podman(runner).recognizing(name -> "a1b2c3").containers().markOf("porelo-p-real");

        assertThat(runner.only("{{.State.Pid}}").timeout())
                .isEqualTo(TaskContainers.QUESTION_LIMIT);
    }

    @Test
    void onlyTheListingForARepeatedLookGivesUpSoon() {
        final FakeCommandRunner repeated = new FakeCommandRunner().answering("ps", "");
        final FakeCommandRunner once = new FakeCommandRunner().answering("ps", "");

        new Podman(repeated).containers().poreloTasksSoon();
        new Podman(once).containers().poreloTasks();

        assertThat(repeated.only("ps").timeout()).isEqualTo(TaskContainers.QUESTION_LIMIT);
        assertThat(once.only("ps").timeout())
                .as("a start on a loaded machine waits as long as it did")
                .isNull();
        assertThat(repeated.only("ps").arguments()).isEqualTo(once.only("ps").arguments());
    }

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
    protected TaskContainers givenMadeFrom(
            final String container, final String image, final String imageId) {
        final FakeCommandRunner runner =
                new FakeCommandRunner()
                        .answering(
                                "{{.ImageName}}\t{{.Image}} " + container,
                                image + "\t" + imageId + "\n")
                        .failing("{{.ImageName}}", 125, "Error: no such container");
        return new Podman(runner).containers();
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
        last = runner;
        table.clear();
        table.put(4242L, FIRST);
        final StringBuilder tasks = new StringBuilder();
        final StringBuilder names = new StringBuilder();
        final StringBuilder states = new StringBuilder();
        recorded.clear();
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
            final String run = (row.running() ? "4242 " : "0 ") + row.id();
            runner.answering(PID + row.id(), run);
            if (!row.recorded()) {
                // Asked by its name, as a container with no record, a login one among them, is.
                runner.answering(PID + row.name(), run);
            }
            runner.answering("{{.State.Status}} " + row.id(), row.running() ? "running" : "exited");
            runner.answering("{{.Id}} " + row.id(), row.id());
        }
        runner.failing("{{.State.Status}}", 125, "Error: no such container");
        runner.failing("{{.Id}}", 125, "Error: no such container");
        runner.failing("rm --force", 125, "Error: no such container");
        runner.answering(" create ", "c0ffee");
        runner.answering("--format {{.Names}}", names.toString());
        return new Podman(runner)
                .recognizing(recorded::get)
                .startedBy(pid -> Optional.ofNullable(table.get(pid)))
                .containers();
    }
}
