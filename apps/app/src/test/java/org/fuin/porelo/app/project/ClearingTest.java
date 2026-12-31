package org.fuin.porelo.app.project;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.app.NoTasks;
import org.fuin.porelo.app.StoppingCommandRunner;
import org.fuin.porelo.app.TaskIdentityFixture;
import org.fuin.porelo.app.account.Offer;
import org.fuin.porelo.app.account.OrganizationProjects;
import org.fuin.porelo.app.base.EventLog;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.messaging.TransportTestRunner;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.HandIns;
import org.fuin.porelo.app.model.TaskBuilds;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.taskstate.TaskHistory;
import org.fuin.porelo.app.taskstate.TaskReservations;
import org.fuin.porelo.app.taskstate.TaskResult;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests for {@link Clearing}: everything of a project, or of the account, in one step, and an
 * answer that names each thing it removed, could not remove, or leaves for a person's credentials.
 */
class ClearingTest {

    private final FakeCommandRunner runner = new TransportTestRunner();

    private Path root;

    private PoreloContext context(final Path dir) {
        return context(dir, runner);
    }

    private PoreloContext context(final Path dir, final FakeCommandRunner runner) {
        root = dir;
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        return new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0)
                .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
    }

    /** A project with a mirror, a build directory and a registry entry. */
    private void project(final String name) throws IOException {
        Files.createDirectories(
                root.resolve("data/porelo/mirrors").resolve(name + ".git").resolve("objects"));
        Files.createDirectories(root.resolve("data/porelo/build").resolve(name));
        Files.createDirectories(root.resolve("data/porelo/projects"));
        final Path file = root.resolve(name + "-project.yml");
        Files.writeString(
                file,
                "project:\n  name: \""
                        + name
                        + "\"\n  security_class: \"guarded\"\n"
                        + "image:\n  from: \"ubuntu:24.04\"\n",
                StandardCharsets.UTF_8);
        Files.writeString(
                root.resolve("data/porelo/projects").resolve(name),
                file + "\n",
                StandardCharsets.UTF_8);
    }

    @Test
    void aClearWithoutForceNamesARunningTaskAndLeavesItsRecordsWhole(@TempDir final Path dir)
            throws Exception {
        final StoppingCommandRunner stopping = new StoppingCommandRunner();
        final PoreloContext context = context(dir, stopping).recognizingTasks();
        final String container = runningTask(context, stopping);

        final Clearing.Result result = new Clearing(context).project("uc", false, false);

        assertThat(result.refused()).isTrue();
        assertThat(result.items()).anyMatch(item -> item.why().contains("still up"));
        assertThat(
                        org.fuin.porelo.wire.Sidecar.recordedId(
                                context.paths().tasks().taskRecord(container)))
                .as("its identity record stays")
                .isNotNull();
        assertThat(context.paths().tasks().containerState(container)).exists();
        assertThat(TaskHistory.find(context.paths(), "uc", "shell")).isNotNull();
        assertThat(stopping.lines()).noneMatch(line -> line.startsWith("podman rm"));
    }

    /** A running task "shell" of project "uc", with every record a start writes. */
    private String runningTask(final PoreloContext context, final StoppingCommandRunner stopping)
            throws Exception {
        project("uc");
        final String container = "porelo-uc-shell";
        final String id = "a".repeat(64);
        try (var claim = new TaskReservations(context).reserve("uc", "shell", container, "first")) {
            TaskIdentityFixture.running(context.paths(), container, "uc", "shell", id);
            claim.created(id);
        }
        stopping.answering("ps --all --format {{.Names}}", container + "\n");
        stopping.answering(
                "ps", container + "\tUp 4 minutes\t\t\tuc\tguarded\tr\t\t" + id + "\tshell\n");
        stopping.answering("for-each-ref", "");
        return container;
    }

    /** A task "shell" of project "uc" whose claim is created and whose container is gone. */
    private String goneTask(final PoreloContext context) throws Exception {
        project("uc");
        runner.answering("for-each-ref", "");
        runner.failing("container inspect", 125, "Error: no such container\n");
        return gone(context, "uc", "porelo-uc-shell");
    }

    /**
     * A task "shell" whose container was removed outside Porelo, as {@code task list} and {@code
     * task remove} find one: its claim created with the id, its runtime folder, task record and
     * session left, and no folder recording the id any more. A claim whose folders still record the
     * id is not this: {@link TaskReservations#goneId} keeps such a name protected. The caller makes
     * podman answer that it knows no container of the id.
     */
    private static String gone(
            final PoreloContext context, final String project, final String container)
            throws Exception {
        final String id = "a".repeat(64);
        try (var claim =
                new TaskReservations(context).reserve(project, "shell", container, "first")) {
            TaskIdentityFixture.running(context.paths(), container, project, "shell", id);
            claim.created(id);
        }
        for (final Path folder :
                java.util.List.of(
                        context.paths().tasks().containerState(container),
                        context.paths().tasks().taskRecord(container))) {
            Files.delete(folder.resolve(org.fuin.porelo.wire.Sidecar.RECORDED_ID));
        }
        final Path session = context.paths().tasks().sessionRecord(container);
        Files.createDirectories(java.util.Objects.requireNonNull(session.getParent()));
        Files.writeString(session, "fixture-session\n", StandardCharsets.UTF_8);
        return container;
    }

    @Test
    void aForcedClearKeepsAClaimWhoseIdStillNamesAContainer(@TempDir final Path dir)
            throws Exception {
        // Its container was renamed: no container has its name, but its id still names one. The
        // clear called it gone and retired the claim while its container lived.
        final PoreloContext context = context(dir).recognizingTasks();
        project("uc");
        runner.answering("for-each-ref", "");
        runner.answering("container inspect", "running\n");
        final String container = gone(context, "uc", "porelo-uc-shell");
        assertThat(new TaskReservations(context).goneId(container))
                .as("the task list does not call it gone")
                .isNull();

        final Clearing.Result result = new Clearing(context).project("uc", false, true);

        assertThat(result.items())
                .as("refused: %s", result.items())
                .noneMatch(item -> item.kind().equals("CLAIM"))
                .anyMatch(item -> item.why().contains("task shell has an unfinished start"));
        assertThat(new TaskReservations(context).protectedNames()).contains(container);
        assertThat(context.paths().tasks().containerState(container)).exists();
        assertThat(dir.resolve("data/porelo/mirrors/uc.git")).exists();
    }

    @Test
    void aForcedClearRetiresAClaimWhoseContainerIsGoneAndSaysSo(@TempDir final Path dir)
            throws Exception {
        // Today the clear is refused with "has an unfinished start": the first assertion, that
        // the clear is not refused, fails, as does every one after it.
        final PoreloContext context = context(dir).recognizingTasks();
        final String container = goneTask(context);
        assertThat(new TaskReservations(context).goneId(container))
                .as("the fixture is what the task list calls gone")
                .isNotNull();

        final Clearing.Result result = new Clearing(context).project("uc", false, true);

        assertThat(result.refused()).as("%s", result.items()).isFalse();
        assertThat(result.items())
                .as("the retired claim is named by its task")
                .anyMatch(
                        item ->
                                item.kind().equals("CLAIM")
                                        && item.what()
                                                .equals(
                                                        "retired claim of task shell: its"
                                                                + " container is gone")
                                        && item.status() == Clearing.Status.REMOVED);
        assertThat(new TaskReservations(context).protectedNames())
                .as("no claim is left")
                .doesNotContain(container);
        assertThat(new TaskReservations(context).removed(container))
                .as("the claim is kept retired")
                .isTrue();
        // Retiring the claim alone left these with nothing pointing at them. Its secrets are in
        // the vault, which this fixture has none of; the removal that takes the folders takes
        // them.
        assertThat(context.paths().tasks().containerState(container))
                .as("its runtime folder goes with the claim")
                .doesNotExist();
        assertThat(context.paths().tasks().taskRecord(container))
                .as("its task record goes with the claim")
                .doesNotExist();
        assertThat(context.paths().tasks().sessionRecord(container))
                .as("its session goes with the claim")
                .doesNotExist();
        assertThat(dir.resolve("data/porelo/mirrors/uc.git")).as("cleared").doesNotExist();
    }

    @Test
    void aForcedDryRunPlansTheGoneClaimAndKeepsIt(@TempDir final Path dir) throws Exception {
        final PoreloContext context = context(dir).recognizingTasks();
        final String container = goneTask(context);

        final Clearing.Result preview = new Clearing(context).project("uc", true, true);

        assertThat(preview.items())
                .as("planned: %s", preview.items())
                .anyMatch(
                        item ->
                                item.kind().equals("CLAIM")
                                        && item.what().contains("task shell")
                                        && item.status() == Clearing.Status.WOULD_REMOVE);
        assertThat(new TaskReservations(context).protectedNames())
                .as("the claim stays")
                .contains(container);
        assertThat(context.paths().tasks().containerState(container)).exists();
    }

    @Test
    void aForcedClearThatFailsAfterPlanningTheGoneClaimRetiresNothing(@TempDir final Path dir)
            throws Exception {
        final StoppingCommandRunner stopping = new StoppingCommandRunner();
        final PoreloContext context = context(dir, stopping).recognizingTasks();
        project("uc");
        final String gone = gone(context, "uc", "porelo-uc-shell");
        final String unlisted = "porelo-uc-build";
        TaskIdentityFixture.unverifiable(context, unlisted, "uc", "build", SECOND_ID);
        stopping.answering("ps --all --format {{.Names}}", unlisted + "\n");
        stopping.answering(
                "ps",
                unlisted + "\tUp 4 minutes\t\t\tuc\tguarded\tr\t\t" + SECOND_ID + "\tbuild\n");
        stopping.answering("for-each-ref", "");
        stopping.refusesRemovalOf(SECOND_ID, "Error: container is busy");

        final Clearing.Result result = new Clearing(context).project("uc", false, true);

        assertThat(result.items())
                .as("failed: %s", result.items())
                .anyMatch(
                        item ->
                                item.status() == Clearing.Status.NOT_REMOVED
                                        && item.why().contains(unlisted + " was not removed"));
        final TaskReservations reservations = new TaskReservations(context);
        assertThat(reservations.protectedNames())
                .as("the gone claim is not retired")
                .contains(gone);
        assertThat(context.paths().tasks().containerState(gone)).exists();
        assertThat(dir.resolve("data/porelo/mirrors/uc.git")).exists();
    }

    @Test
    void aForcedClearLeavesAnotherProjectsGoneClaim(@TempDir final Path dir) throws Exception {
        final PoreloContext context = context(dir).recognizingTasks();
        goneTask(context);
        final String other = gone(context, "two", "porelo-two-shell");

        final Clearing.Result result = new Clearing(context).project("uc", false, true);

        assertThat(result.refused()).as("%s", result.items()).isFalse();
        assertThat(result.items())
                .as("only its own claim is named: %s", result.items())
                .filteredOn(item -> item.kind().equals("CLAIM"))
                .hasSize(1);
        final TaskReservations reservations = new TaskReservations(context);
        assertThat(reservations.protectedNames()).contains(other);
        assertThat(context.paths().tasks().containerState(other)).exists();
    }

    @Test
    void aClearWithoutForceIsStillRefusedByAClaimWhoseContainerIsGone(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir).recognizingTasks();
        final String container = goneTask(context);

        final Clearing.Result result = new Clearing(context).project("uc", false, false);

        assertThat(result.items())
                .as("the refusal names the task")
                .anyMatch(
                        item ->
                                item.status() == Clearing.Status.NOT_REMOVED
                                        && item.why().contains("task shell has an unfinished start")
                                        && item.why()
                                                .contains(
                                                        "its container is gone, so --force finishes"
                                                                + " it and retires its claim"));
        assertThat(new TaskReservations(context).protectedNames())
                .as("the claim stays")
                .contains(container);
        assertThat(dir.resolve("data/porelo/mirrors/uc.git")).exists();
    }

    @Test
    void aForcedClearStillRefusesAStartThatIsLiveOrReserved(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir).recognizingTasks();
        project("uc");
        final TaskReservations reservations = new TaskReservations(context);
        try (var reserved = reservations.reserve("uc", "first", "porelo-uc-first", "a")) {
            final Clearing.Result live = new Clearing(context).project("uc", false, true);
            assertThat(live.items())
                    .as("a claim a live start holds still blocks")
                    .anyMatch(item -> item.why().contains("task first has an unfinished start"));
        }
        // Closed, it is a reserved start with no container: unfinished, not a gone container.
        final Clearing.Result idle = new Clearing(context).project("uc", false, true);
        assertThat(idle.items())
                .as("a reserved start still blocks")
                .anyMatch(item -> item.why().contains("task first has an unfinished start"));
        assertThat(reservations.protectedNames()).contains("porelo-uc-first");
        assertThat(dir.resolve("data/porelo/mirrors/uc.git")).exists();
    }

    @Test
    void aForcedClearRefusedByALiveStartRetiresNoGoneClaim(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir).recognizingTasks();
        final String gone = goneTask(context);
        final TaskReservations reservations = new TaskReservations(context);
        try (var live = reservations.reserve("uc", "first", "porelo-uc-first", "a")) {
            final Clearing.Result result = new Clearing(context).project("uc", false, true);

            assertThat(result.items())
                    .as("refused by the live start")
                    .anyMatch(item -> item.why().contains("task first has an unfinished start"));
            assertThat(result.items())
                    .as("nothing is said retired")
                    .noneMatch(item -> item.kind().equals("CLAIM"));
        }
        assertThat(reservations.protectedNames())
                .as("the gone claim is still there")
                .contains(gone);
        assertThat(dir.resolve("data/porelo/mirrors/uc.git")).exists();
    }

    @Test
    void aForcedClearTakesARunningTasksRecordsTogether(@TempDir final Path dir) throws Exception {
        // On the test VM a forced clear left a running task's files without its identity record,
        // and every later gate of the project refused.
        final StoppingCommandRunner stopping = new StoppingCommandRunner();
        final PoreloContext context = context(dir, stopping).recognizingTasks();
        final String container = runningTask(context, stopping);

        final Clearing.Result result = new Clearing(context).project("uc", false, true);

        assertThat(result.items())
                .as("the running task went through the task removal")
                .anyMatch(
                        item ->
                                item.kind().equals("TASK")
                                        && item.what().equals(container)
                                        && item.status() == Clearing.Status.REMOVED);
        final boolean taken =
                Files.notExists(context.paths().tasks().containerState(container))
                        && Files.notExists(context.paths().tasks().taskRecord(container));
        final boolean whole =
                org.fuin.porelo.wire.Sidecar.recordedId(
                                context.paths().tasks().taskRecord(container))
                        != null;
        assertThat(taken || whole)
                .as("the task's records are all taken or all kept: " + result.items())
                .isTrue();
        assertThat(TaskHistory.find(context.paths(), "uc", "next"))
                .as("no name is left that a later task's gate cannot verify")
                .isNull();
        assertThat(TaskHistory.find(context.paths(), "uc", "shell"))
                .as("the cleared task's ownership is still known")
                .isNotNull();
    }

    private static final String UNLISTED_ID = "b".repeat(64);

    private static final String OTHER_ID = "c".repeat(64);

    /**
     * A running container "porelo-uc-shell" of project "uc" whose identity record is gone, so the
     * task inventory does not list it, beside an unrecorded running container of project "two".
     */
    private String unlistedTask(final PoreloContext context, final StoppingCommandRunner stopping)
            throws Exception {
        project("uc");
        final String container = "porelo-uc-shell";
        TaskIdentityFixture.unverifiable(context, container, "uc", "shell", UNLISTED_ID);
        stopping.answering("ps --all --format {{.Names}}", container + "\nporelo-two-shell\n");
        stopping.answering(
                "ps",
                container
                        + "\tUp 4 minutes\t\t\tuc\tguarded\tr\t\t"
                        + UNLISTED_ID
                        + "\tshell\n"
                        + "porelo-two-shell\tUp 4 minutes\t\t\ttwo\tguarded\tr\t\t"
                        + OTHER_ID
                        + "\tshell\n");
        stopping.answering("for-each-ref", "");
        return container;
    }

    @Test
    void aClearWithoutForceNamesAContainerTheTaskListDoesNotShowAndChangesNothing(
            @TempDir final Path dir) throws Exception {
        final StoppingCommandRunner stopping = new StoppingCommandRunner();
        final PoreloContext context = context(dir, stopping).recognizingTasks();
        final String container = unlistedTask(context, stopping);

        final Clearing.Result result = new Clearing(context).project("uc", false, false);

        assertThat(result.refused()).as("refused: %s", result.items()).isTrue();
        assertThat(result.items())
                .as("the refusal names the container")
                .anyMatch(item -> item.why().contains(container));
        assertThat(stopping.lines())
                .noneMatch(line -> line.startsWith("podman rm") || line.startsWith("podman stop"));
        assertThat(new TaskReservations(context).protectedNames())
                .as("its reservation stays")
                .contains(container);
        assertThat(context.paths().tasks().taskRecord(container)).exists();
        assertThat(dir.resolve("data/porelo/mirrors/uc.git")).exists();
    }

    @Test
    void aForcedClearTakesAContainerTheTaskListDoesNotShowWithItsRecords(@TempDir final Path dir)
            throws Exception {
        // A running task whose identity record was gone was not in the task list: a forced clear
        // removed the project around it and left its container, its reservation and its record.
        final StoppingCommandRunner stopping = new StoppingCommandRunner();
        final PoreloContext context = context(dir, stopping).recognizingTasks();
        final String container = unlistedTask(context, stopping);

        final Clearing.Result result = new Clearing(context).project("uc", false, true);

        assertThat(result.items())
                .as("nothing was left: %s", result.items())
                .noneMatch(item -> item.status() == Clearing.Status.NOT_REMOVED);
        assertThat(result.items())
                .anyMatch(
                        item ->
                                item.kind().equals("TASK")
                                        && item.what().equals(container)
                                        && item.status() == Clearing.Status.REMOVED);
        assertThat(stopping.lines())
                .as("its container went by its id")
                .anyMatch(line -> line.startsWith("podman rm") && line.contains(UNLISTED_ID));
        assertThat(stopping.lines())
                .as("another project's container is never touched")
                .noneMatch(
                        line ->
                                (line.startsWith("podman rm") || line.startsWith("podman stop"))
                                        && (line.contains(OTHER_ID)
                                                || line.contains("porelo-two-shell")));
        assertThat(context.paths().tasks().containerState(container)).doesNotExist();
        assertThat(context.paths().tasks().taskRecord(container)).doesNotExist();
        final TaskReservations reservations = new TaskReservations(context);
        assertThat(reservations.protectedNames())
                .as("no reservation of the name is left")
                .doesNotContain(container);
        assertThat(reservations.removed(container)).as("its claim is kept retired").isTrue();
        try (var again = reservations.reserve("uc", "shell", container, "second")) {
            assertThat(again.attempt()).as("a new start of the task takes the name").isNotBlank();
        }
    }

    /** Writes a hand-in record, a build record and a handed-back file's box for a task name. */
    private static void taskRecords(final PoreloContext context, final String container)
            throws IOException {
        final Path state = context.paths().xdg().state();
        Files.createDirectories(state.resolve("hand-ins"));
        Files.writeString(
                state.resolve("hand-ins").resolve(container + ".jsonl"),
                "{\"event\":\"given\",\"name\":\"notes.txt\",\"bytes\":1,\"sha256\":\"00\","
                        + "\"at\":\"2026-01-01T00:00:00Z\",\"by\":\"tester\",\"run\":\"r1\"}\n",
                StandardCharsets.UTF_8);
        Files.createDirectories(state.resolve("builds"));
        Files.writeString(
                state.resolve("builds").resolve(container + ".jsonl"),
                "{\"commit\":\"abc\",\"verdict\":\"success\",\"jobs\":[],"
                        + "\"since\":\"2026-01-01T00:00:00Z\",\"detail\":\"\",\"run\":\"r1\"}\n",
                StandardCharsets.UTF_8);
        new TaskResult(context.paths()).prepare(container, "out.txt");
    }

    /** A removed task of the name: its claim retired, naming its project and task. */
    private static void retired(
            final PoreloContext context, final String project, final String container)
            throws IOException {
        final TaskReservations reservations = new TaskReservations(context);
        try (var claim = reservations.reserve(project, "shell", container, "first")) {
            assertThat(claim.attempt()).isEqualTo("first");
        }
        reservations.retire(container);
    }

    @Test
    void aClearTakesTheHandInsBuildsAndResultOfItsRetiredTaskNamesAndNoOtherProjects(
            @TempDir final Path dir) throws Exception {
        // A later task of a cleared project's name showed the cleared one's hand-ins, builds and
        // handed-back file.
        final StoppingCommandRunner stopping = new StoppingCommandRunner();
        final PoreloContext context = context(dir, stopping).recognizingTasks();
        project("uc");
        stopping.answering("for-each-ref", "");
        final String container = "porelo-uc-shell";
        final String other = "porelo-two-shell";
        retired(context, "uc", container);
        retired(context, "two", other);
        taskRecords(context, container);
        taskRecords(context, other);
        assertThat(HandIns.of(context).record(container)).as("the record reads").isNotEmpty();
        assertThat(new TaskBuilds(context.paths().tasks()).record(container)).isNotEmpty();
        assertThat(new TaskResult(context.paths()).answer(container)).isNotNull();

        final Clearing.Result preview = new Clearing(context).project("uc", true, false);
        assertThat(preview.items())
                .as("the preview names the name whose records go: %s", preview.items())
                .anyMatch(
                        item ->
                                item.kind().equals("TASK_RECORDS")
                                        && item.what().equals(container)
                                        && item.status() == Clearing.Status.WOULD_REMOVE)
                .noneMatch(item -> item.what().equals(other));

        final Clearing.Result result = new Clearing(context).project("uc", false, false);

        assertThat(result.refused()).as("refused: %s", result.items()).isFalse();
        assertThat(HandIns.of(context).record(container)).isEmpty();
        assertThat(new TaskBuilds(context.paths().tasks()).record(container)).isEmpty();
        assertThat(new TaskResult(context.paths()).answer(container)).isNull();
        assertThat(HandIns.of(context).record(other))
                .as("another project's names keep theirs")
                .isNotEmpty();
        assertThat(new TaskBuilds(context.paths().tasks()).record(other)).isNotEmpty();
        assertThat(new TaskResult(context.paths()).answer(other)).isNotNull();
        final TaskReservations reservations = new TaskReservations(context);
        assertThat(reservations.removed(container)).as("the retired claim stays").isTrue();
        try (var again = reservations.reserve("uc", "shell", container, "second")) {
            assertThat(again.attempt()).as("a new start of the task takes the name").isNotBlank();
        }
    }

    @Test
    void aClearTakesTheRecordOfFilesTakenOutThoughATaskNameHasNoOther(@TempDir final Path dir)
            throws Exception {
        final StoppingCommandRunner stopping = new StoppingCommandRunner();
        final PoreloContext context = context(dir, stopping).recognizingTasks();
        project("uc");
        stopping.answering("for-each-ref", "");
        retired(context, "uc", "porelo-uc-shell");
        retired(context, "two", "porelo-two-shell");
        for (final String name : List.of("porelo-uc-shell", "porelo-two-shell")) {
            final Path record = context.paths().tasks().takenFiles(name);
            Files.createDirectories(record.getParent());
            Files.writeString(record, "{}\n");
        }

        new Clearing(context).project("uc", false, false);

        assertThat(context.paths().tasks().takenFiles("porelo-uc-shell")).doesNotExist();
        assertThat(context.paths().tasks().takenFiles("porelo-two-shell"))
                .as("another project's names keep theirs")
                .exists();
    }

    /** An id no container has, which a stale record names. */
    private static final String STALE_ID = "d".repeat(64);

    /** A second unlisted container's id. */
    private static final String SECOND_ID = "e".repeat(64);

    /** Whether a command stops or removes a container. */
    private static boolean stopsOrRemoves(final String line) {
        return line.startsWith("podman rm") || line.startsWith("podman stop");
    }

    @Test
    void aForcedClearTakesTheRecordsOfAContainerItsRecordedIdNoLongerNames(@TempDir final Path dir)
            throws Exception {
        // Its records named another id: once its container was removed, the task removal verified
        // that identity again and refused, and the clear failed with the container already gone and
        // its runtime folder, task record and claim left, so the next clear was refused too.
        final StoppingCommandRunner stopping = new StoppingCommandRunner();
        final PoreloContext context = context(dir, stopping).recognizingTasks();
        project("uc");
        final String container = "porelo-uc-shell";
        try (var claim = new TaskReservations(context).reserve("uc", "shell", container, "first")) {
            TaskIdentityFixture.running(context.paths(), container, "uc", "shell", UNLISTED_ID);
            claim.created(UNLISTED_ID);
        }
        for (final Path folder :
                java.util.List.of(
                        context.paths().tasks().containerState(container),
                        context.paths().tasks().taskRecord(container))) {
            org.fuin.porelo.wire.Sidecar.recordId(folder, STALE_ID);
        }
        stopping.answering("ps --all --format {{.Names}}", container + "\n");
        stopping.answering(
                "ps",
                container + "\tUp 4 minutes\t\t\tuc\tguarded\tr\t\t" + UNLISTED_ID + "\tshell\n");
        stopping.answering("for-each-ref", "");
        assertThat(new TaskInventory(TaskInventory.Parts.of(context)).tasks())
                .as("the task list does not show it")
                .isEmpty();

        final Clearing.Result result = new Clearing(context).project("uc", false, true);

        assertThat(result.items())
                .as("nothing was left: %s", result.items())
                .noneMatch(item -> item.status() == Clearing.Status.NOT_REMOVED);
        assertThat(stopping.lines())
                .as("its container went by the id the runtime lists")
                .anyMatch(line -> line.startsWith("podman rm") && line.contains(UNLISTED_ID));
        assertThat(context.paths().tasks().containerState(container)).doesNotExist();
        assertThat(context.paths().tasks().taskRecord(container)).doesNotExist();
        final TaskReservations reservations = new TaskReservations(context);
        assertThat(reservations.protectedNames()).doesNotContain(container);
        assertThat(reservations.removed(container)).as("its claim is kept retired").isTrue();
        assertThat(dir.resolve("data/porelo/mirrors/uc.git")).as("cleared").doesNotExist();
    }

    @Test
    void aRefusedRemovalOfASecondUnlistedContainerTakesTheFirstOnesRecordsAndSaysSo(
            @TempDir final Path dir) throws Exception {
        // The first container went and its records stayed, and the answer said nothing else had
        // been removed.
        final StoppingCommandRunner stopping = new StoppingCommandRunner();
        final PoreloContext context = context(dir, stopping).recognizingTasks();
        project("uc");
        final String first = "porelo-uc-shell";
        final String second = "porelo-uc-build";
        TaskIdentityFixture.unverifiable(context, first, "uc", "shell", UNLISTED_ID);
        TaskIdentityFixture.unverifiable(context, second, "uc", "build", SECOND_ID);
        stopping.answering("ps --all --format {{.Names}}", first + "\n" + second + "\n");
        stopping.answering(
                "ps",
                first
                        + "\tUp 4 minutes\t\t\tuc\tguarded\tr\t\t"
                        + UNLISTED_ID
                        + "\tshell\n"
                        + second
                        + "\tUp 4 minutes\t\t\tuc\tguarded\tr\t\t"
                        + SECOND_ID
                        + "\tbuild\n");
        stopping.answering("for-each-ref", "");
        stopping.refusesRemovalOf(SECOND_ID, "Error: container is busy");

        final Clearing.Result result = new Clearing(context).project("uc", false, true);

        assertThat(result.items())
                .as("the refusal names both: %s", result.items())
                .anyMatch(
                        item ->
                                item.status() == Clearing.Status.NOT_REMOVED
                                        && item.why().contains(second + " was not removed")
                                        && item.why()
                                                .contains(
                                                        first
                                                                + " was removed with its runtime"
                                                                + " folder"));
        assertThat(context.paths().tasks().taskRecord(first))
                .as("the removed container's records went with it")
                .doesNotExist();
        final TaskReservations reservations = new TaskReservations(context);
        assertThat(reservations.protectedNames()).doesNotContain(first).contains(second);
        assertThat(context.paths().tasks().taskRecord(second)).exists();
        assertThat(dir.resolve("data/porelo/mirrors/uc.git")).as("nothing else went").exists();
    }

    @Test
    void anUnlistedContainerWhoseClaimNamesAnotherProjectIsARefusalAndNeverPlanned(
            @TempDir final Path dir) throws Exception {
        // The preview listed it under what goes, and only the clear itself refused it.
        final StoppingCommandRunner stopping = new StoppingCommandRunner();
        final PoreloContext context = context(dir, stopping).recognizingTasks();
        project("uc");
        final String container = "porelo-uc-shell";
        TaskIdentityFixture.unverifiable(context, container, "two", "shell", UNLISTED_ID);
        stopping.answering("ps --all --format {{.Names}}", container + "\n");
        stopping.answering(
                "ps",
                container + "\tUp 4 minutes\t\t\tuc\tguarded\tr\t\t" + UNLISTED_ID + "\tshell\n");
        stopping.answering("for-each-ref", "");

        final Clearing.Result preview = new Clearing(context).project("uc", true, true);
        final Clearing.Result result = new Clearing(context).project("uc", false, true);

        for (final Clearing.Result each : java.util.List.of(preview, result)) {
            assertThat(each.items())
                    .as("never planned: %s", each.items())
                    .noneMatch(item -> item.what().equals(container))
                    .anyMatch(
                            item ->
                                    item.status() == Clearing.Status.NOT_REMOVED
                                            && item.why().contains("claim names project two"));
        }
        assertThat(stopping.lines()).noneMatch(ClearingTest::stopsOrRemoves);
        assertThat(new TaskReservations(context).protectedNames()).contains(container);
        assertThat(dir.resolve("data/porelo/mirrors/uc.git")).exists();
    }

    @Test
    void aContainerThatOnlyCarriesTheLabelGoesAndTheRecordsUnderItsNameStay(@TempDir final Path dir)
            throws Exception {
        // Its name was taken for the project's: the records of another project's task of that
        // name went with it.
        final StoppingCommandRunner stopping = new StoppingCommandRunner();
        final PoreloContext context = context(dir, stopping).recognizingTasks();
        project("uc");
        final String other = "porelo-two-shell";
        taskRecords(context, other);
        stopping.answering("ps --all --format {{.Names}}", other + "\n");
        stopping.answering(
                "ps", other + "\tUp 4 minutes\t\t\tuc\tguarded\tr\t\t" + OTHER_ID + "\tshell\n");
        stopping.answering("for-each-ref", "");

        final Clearing.Result result = new Clearing(context).project("uc", false, true);

        assertThat(result.items())
                .as("nothing was left: %s", result.items())
                .noneMatch(item -> item.status() == Clearing.Status.NOT_REMOVED);
        assertThat(stopping.lines())
                .as("the container of the project's label went")
                .anyMatch(line -> line.startsWith("podman rm") && line.contains(OTHER_ID));
        assertThat(HandIns.of(context).record(other))
                .as("nothing ties the name to the project: its records stay")
                .isNotEmpty();
        assertThat(new TaskBuilds(context.paths().tasks()).record(other)).isNotEmpty();
        assertThat(new TaskResult(context.paths()).answer(other)).isNotNull();
    }

    @Test
    void aProjectWhoseNameBeginsAnothersLeavesTheOthersWhole(@TempDir final Path dir)
            throws Exception {
        final StoppingCommandRunner stopping = new StoppingCommandRunner();
        final PoreloContext context = context(dir, stopping).recognizingTasks();
        project("u");
        project("uc");
        project("uc-x");
        retired(context, "u", "porelo-u-shell");
        retired(context, "uc", "porelo-uc-shell");
        retired(context, "uc-x", "porelo-uc-x-shell");
        for (final String name :
                java.util.List.of("porelo-u-shell", "porelo-uc-shell", "porelo-uc-x-shell")) {
            taskRecords(context, name);
        }
        stopping.answering("ps --all --format {{.Names}}", "porelo-uc-build\nporelo-uc-x-build\n");
        stopping.answering(
                "ps",
                "porelo-uc-build\tUp 4 minutes\t\t\tuc\tguarded\tr\t\t"
                        + UNLISTED_ID
                        + "\tbuild\n"
                        + "porelo-uc-x-build\tUp 4 minutes\t\t\tuc-x\tguarded\tr\t\t"
                        + OTHER_ID
                        + "\tbuild\n");
        stopping.answering("for-each-ref", "");

        final Clearing.Result result = new Clearing(context).project("u", false, true);

        assertThat(result.items())
                .as("cleared: %s", result.items())
                .noneMatch(item -> item.status() == Clearing.Status.NOT_REMOVED);
        assertThat(dir.resolve("data/porelo/mirrors/u.git")).doesNotExist();
        assertThat(HandIns.of(context).record("porelo-u-shell")).isEmpty();
        assertThat(stopping.lines())
                .as("no container or image of the other projects is touched")
                .noneMatch(
                        line ->
                                stopsOrRemoves(line)
                                        && (line.contains("porelo-uc")
                                                || line.contains("porelo/uc")));
        for (final String project : java.util.List.of("uc", "uc-x")) {
            assertThat(dir.resolve("data/porelo/mirrors/" + project + ".git")).exists();
            assertThat(dir.resolve("data/porelo/build/" + project)).exists();
            final String name = "porelo-" + project + "-shell";
            assertThat(HandIns.of(context).record(name)).as(name).isNotEmpty();
            assertThat(new TaskBuilds(context.paths().tasks()).record(name)).isNotEmpty();
            assertThat(new TaskResult(context.paths()).answer(name)).isNotNull();
        }
    }

    @Test
    void aForcedClearForgetsTheRecordsUnderItsListedAndUnlistedTasksNames(@TempDir final Path dir)
            throws Exception {
        final StoppingCommandRunner stopping = new StoppingCommandRunner();
        final PoreloContext context = context(dir, stopping).recognizingTasks();
        project("uc");
        final String listed = "porelo-uc-shell";
        final String unlisted = "porelo-uc-build";
        final String id = "a".repeat(64);
        try (var claim = new TaskReservations(context).reserve("uc", "shell", listed, "first")) {
            TaskIdentityFixture.running(context.paths(), listed, "uc", "shell", id);
            claim.created(id);
        }
        TaskIdentityFixture.unverifiable(context, unlisted, "uc", "build", UNLISTED_ID);
        taskRecords(context, listed);
        taskRecords(context, unlisted);
        stopping.answering("ps --all --format {{.Names}}", listed + "\n" + unlisted + "\n");
        stopping.answering(
                "ps",
                listed
                        + "\tUp 4 minutes\t\t\tuc\tguarded\tr\t\t"
                        + id
                        + "\tshell\n"
                        + unlisted
                        + "\tUp 4 minutes\t\t\tuc\tguarded\tr\t\t"
                        + UNLISTED_ID
                        + "\tbuild\n");
        stopping.answering("for-each-ref", "");

        final Clearing.Result result = new Clearing(context).project("uc", false, true);

        assertThat(result.items())
                .as("nothing was left: %s", result.items())
                .noneMatch(item -> item.status() == Clearing.Status.NOT_REMOVED);
        for (final String name : java.util.List.of(listed, unlisted)) {
            assertThat(HandIns.of(context).record(name)).as(name).isEmpty();
            assertThat(new TaskBuilds(context.paths().tasks()).record(name)).as(name).isEmpty();
            assertThat(new TaskResult(context.paths()).answer(name)).as(name).isNull();
        }
    }

    @Test
    void aDryRunNamesAContainerTheTaskListDoesNotShowUnderWhatGoes(@TempDir final Path dir)
            throws Exception {
        final StoppingCommandRunner stopping = new StoppingCommandRunner();
        final PoreloContext context = context(dir, stopping).recognizingTasks();
        final String container = unlistedTask(context, stopping);

        final Clearing.Result preview = new Clearing(context).project("uc", true, false);

        assertThat(preview.items())
                .as("listed under what goes: %s", preview.items())
                .anyMatch(
                        item ->
                                item.kind().equals("TASK")
                                        && item.what().equals(container)
                                        && item.status() == Clearing.Status.WOULD_REMOVE);
        assertThat(stopping.lines()).noneMatch(ClearingTest::stopsOrRemoves);
        assertThat(new TaskReservations(context).protectedNames()).contains(container);
    }

    @Test
    void aLockedVaultLeavesTheDeployKeysForAPersonAndTheClearGoesOn(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        project("uc");
        Files.createDirectories(context.vault().path().getParent());
        context.vault().write(java.util.Map.of(), "test-passphrase".toCharArray());
        assertThat(context.opener()).as("the vault is locked").isEmpty();

        final Clearing.Result result = new Clearing(context).project("uc", false, false);

        assertThat(result.items())
                .as("a locked vault fails nothing")
                .noneMatch(item -> item.status() == Clearing.Status.NOT_REMOVED);
        assertThat(result.items())
                .anyMatch(
                        item ->
                                item.kind().equals("deploy key")
                                        && item.status() == Clearing.Status.FOR_A_PERSON
                                        && item.why().contains("vault is locked")
                                        && item.why().contains("not read")
                                        && !item.why().contains("clear again")
                                        && item.why().contains("'porelo vault clear'"));
        assertThat(dir.resolve("data/porelo/mirrors/uc.git")).doesNotExist();
        assertThat(new Clearing(context).project("uc", false, false).items())
                .as("a second clear does not know the project, so it cannot forget its keys")
                .isEmpty();
        final java.io.StringWriter out = new java.io.StringWriter();
        assertThat(ClearCommand.render(result, false, false, new java.io.PrintWriter(out)))
                .as("the exit code")
                .isZero();
    }

    @Test
    void aLockedVaultDoesNotStopTheAccountCleanUp(@TempDir final Path dir) throws Exception {
        final PoreloContext context = context(dir);
        project("uc");
        Files.createDirectories(context.vault().path().getParent());
        context.vault().write(java.util.Map.of(), "test-passphrase".toCharArray());

        final Clearing.Result result = new Clearing(context).account(false, false);

        assertThat(result.refused()).isFalse();
        assertThat(result.items()).noneMatch(item -> item.status() == Clearing.Status.NOT_REMOVED);
        assertThat(result.items()).anyMatch(item -> item.kind().equals("deploy key"));
        assertThat(dir.resolve("data/porelo/mirrors/uc.git")).doesNotExist();
    }

    @Test
    void aDryRunNamesWhatWouldGoAndChangesNothing(@TempDir final Path dir) throws IOException {
        final PoreloContext context = context(dir);
        project("uc");

        final Clearing.Result result = new Clearing(context).project("uc", true, false);

        assertThat(result.items())
                .isNotEmpty()
                .allMatch(
                        item ->
                                item.status() == Clearing.Status.WOULD_REMOVE
                                        || item.status() == Clearing.Status.FOR_A_PERSON);
        assertThat(result.items()).anyMatch(item -> item.what().contains("mirrors"));
        assertThat(dir.resolve("data/porelo/mirrors/uc.git")).exists();
    }

    @Test
    void aProjectIsClearedAndASecondClearFindsNothing(@TempDir final Path dir) throws IOException {
        final PoreloContext context = context(dir);
        project("uc");

        final Clearing.Result result = new Clearing(context).project("uc", false, false);

        assertThat(result.refused()).isFalse();
        assertThat(result.items())
                .anyMatch(
                        item ->
                                item.status() == Clearing.Status.REMOVED
                                        && item.what().contains("mirrors"));
        assertThat(dir.resolve("data/porelo/mirrors/uc.git")).doesNotExist();
        assertThat(dir.resolve("data/porelo/projects/uc")).doesNotExist();
        // The person's own file is not Porelo's to remove.
        assertThat(dir.resolve("uc-project.yml")).exists();

        assertThat(new Clearing(context).project("uc", false, false).items())
                .as("nothing left to clear")
                .isEmpty();
    }

    @Test
    void aProjectWithNoHomeserverHasNoConversationToClear(@TempDir final Path dir)
            throws IOException {
        // Its tasks started with no conversation: none was made, so none is "not removed".
        final PoreloContext context = context(dir);
        project("uc");
        Files.writeString(
                dir.resolve("uc-project.yml"),
                "mail:\n  transports:\n    chat: {}\n",
                StandardCharsets.UTF_8,
                java.nio.file.StandardOpenOption.APPEND);
        OrganizationProjects.of(context)
                .write(
                        new OrganizationProjects.Placed(
                                "uc",
                                "c0",
                                "https://forge.example/uc.git",
                                null,
                                java.util.List.of(),
                                null));

        // A placed project is read from the organization's clone.
        final Path clone = context.paths().projects().organizationClone("uc");
        Files.createDirectories(clone);
        Files.copy(dir.resolve("uc-project.yml"), clone.resolve("project.yml"));
        assertThat(GateSupport.byName(context, "uc").mail().conversations())
                .as("the project reads, and has a conversation to look at")
                .containsExactly("chat");

        final Clearing.Result result = new Clearing(context).project("uc", false, false);

        assertThat(result.items())
                .as("no conversation is named, as none was made: %s", result.items())
                .noneMatch(item -> item.what().contains("conversation"));
        assertThat(result.refused()).isFalse();
    }

    @Test
    void aProjectWhoseFileStillDeclaresTransportSettingsIsClearedAllTheSame(@TempDir final Path dir)
            throws IOException {
        // A start refuses such a file; taking down what an older start made must not.
        final PoreloContext context = context(dir);
        project("uc");
        Files.writeString(
                dir.resolve("uc-project.yml"),
                "mail:\n  transports:\n    chat: {homeserver: \"https://chat.example\"}\n",
                StandardCharsets.UTF_8,
                java.nio.file.StandardOpenOption.APPEND);
        OrganizationProjects.of(context)
                .write(
                        new OrganizationProjects.Placed(
                                "uc",
                                "c0",
                                "https://forge.example/uc.git",
                                null,
                                java.util.List.of(),
                                null));
        final Path clone = context.paths().projects().organizationClone("uc");
        Files.createDirectories(clone);
        Files.copy(dir.resolve("uc-project.yml"), clone.resolve("project.yml"));

        final Clearing.Result result = new Clearing(context).project("uc", false, false);

        assertThat(result.items())
                .as("the declared settings keep nothing from being cleared: %s", result.items())
                .noneMatch(item -> item.status() == Clearing.Status.NOT_REMOVED);
        assertThat(result.refused()).isFalse();
    }

    /**
     * A project whose conversation on the transport {@code room} this machine kept, with its
     * setup's record naming {@code room}, and with the given conversations recorded as closed.
     */
    private PoreloContext conversing(final Path dir, final String room, final String... closed)
            throws IOException {
        final PoreloContext context = context(dir);
        project("uc");
        Files.writeString(
                dir.resolve("uc-project.yml"),
                "mail:\n  transports:\n    room: {}\n",
                StandardCharsets.UTF_8,
                java.nio.file.StandardOpenOption.APPEND);
        final Path kept = context.paths().xdg().state().resolve("transport/room");
        Files.createDirectories(kept.resolve("chats/uc"));
        Files.writeString(
                kept.resolve("chats/uc/plan-1.json"),
                org.fuin.porelo.contracts.base.Json.write(java.util.Map.of("room", room)));
        if (closed.length > 0) {
            Files.createDirectories(kept.resolve("retired"));
            Files.writeString(
                    kept.resolve("retired/uc.json"),
                    org.fuin.porelo.contracts.base.Json.write(java.util.List.of(closed)));
        }
        return context;
    }

    /** What a person reads of a clear of the project {@code uc}. */
    private static String cleared(final PoreloContext context) {
        final java.io.StringWriter out = new java.io.StringWriter();
        ClearCommand.render(
                new Clearing(context).project("uc", false, false),
                false,
                false,
                new java.io.PrintWriter(out));
        return out.toString();
    }

    @Test
    void aClearNamesEachClosedRoomThatStaysOnTheTransport(@TempDir final Path dir)
            throws IOException {
        // Harm: a person clears the project and takes its closed room for gone with it, though
        // everybody who was in it still reads it.
        final PoreloContext context = conversing(dir, "#plan-1:chat.example", "plan-1", "plan-0");

        final String said = cleared(context);

        assertThat(said)
                .as("the room by its address, the one no record names by its conversation")
                .contains(
                        "stays       room  #plan-1:chat.example on the room transport - closed;"
                                + " it stays readable on the homeserver\n",
                        "stays       room  of conversation plan-0 on the room transport - closed;"
                                + " it stays readable on the homeserver\n");
        assertThat(said).as("the clear itself went on").doesNotContain("not removed");
        assertThat(dir.resolve("data/porelo/projects/uc")).doesNotExist();
    }

    @Test
    void aClearOfAProjectWithNoClosedConversationNamesNoRoom(@TempDir final Path dir)
            throws IOException {
        // Harm: a line about a kept room where none was closed sends a person looking for it.
        final PoreloContext context = conversing(dir, "#plan-1:chat.example");

        final String said = cleared(context);

        assertThat(said).as("it cleared the conversation").contains("conversation");
        assertThat(said).doesNotContain("stays       room", "homeserver");
    }

    @Test
    void aClosedRoomIsNamedWithWhatItsRecordSaysMadeHarmlessForTheTerminal(@TempDir final Path dir)
            throws IOException {
        // Harm: a room name written by the transport moves the cursor or hides the lines around it.
        final PoreloContext context = conversing(dir, "#plan\u001b[2K-1\u202e:x", "plan-1");

        final String said = cleared(context);

        assertThat(said)
                .contains("stays       room  #plan\\x1b[2K-1\\u202e:x on the room transport")
                .doesNotContain("\u001b", "\u202e");
    }

    /** What a person reads of a clear of the account. */
    private static String clearedAll(final PoreloContext context) {
        final java.io.StringWriter out = new java.io.StringWriter();
        ClearCommand.render(
                new Clearing(context).account(false, false),
                false,
                false,
                new java.io.PrintWriter(out));
        return out.toString();
    }

    @Test
    void aSecondClearOfTheAccountStillNamesTheKeptRoom(@TempDir final Path dir) throws IOException {
        // Harm: a person who clears again is told nothing stays, though the room does.
        final PoreloContext context = conversing(dir, "#plan-1:chat.example", "plan-1");
        clearedAll(context);

        final String again = clearedAll(context);

        assertThat(again)
                .as("nothing else is cleared, and the room is still named")
                .isEqualTo(
                        "nothing to clear\n"
                                + "stays       room  of conversation plan-1 on the room transport"
                                + " - closed; it stays readable on the homeserver\n");
    }

    @Test
    void anUnreadableRecordOfOneProjectsClosedNamesIsSaidAndAnothersRoomIsStillNamed(
            @TempDir final Path dir) throws IOException {
        // Harm: one bad record hides every other project's kept room, or a link leads the read
        // out of the records to a file nobody vouched for.
        final PoreloContext context = conversing(dir, "#plan-1:chat.example", "plan-1");
        final Path retired = context.paths().xdg().state().resolve("transport/room/retired");
        final Path elsewhere = dir.resolve("elsewhere.json");
        Files.writeString(elsewhere, "[\"plan-9\"]");
        Files.createSymbolicLink(retired.resolve("vx.json"), elsewhere);
        Files.writeString(retired.resolve("wx.json"), "[\"Not A Name\"]");

        final String said = clearedAll(context);

        assertThat(said)
                .as("the readable project's room: %s", said)
                .contains("stays       room  #plan-1:chat.example on the room transport");
        assertThat(said)
                .as("the linked record, refused unread")
                .contains("stays       room  the closed ones of vx on the room transport")
                .contains("is not a list of names")
                .doesNotContain("plan-9");
        assertThat(said)
                .as("the name that is no conversation's")
                .contains(
                        "stays       room  the closed ones of wx on the room transport, which"
                                + " could not be read: ")
                .doesNotContain("Not A Name");
    }

    @Test
    void theAccountIsEveryProjectOnIt(@TempDir final Path dir) throws IOException {
        final PoreloContext context = context(dir);
        project("one");
        project("two");

        final Clearing.Result result = new Clearing(context).account(false, false);

        assertThat(result.refused()).isFalse();
        assertThat(dir.resolve("data/porelo/mirrors/one.git")).doesNotExist();
        assertThat(dir.resolve("data/porelo/mirrors/two.git")).doesNotExist();
        assertThat(new Clearing(context).account(false, false).items()).isEmpty();
    }

    @Test
    void clearingTheAccountLeavesItsEventLogWithItsChainIntact(@TempDir final Path dir)
            throws IOException {

        // The account's history, not a project's: what was approved and allowed here is asked
        // about after a clearing, not before.
        final PoreloContext context = context(dir);
        project("one");
        final java.util.List<EventLog.Anchored> anchored = new java.util.ArrayList<>();
        final EventLog.Anchor journal =
                new EventLog.Anchor() {
                    @Override
                    public String begin(
                            final String hash, final String previous, final String kind) {
                        anchored.add(
                                new EventLog.Anchored(hash, java.time.Instant.now(), previous));
                        return null;
                    }

                    @Override
                    public String send(final String hash, final String kind) {
                        anchored.add(new EventLog.Anchored(hash, java.time.Instant.now()));
                        return null;
                    }

                    @Override
                    public java.util.List<EventLog.Anchored> anchored() {
                        return java.util.List.copyOf(anchored);
                    }
                };
        final EventLog log = new EventLog(context.paths().eventLog(), journal);
        log.append(EventLog.APPROVED, "one", "porelo-one-fix", "onto main");

        new Clearing(context).account(false, false);

        assertThat(context.paths().eventLog()).exists();
        assertThat(log.verify().holds()).isTrue();
    }

    @Test
    void clearingTheAccountLeavesNothingOfWhatPoreloKeptForAnyConversation(@TempDir final Path dir)
            throws IOException {

        // A project cleared before, or by hand, left its conversation's files behind, and 'porelo
        // clear' said there was nothing to clear.
        final PoreloContext context = context(dir);
        final Path transport =
                Files.createDirectories(
                        context.paths().xdg().state().resolve("transport/room/members"));
        Files.writeString(transport.resolveSibling("gone.json"), "{}");
        Files.writeString(transport.resolve("gone.json"), "{}");

        final Clearing.Result listed = new Clearing(context).account(true, false);
        assertThat(listed.items())
                .anyMatch(
                        item ->
                                item.status() == Clearing.Status.WOULD_REMOVE
                                        && item.what().contains("room"));
        assertThat(transport).exists();

        new Clearing(context).account(false, false);

        assertThat(context.paths().xdg().state().resolve("transport/room")).doesNotExist();
        assertThat(new Clearing(context).account(false, false).items()).isEmpty();
    }

    private static final String STOPPED_ID = "d".repeat(64);

    private static final String RUNNING_ID = "e".repeat(64);

    /**
     * Two tasks of the built-in project as a restart leaves them: one stopped with nothing recorded
     * of what it holds, and one running.
     */
    private PoreloContext builtInTasks(final Path dir, final StoppingCommandRunner stopping)
            throws Exception {
        final PoreloContext context = context(dir, stopping).recognizingTasks();
        project("uc");
        for (final String[] task : new String[][] {{"one", STOPPED_ID}, {"two", RUNNING_ID}}) {
            final String container = "porelo-default_held-" + task[0];
            final String name = "held-" + task[0];
            try (var claim =
                    new TaskReservations(context).reserve("default", name, container, "first")) {
                TaskIdentityFixture.running(context.paths(), container, "default", name, task[1]);
                claim.created(task[1]);
            }
        }
        stopping.answering(
                "ps --all --format {{.Names}}",
                "porelo-default_held-one\nporelo-default_held-two\n");
        stopping.answering(
                "ps",
                "porelo-default_held-one\tExited (143)\t\t\tdefault\tguarded\tr\t\t"
                        + STOPPED_ID
                        + "\theld-one\n"
                        + "porelo-default_held-two\tUp 4 minutes\t\t\tdefault\tguarded\tr\t\t"
                        + RUNNING_ID
                        + "\theld-two\n");
        stopping.answering("for-each-ref", "");
        return context;
    }

    @Test
    void theReasonOfAFailureIsNeverOnlyAPathAndNeverNull() {
        assertThat(Clearing.reason(new java.nio.file.AccessDeniedException("/kept/file")))
                .as("a file's exception carries the path as its message")
                .isEqualTo("AccessDeniedException: /kept/file");
        assertThat(
                        Clearing.reason(
                                new java.nio.file.FileSystemException(
                                        "/kept/file", null, "Device or resource busy")))
                .as("a reason it has is kept")
                .isEqualTo("/kept/file: Device or resource busy");
        assertThat(Clearing.reason(new IOException()))
                .as("no message at all")
                .isEqualTo("IOException");
    }

    private static boolean wouldGo(final Clearing.Item item, final String task) {
        return item.kind().equals("task")
                && item.what().equals(task)
                && item.status() == Clearing.Status.WOULD_REMOVE;
    }

    @Test
    void clearingTheAccountWithoutForceNamesEachBuiltInTaskThatNeedsItAndRemovesNothing(
            @TempDir final Path dir) throws Exception {
        // Seen from the window: the other projects went, both tasks stayed, and each said "null".
        final StoppingCommandRunner stopping = new StoppingCommandRunner();
        final PoreloContext context = builtInTasks(dir, stopping);

        final Clearing.Result listed = new Clearing(context).account(true, false);
        final Clearing.Result cleared = new Clearing(context).account(false, false);

        for (final Clearing.Result result : java.util.List.of(listed, cleared)) {
            assertThat(result.refused()).as("%s", result.items()).isTrue();
            assertThat(result.items())
                    .as("each task is listed as force would take it")
                    .anyMatch(item -> wouldGo(item, "porelo-default_held-one"))
                    .anyMatch(item -> wouldGo(item, "porelo-default_held-two"));
            assertThat(result.items())
                    .filteredOn(item -> item.status() == Clearing.Status.NOT_REMOVED)
                    .as("refused as any other project is, each reason naming its task")
                    .allMatch(item -> item.kind().equals("project"))
                    .allMatch(item -> item.what().equals("default"))
                    .extracting(Clearing.Item::why)
                    .containsExactly(
                            "1 task(s) are still up: porelo-default_held-two"
                                    + Clearing.FORCE_CLEARS,
                            "task porelo-default_held-one was not removed: it is stopped and"
                                    + " nothing recorded what it holds"
                                    + Clearing.FORCE_CLEARS);
        }
        assertThat(dir.resolve("data/porelo/mirrors/uc.git"))
                .as("no other project goes while the built-in one refuses")
                .exists();
        assertThat(stopping.lines()).noneMatch(line -> line.startsWith("podman rm"));
    }

    @Test
    void clearingTheAccountWithForceRemovesTheBuiltInTasksAndTheOtherProjects(
            @TempDir final Path dir) throws Exception {
        final StoppingCommandRunner stopping = new StoppingCommandRunner();
        final PoreloContext context = builtInTasks(dir, stopping);

        final Clearing.Result cleared = new Clearing(context).account(false, true);

        assertThat(cleared.items())
                .as("nothing is left")
                .noneMatch(item -> item.status() == Clearing.Status.NOT_REMOVED)
                .filteredOn(item -> item.kind().equals("task"))
                .extracting(Clearing.Item::what, Clearing.Item::status)
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple(
                                "porelo-default_held-one", Clearing.Status.REMOVED),
                        org.assertj.core.groups.Tuple.tuple(
                                "porelo-default_held-two", Clearing.Status.REMOVED));
        assertThat(dir.resolve("data/porelo/mirrors/uc.git")).doesNotExist();
    }

    @Test
    void aRemovalThatThrowsNamesItsReasonAndHandsTheExceptionToTheLogAndTheOtherTaskGoes(
            @TempDir final Path dir) throws Exception {
        final StoppingCommandRunner stopping = new StoppingCommandRunner();
        builtInTasks(dir, stopping);
        final FakeCommandRunner failing =
                new FakeCommandRunner() {
                    @Override
                    public org.fuin.porelo.core.process.CommandResult run(
                            final org.fuin.porelo.core.process.Command command) {
                        if (command.describe().startsWith("podman rm ")
                                && command.arguments().getLast().equals(STOPPED_ID)) {
                            throw new IllegalStateException();
                        }
                        return stopping.run(command);
                    }
                };
        final java.util.Map<String, Exception> logged = new java.util.HashMap<>();

        final Clearing.Result cleared =
                new Clearing(context(dir, failing).recognizingTasks(), logged::put)
                        .account(false, true);

        assertThat(cleared.items())
                .as("an exception without a message still gives a reason")
                .anyMatch(
                        item ->
                                item.what().equals("porelo-default_held-one")
                                        && item.status() == Clearing.Status.NOT_REMOVED
                                        && item.why().equals("IllegalStateException"))
                .as("the other task goes on")
                .anyMatch(
                        item ->
                                item.what().equals("porelo-default_held-two")
                                        && item.status() == Clearing.Status.REMOVED);
        assertThat(logged)
                .as("the exception reaches the log")
                .containsOnlyKeys("task porelo-default_held-one")
                .hasEntrySatisfying(
                        "task porelo-default_held-one",
                        ex -> assertThat(ex).isInstanceOf(IllegalStateException.class));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
        "running,true",
        "paused,false",
        "created,true",
        "created,false",
        "exited,true",
        "exited,false",
        "gone,true",
        "gone,false"
    })
    void whatTheListingSaysNeedsForceIsWhatTheRemovalRefuses(
            final String state, final boolean noted, @TempDir final Path dir) throws Exception {
        final StoppingCommandRunner stopping = new StoppingCommandRunner();
        final PoreloContext context = builtInTasks(dir, stopping);
        final String task = "porelo-default_held-one";
        if (state.equals("gone")) {
            stopping.failing("container inspect", 125, "Error: no such container\n");
        } else {
            stopping.initially(state);
        }
        if (noted) {
            org.fuin.porelo.app.model.UnhandedWork.note(
                    context.paths().tasks().containerState(task),
                    new org.fuin.porelo.app.model.UnhandedWork.Held(true, 0, 2, null));
        }
        final org.fuin.porelo.app.task.TaskControl tasks =
                new org.fuin.porelo.app.task.TaskControl(context);

        final boolean needsForce = tasks.needsForce(task) != null;

        assertThat(tasks.remove(task, false, false).removed())
                .as("removed without force, of a task %s with work noted: %s", state, noted)
                .isEqualTo(!needsForce);
    }

    @Test
    void anAccountWithWorkWaitingInOneProjectClearsNothingAndItsListingStillNamesEverything(
            @TempDir final Path dir) throws Exception {

        // The account was cleared project by project and stopped at the first that held work: the
        // ones before it were gone, and the listing a person confirmed had stopped there too. With
        // git itself: the gate asks it.
        context(dir);
        final PoreloContext context =
                new PoreloContext(
                                NoTasks.over(
                                        new org.fuin.porelo.core.process.ProcessCommandRunner()),
                                new PoreloPaths(
                                        XdgPaths.of(
                                                name ->
                                                        switch (name) {
                                                            case "XDG_DATA_HOME" ->
                                                                    dir.resolve("data").toString();
                                                            case "XDG_STATE_HOME" ->
                                                                    dir.resolve("state").toString();
                                                            case "XDG_RUNTIME_DIR" ->
                                                                    dir.resolve("run").toString();
                                                            default -> null;
                                                        },
                                                dir),
                                        dir.resolve("bin")),
                                arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        project("one");
        project("two");
        final Path mirror = dir.resolve("data/porelo/mirrors/two.git");
        new org.fuin.porelo.core.process.ProcessCommandRunner()
                .runOrFail(
                        org.fuin.porelo.core.process.Command.of(
                                "sh",
                                "-c",
                                "rm -rf "
                                        + mirror
                                        + " "
                                        + dir.resolve("data/porelo/mirrors/one.git")
                                        + " && git init -q --bare "
                                        + dir.resolve("data/porelo/mirrors/one.git")
                                        + " && git init -q --bare "
                                        + mirror
                                        + " && t=$(git --git-dir "
                                        + mirror
                                        + " hash-object -w -t blob --stdin </dev/null)"
                                        + " && tree=$(git --git-dir "
                                        + mirror
                                        + " mktree </dev/null)"
                                        + " && c=$(echo work | git --git-dir "
                                        + mirror
                                        + " -c user.name=a -c user.email=a@b commit-tree $tree)"
                                        + " && git --git-dir "
                                        + mirror
                                        + " update-ref refs/porelo/incoming/x $c"));

        final Clearing.Result listed = new Clearing(context).account(true, false);
        assertThat(listed.items()).anyMatch(item -> item.what().contains("one.git"));
        assertThat(listed.items()).anyMatch(item -> item.what().contains("two.git"));

        final Clearing.Result cleared = new Clearing(context).account(false, false);

        assertThat(cleared.refused()).isTrue();
        assertThat(dir.resolve("data/porelo/mirrors/one.git"))
                .as("nothing is cleared while one project refuses")
                .exists();
    }

    @Test
    void atATerminalWhatTheListingNamesIsOfferedToBeClearedWithNoAsTheDefault(
            @TempDir final Path dir) throws IOException {
        final PoreloContext context = context(dir);
        project("one");
        final java.util.function.Function<Offer.Asker, String> clear =
                asker -> {
                    final ClearCommand command = new ClearCommand();
                    command.setContext(context);
                    command.asker = asker;
                    final java.io.StringWriter out = new java.io.StringWriter();
                    final picocli.CommandLine cmd = new picocli.CommandLine(command);
                    cmd.setOut(new java.io.PrintWriter(out));
                    cmd.setErr(new java.io.PrintWriter(out));
                    cmd.execute();
                    return out.toString();
                };

        assertThat(clear.apply(question -> "")).contains("nothing was removed");
        assertThat(dir.resolve("data/porelo/mirrors/one.git")).exists();
        assertThat(clear.apply(Offer.Asker.NOBODY)).contains("run it again with --yes");

        assertThat(clear.apply(question -> "y")).contains("removed");
        assertThat(dir.resolve("data/porelo/mirrors/one.git")).doesNotExist();
    }
}
