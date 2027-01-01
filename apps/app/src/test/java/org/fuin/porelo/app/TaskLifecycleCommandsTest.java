package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.account.ProjectRegistry;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.mailbox.TransportDirectory;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.RunPlace;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.model.TaskSecrets;
import org.fuin.porelo.app.model.TaskSession;
import org.fuin.porelo.app.model.TaskTarget;
import org.fuin.porelo.app.model.UnhandedWork;
import org.fuin.porelo.app.task.McpDaemonSockets;
import org.fuin.porelo.app.task.McpWiring;
import org.fuin.porelo.app.task.TaskControl;
import org.fuin.porelo.app.task.TaskListCommand;
import org.fuin.porelo.app.task.TaskNames;
import org.fuin.porelo.app.task.TaskResumeCommand;
import org.fuin.porelo.app.task.TaskRunRecords;
import org.fuin.porelo.app.task.TaskStopCommand;
import org.fuin.porelo.app.task.TaskUsage;
import org.fuin.porelo.app.taskstate.TaskHelpers;
import org.fuin.porelo.app.taskstate.TaskReservations;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.wire.Sidecar;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import picocli.CommandLine;

/** Tests for {@link TaskListCommand} and {@link TaskStopCommand}. */
class TaskLifecycleCommandsTest {

    /**
     * The container's process as the runtime answers it: a live one, since a resume enters only a
     * process that still has the start instant it was found with.
     */
    private static final String RUNNING = String.valueOf(ProcessHandle.current().pid());

    /** The start instant a watcher was recorded with, which a resume replaces with the live one. */
    private static final String STARTED = java.time.Instant.EPOCH.toString();

    private final StringWriter out = new StringWriter();

    private final StringWriter err = new StringWriter();

    private final StoppingCommandRunner runner = new StoppingCommandRunner();

    private Path root;

    private PoreloContext context(Path dir) {
        root = dir;
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        return new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0)
                .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN)
                .withEnforcement(org.fuin.porelo.app.testsupport.RulesLoadedAsPrepared::of);
    }

    /**
     * Brings a task back, which is what {@code task start} does when the container is already
     * there.
     *
     * <p>Driven here rather than through the command line, because there is no verb of its own any
     * more: one verb decides from the task's state. That the VERB reaches this is proved in
     * TaskRunCommandTest, where a project fixture exists; what is proved here is the unit.
     *
     * @param context The context.
     * @param container Container name.
     * @return Exit code.
     */
    private int resume(PoreloContext context, String container) throws IOException {
        // Every start records them, so a resume that finds none has another task than the test's.
        final Path state = context.paths().tasks().containerState(container);
        if (Files.isDirectory(state)
                && TaskHelpers.readFrom(state).helpers().stream()
                        .noneMatch(helper -> "egress".equals(helper.name()))) {
            LegacyTaskFixture.resolverAndProxy(context, container);
        }
        final PrintWriter o = new PrintWriter(out);
        final PrintWriter e = new PrintWriter(err);
        final int code = TaskResumeCommand.resume(context, container, o, e, null);
        o.flush();
        e.flush();
        return code;
    }

    private int execute(PoreloContext context, String... args) {
        final CommandLine cmd = PoreloCli.commandLine(context);
        cmd.setOut(new PrintWriter(out));
        cmd.setErr(new PrintWriter(err));
        return cmd.execute(args);
    }

    /**
     * Makes the fake answer the workspace census the stop command runs in the container.
     *
     * @param dir Test directory.
     * @param counts What the census prints: changed files, then unpushed commits.
     */
    private void workspaceReports(Path dir, String counts) {
        runner.answering("git status --porcelain", counts);
    }

    /** Stops every helper stand-in the test started. */
    @AfterEach
    void stopStandIns() throws IOException {
        if (root != null) {
            HelperStandIn.stop(root.resolve("helpers"));
        }
    }

    /**
     * A helper that records its pid, as a real one does once it is up, and blocks until stopped.
     */
    private Path standIn() throws IOException {
        return HelperStandIn.write(root.resolve("helpers"), true);
    }

    /** What a real helper does once it is up, and what resuming waits for. */
    private String writesItsPid(Path state, String helper) throws IOException {
        return "exec " + standIn() + " --pid-file " + state.resolve(helper + ".pid");
    }

    /** A helper's command that comes up as a real one does, recording its pid. */
    private java.util.List<String> comesUp(Path state, String helper, String... arguments)
            throws IOException {
        final java.util.List<String> command = new java.util.ArrayList<>();
        command.add(standIn().toString());
        command.addAll(java.util.List.of(arguments));
        command.add("--pid-file");
        command.add(state.resolve(helper + ".pid").toString());
        return command;
    }

    /**
     * What a broker's recorded command ends in, with the file of its token in the task's state: the
     * account it serves and the port the container holds in its environment.
     */
    private java.util.List<String> brokering(final Path state, final java.util.List<String> command)
            throws IOException {
        Files.createDirectories(state);
        Files.writeString(state.resolve(TaskSecrets.PROVIDER_FILE), "a-token");
        runner.answering("/bin/cat /etc/hosts", "169.254.1.2\thost.containers.internal\n");
        final java.util.List<String> all = new java.util.ArrayList<>(command);
        try (java.net.ServerSocket free =
                new java.net.ServerSocket(0, 1, java.net.InetAddress.ofLiteral("127.0.0.1"))) {
            all.addAll(
                    java.util.List.of(
                            "--credential",
                            "an-account",
                            "--port",
                            String.valueOf(free.getLocalPort())));
        }
        return all;
    }

    private void tasks(String rows) {
        runner.answering("ps", LegacyTaskFixture.listed(rows, "c0ffeec0ffee"));
    }

    private void stoppedTask(PoreloContext context) throws IOException {
        LegacyTaskFixture.record(context, "porelo-uc-shell-1", "uc", "c0ffeec0ffee");
        tasks("porelo-uc-shell-1\tExited (0)\t\t\tuc\tguarded\tuc\t\tc0ffeec0ffee\n");
    }

    private Path stateOf(String container) throws IOException {
        return stateOf(container, "uc");
    }

    private Path stateOf(String container, String project) throws IOException {
        final Path state = root.resolve("run/porelo").resolve(container);
        Files.createDirectories(state);
        Sidecar.recordId(state, "c0ffeec0ffee");
        new Sidecar(
                        Sidecar.VERSION,
                        project,
                        "guarded",
                        state.resolve("r.nft").toString(),
                        "/usr/bin/porelo",
                        state.toString())
                .writeTo(state.resolve("sidecar.json"));
        return state;
    }

    @Test
    void listsTasksWithTheProjectTheyBelongTo(@TempDir Path dir) throws IOException {

        final PoreloContext context = context(dir);
        tasks("porelo-uc-shell-1\tUp 4 minutes\nnot-porelo-at-all\tUp 2 hours\n");
        stateOf("porelo-uc-shell-1");

        assertThat(execute(context, "task", "list")).isZero();
        assertThat(out.toString())
                .as("listed by the name it has in its project, beside the project")
                .contains("shell-1 ")
                .contains("uc")
                .contains("guarded")
                .as("the state's first word; the age column says how long")
                .contains(" Up ");
        assertThat(out.toString())
                .as("another user's container is not Porelo's business")
                .doesNotContain("not-porelo-at-all");
    }

    /**
     * What a restart leaves: the runtime directory gone, the task's knowledge saved where a reboot
     * does not reach.
     */
    private void takenDownByARestart(Path dir, String container) throws IOException {
        takenDownByARestart(dir, container, org.fuin.porelo.wire.TaskMode.AGENT, null);
    }

    private void takenDownByARestart(
            Path dir,
            String container,
            org.fuin.porelo.wire.TaskMode mode,
            @org.jspecify.annotations.Nullable String prompt)
            throws IOException {
        final Path saved = dir.resolve("state/porelo/tasks").resolve(container);
        Files.createDirectories(saved);
        new org.fuin.porelo.wire.TaskProfile(
                        org.fuin.porelo.wire.TaskProfile.VERSION,
                        "example",
                        mode,
                        prompt,
                        null,
                        "2026-10-01T06:00:00Z",
                        "deny")
                .writeTo(saved);
    }

    @Test
    void anUnattendedTaskTheRestartInterruptedIsNotStartedAgainAndKeepsItsSession(@TempDir Path dir)
            throws IOException {

        // A run nobody watches must not start again on its own after a reboot, and the conversation
        // its next start continues must not be lost on the way.
        final PoreloContext context = context(dir);
        tasks("porelo-uc-talk\tExited (143)\t1700000000\t1700000100\tuc\tguarded\tuc\t\n");
        takenDownByARestart(
                dir, "porelo-uc-talk", org.fuin.porelo.wire.TaskMode.UNATTENDED, "hello");
        new TaskSession(context).record("porelo-uc-talk", "s-1");

        assertThat(execute(context, "task", "start", "--restarted"))
                .as("nothing failed: nothing was started")
                .isZero();

        assertThat(out.toString())
                .as("what --restarted said")
                .doesNotContain("back  porelo-uc-talk")
                .doesNotContain("back      porelo-uc-talk")
                .contains(
                        "stays     porelo-uc-talk: its run was interrupted by the restart; its session is kept");
        assertThat(runner.lines()).as("what was run").noneMatch(line -> line.contains(" start "));
        assertThat(new TaskSession(context).recorded("porelo-uc-talk"))
                .as("its session")
                .contains("s-1");
    }

    @Test
    void theListDoesNotOfferToBringBackAnUnattendedTaskTheRestartInterrupted(@TempDir Path dir)
            throws IOException {

        // Listed under the line that says '--restarted' brings it back, a person waits for a run
        // that never comes.
        final PoreloContext context = context(dir);
        tasks(
                "porelo-uc-talk\tExited (143)\t1700000000\t1700000100\tuc\tguarded\tuc\t\n"
                        + "porelo-uc-work\tExited (143)\t1700000000\t1700000100\tuc\tguarded\tuc\t\n");
        takenDownByARestart(
                dir, "porelo-uc-talk", org.fuin.porelo.wire.TaskMode.UNATTENDED, "hello");
        takenDownByARestart(dir, "porelo-uc-work");

        assertThat(execute(context, "task", "list")).isZero();

        assertThat(out.toString())
                .as("what the list said")
                .contains("down because the machine restarted: porelo-uc-work\n")
                .contains(
                        "interrupted by the machine's restart, staying stopped: porelo-uc-talk\n");
    }

    @Test
    void theListSaysWhichTasksARestartTookDownAndTheOneCommandThatBringsThemBack(@TempDir Path dir)
            throws IOException {

        final PoreloContext context = context(dir);
        tasks("porelo-uc-work\tExited (143)\t1700000000\t1700000100\tuc\tguarded\tuc\t\n");
        takenDownByARestart(dir, "porelo-uc-work");

        assertThat(execute(context, "task", "list")).isZero();
        assertThat(out.toString())
                .contains("down because the machine restarted: porelo-uc-work")
                .contains("'porelo task start --restarted' brings them all back");
    }

    @Test
    void bringingThemBackNamesNoneAndSaysForEachWhetherItCameBack(@TempDir Path dir)
            throws IOException {

        // Each goes through the start a person would type; one that cannot come back is said, by
        // name, with why.
        final PoreloContext context = context(dir);
        tasks("porelo-uc-work\tExited (143)\t1700000000\t1700000100\tuc\tguarded\tuc\t\n");
        takenDownByARestart(dir, "porelo-uc-work");

        assertThat(execute(context, "task", "start", "--restarted")).isEqualTo(1);
        assertThat(out.toString()).contains("not back  porelo-uc-work: ");
    }

    @Test
    void aTaskBroughtBackIsCheckedAsThePersonsOwnStartIs(@TempDir Path dir) throws IOException {

        // Harm: after a reboot every task stayed down, each "not back" because the start it went
        // through had no check of its parts and place, which only the person's own command got.
        final PoreloContext context = context(dir);
        final Path file = dir.resolve("project.yml");
        Files.writeString(
                file,
                "project:\n  name: uc\n  security_class: guarded\nimage:\n  from: ubuntu:24.04\n");
        Files.createDirectories(dir.resolve("data/porelo/projects"));
        Files.writeString(dir.resolve("data/porelo/projects/uc"), file + "\n");
        Files.createDirectories(dir.resolve("data/porelo/mirrors/uc.git/objects"));
        tasks("porelo-uc-work\tExited (143)\t1700000000\t1700000100\tuc\tguarded\tuc\t\n");
        takenDownByARestart(dir, "porelo-uc-work");

        execute(context, "task", "start", "--restarted");

        assertThat(out.toString())
                .as("what --restarted said")
                .contains("porelo-uc-work")
                .doesNotContain("no project 'uc' here")
                .doesNotContain("checks no start's parts and place");
    }

    @Test
    void aTaskMadeUnderTheNewNamesIsBroughtBackAndContinuedByTheTaskItsRecordNames(
            @TempDir Path dir) throws IOException {

        // Its container is porelo-uc_<task>: cutting "porelo-uc-" off it finds no task, and the
        // restart said nothing recorded its project while the record named all of it.
        final PoreloContext context = context(dir);
        final String talkId = "1".repeat(64);
        final String workId = "2".repeat(64);
        tasks(
                "porelo-uc_talk\tExited (143)\t1700000000\t1700000100\tuc\tguarded\tuc\t\t"
                        + talkId
                        + "\ttalk\n"
                        + "porelo-uc_work\tExited (143)\t1700000000\t1700000100\tuc\tguarded\tuc\t\t"
                        + workId
                        + "\twork\n");
        takenDownByARestart(
                dir, "porelo-uc_talk", org.fuin.porelo.wire.TaskMode.UNATTENDED, "hello");
        takenDownByARestart(dir, "porelo-uc_work");
        TaskIdentityFixture.record(context.paths(), "porelo-uc_talk", "uc", "talk", talkId);
        TaskIdentityFixture.record(context.paths(), "porelo-uc_work", "uc", "work", workId);

        execute(context, "task", "start", "--restarted");

        assertThat(out.toString())
                .as("what --restarted said")
                .contains("'porelo task start talk --project uc --prompt ...' continues it")
                .doesNotContain("nothing recorded which project or repository it was");
        // Taken to the start a person would type: what stops it now is that start's own answer.
        assertThat(out.toString()).contains("not back  porelo-uc_work: ");
        assertThat(out.toString()).doesNotContain("porelo-uc_work: start exited");
    }

    @Test
    void aFreeNameHasNoNote(@TempDir Path dir) {
        final PoreloContext context = context(dir);
        tasks("");
        final TaskNames.Chosen free = TaskNames.choose(context, "default", "my-first");
        assertThat(free.name()).isEqualTo("my-first");
        assertThat(free.note()).as("nothing to say for a free name").isNull();
    }

    @Test
    void aRepositoryNamedLikeARescueGivesItsUnnamedTaskAnotherName(@TempDir Path dir) {
        // Harm: the start chooses a name that it then refuses itself.
        final PoreloContext context = context(dir);
        tasks("");
        assertThat(TaskNames.choose(context, "default", "fix-rescued").name()).isEqualTo("work");
    }

    @Test
    void aNameHeldByATaskIsSaidWithTheTaskAndTheNameTakenInstead(@TempDir Path dir)
            throws java.io.IOException {
        final PoreloContext context = context(dir);
        tasks(
                "porelo-default_my-first\tUp 4 minutes\t1700000000\t0\tdefault\tguarded\tmy-first\t\t0123456789abcdef\tmy-first\n");
        TaskIdentityFixture.record(
                context.paths(),
                "porelo-default_my-first",
                "default",
                "my-first",
                "0123456789abcdef");
        assertThat(TaskNames.choose(context, "default", "my-first").note())
                .isEqualTo("name my-first is held by the task my-first; this task is my-first-2");
    }

    @Test
    void aNameHeldByAContainerOfThatNameIsSaidSo(@TempDir Path dir) {
        final PoreloContext context = context(dir);
        tasks(
                "porelo-default-my-first\tUp 4 minutes\t1700000000\t0\tdefault\tguarded\tmy-first\t\n");
        assertThat(TaskNames.choose(context, "default", "my-first").note())
                .isEqualTo(
                        "name my-first is held by a container of that name; this task is my-first-2");
    }

    @Test
    void aNameHeldByAStartReservingItIsSaidSo(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        tasks("");
        try (var held =
                new TaskReservations(context)
                        .reserve("default", "my-first", "porelo-default_my-first", "first")) {
            assertThat(TaskNames.choose(context, "default", "my-first").note())
                    .isEqualTo(
                            "name my-first is held by a start reserving it; this task is my-first-2");
        }
    }

    @Test
    void aNameThatMovesTwiceSaysTheNameFirstWantedAndTheOneTaken(@TempDir Path dir) {
        final PoreloContext context = context(dir);
        tasks(
                "porelo-default-my-first\tUp 4 minutes\t1700000000\t0\tdefault\tguarded\tmy-first\t\n"
                        + "porelo-default-my-first-2\tUp 4 minutes\t1700000000\t0\tdefault\tguarded\tmy-first\t\n");
        final TaskNames.Chosen chosen = TaskNames.choose(context, "default", "my-first");
        assertThat(chosen.name()).isEqualTo("my-first-3");
        assertThat(chosen.note())
                .isEqualTo(
                        "name my-first is held by a container of that name; this task is"
                                + " my-first-3");
    }

    @Test
    void aChoiceMovedOnKeepsTheNameFirstWantedAndWhatHeldItEachHolderSaidWhole() {
        // A free choice takes the holder it is given, and a held one keeps its first holder.
        for (final String holder :
                java.util.List.of(
                        "the task uc", "a container of that name", "a start reserving it")) {
            final TaskNames.Chosen moved = TaskNames.Chosen.free("uc").movedOn("uc-2", holder);
            assertThat(moved.note())
                    .isEqualTo("name uc is held by " + holder + "; this task is uc-2");
            assertThat(moved.movedOn("uc-3", "the task uc-2").note())
                    .as("a second move keeps the first holder")
                    .isEqualTo("name uc is held by " + holder + "; this task is uc-3");
        }
        assertThat(TaskNames.Chosen.free("uc").note()).isNull();
    }

    @Test
    void anUnnamedTaskIsNamedAfterItsRepositoryAndNeverTakesOverOneThatIsThere(@TempDir Path dir) {

        // Unnamed starts were all 'shell', which read as the wrong mode for an agent's session
        // (2026-10-01).
        final PoreloContext context = context(dir);
        tasks("");
        assertThat(TaskNames.fromRepository(context, "default", "my-first")).isEqualTo("my-first");

        tasks(
                "porelo-default-my-first\tUp 4 minutes\t1700000000\t0\tdefault\tguarded\tmy-first\t\n"
                        + "porelo-default-my-first-2\tExited (0)\t1700000000\t1700000100\tdefault\tguarded\tmy-first\t\n");
        assertThat(TaskNames.fromRepository(context, "default", "my-first"))
                .isEqualTo("my-first-3");
        // A name neither a container nor a peer may start with.
        assertThat(TaskNames.fromRepository(context, "default", ".forge")).isEqualTo("forge");
        // A repository named like the room's people or a person: a task of that name would have
        // its every message held, or pass as a person's.
        assertThat(TaskNames.fromRepository(context, "default", "people"))
                .as("the people's name")
                .isEqualTo("work");
        assertThat(TaskNames.fromRepository(context, "default", "person"))
                .as("a person's name")
                .isEqualTo("work");
        // A repository named like a container: a start would refuse the task it names.
        assertThat(TaskNames.fromRepository(context, "default", "porelo-pi"))
                .as("a container's beginning")
                .isEqualTo("pi");
    }

    @Test
    void anUnnamedTaskOnALongRepositoryNameGetsANameItsContainerCanHave(@TempDir Path dir) {

        // The project proposed for a 26-character repository and the repository's own name made a
        // 68-character container name, which the start then refused.
        final PoreloContext context = context(dir);
        final String project = "example-shop-api-templates-project";
        tasks("");

        final String first =
                TaskNames.fromRepository(context, project, "example-shop-api-templates");

        assertThat(first).as("cut at a word to the room left").isEqualTo("example-shop-api");
        assertThat(org.fuin.porelo.core.project.ContainerName.refusal(project, first))
                .as("the start takes the name it chose")
                .isEmpty();

        tasks(
                "porelo-"
                        + project
                        + "-example-shop-api\tUp 4 minutes\t1700000000\t0\t"
                        + project
                        + "\tguarded\texample-shop-api-templates\t\n");
        final String second =
                TaskNames.fromRepository(context, project, "example-shop-api-templates");

        assertThat(second)
                .as("the second's number counts inside the room")
                .isEqualTo("example-shop-api-2");
        assertThat(org.fuin.porelo.core.project.ContainerName.refusal(project, second))
                .as("the second fits as well")
                .isEmpty();
    }

    @Test
    void anUnnamedTaskNeverGetsANameTheStartWouldRefuse(@TempDir Path dir) {

        // Each of these was the name a start chose and then refused as no task's.
        final PoreloContext context = context(dir);
        tasks("");
        final String dated = "2026-annualcompliancebericht-project";

        assertThat(TaskNames.fromRepository(context, dated, "2026-annualcompliancebericht"))
                .as("a cut to digits only would read as a login container")
                .isEqualTo("work");
        assertThat(TaskNames.fromRepository(context, "default", "a.b"))
                .as("a dot is in a repository's name, never a task's")
                .isEqualTo("a-b");

        tasks("porelo-default-porelo\tUp 4 minutes\t1700000000\t0\tdefault\tguarded\tporelo\t\n");
        assertThat(TaskNames.fromRepository(context, "default", "porelo"))
                .as("a second task would begin like a container")
                .isEqualTo("work-2");
    }

    @Test
    void aSecondUnnamedTaskCutsItsBaseFurtherForItsNumber(@TempDir Path dir) {

        // 22 characters beside this project: the first takes 21, and '-2' needs two of them.
        final PoreloContext context = context(dir);
        final String project = "example-shop-api-templates-project";
        tasks(
                "porelo-"
                        + project
                        + "-example-shop-api-1234\tUp 4 minutes\t1700000000\t0\t"
                        + project
                        + "\tguarded\texample-shop-api-1234-templates\t\n");

        final String second =
                TaskNames.fromRepository(context, project, "example-shop-api-1234-templates");

        assertThat(second).as("cut back a word to make room").isEqualTo("example-shop-api-2");
        assertThat(org.fuin.porelo.core.project.ContainerName.refusal(project, second))
                .as("the start takes it")
                .isEmpty();
    }

    @Test
    void outsideACheckoutAStoppedTaskIsStartedByEitherOfItsNamesWithoutItsProject(@TempDir Path dir)
            throws IOException {

        // 'porelo task start t1' in the home directory said no project was named and the directory
        // was in no checkout, while 'porelo tasks' listed t1: only '-p' brought it back.
        final PoreloContext context = context(dir);
        Sidecar.recordId(context.paths().tasks().taskRecord("porelo-uc-work"), "c0ffeec0ffee");
        tasks("porelo-uc-work\tExited (143)\t1700000000\t1700000100\tuc\tguarded\tuc\t\n");

        for (final String name : java.util.List.of("work", "porelo-uc-work")) {
            out.getBuffer().setLength(0);
            err.getBuffer().setLength(0);
            execute(context, "task", "start", name, "--detach");
            assertThat(out.toString())
                    .as(name)
                    .contains("project        uc - that of the task porelo-uc-work");
            assertThat(err.toString()).as(name).doesNotContain("no git checkout");
        }
    }

    @Test
    void bringingThemBackWithNoneDownSaysSoAndATaskNameIsRefused(@TempDir Path dir) {

        final PoreloContext context = context(dir);
        tasks("porelo-uc-work\tUp 4 minutes\t1700000000\t0\tuc\tguarded\tuc\t\n");

        assertThat(execute(context, "task", "start", "--restarted")).isZero();
        assertThat(out.toString()).contains("no task is down because the machine restarted");
        assertThat(execute(context, "task", "start", "work", "--restarted")).isEqualTo(64);
        assertThat(err.toString()).contains("takes no task name");
    }

    @Test
    void stillNamesTheProjectAfterTheRuntimeDirectoryIsGone(@TempDir Path dir) throws IOException {

        // The reported case. The sidecar holding project and class lives in $XDG_RUNTIME_DIR, which
        // the system destroys when the user's last session ends, while podman's own store survives
        // - so after a reboot every task that outlived it listed "-" for both. No stateOf() here on
        // purpose: that is what a rebooted machine looks like.
        final PoreloContext context = context(dir);
        Sidecar.recordId(context.paths().tasks().taskRecord("porelo-uc-shell-1"), "c0ffeec0ffee");
        tasks("porelo-uc-shell-1\tExited (143)\t1700000000\t1700000100\tuc\tguarded\n");

        assertThat(execute(context, "task", "list")).isZero();

        final String row =
                out.toString()
                        .lines()
                        .filter(line -> line.startsWith("shell-1"))
                        .findFirst()
                        .orElseThrow();
        assertThat(row).contains("uc").contains("guarded").doesNotContain("-  ");
    }

    @Test
    void theNounAnswersTheQuestionItLooksLikeItIsAsking(@TempDir Path dir) {

        // Six spellings, one answer. 'porelo projects' listed and 'porelo task' printed help, which
        // is the kind of difference nobody can predict and everybody trips over once. A command
        // whose name is a noun lists; the verbs sit under it.
        tasks("porelo-uc-shell\tUp 4 minutes\t1700000000\t0\t\n");

        for (final String[] spelling : new String[][] {{"task"}, {"tasks"}, {"task", "list"}}) {
            out.getBuffer().setLength(0);
            assertThat(execute(context(dir), spelling)).as(String.join(" ", spelling)).isZero();
            assertThat(out.toString()).as(String.join(" ", spelling)).contains("porelo-uc-shell");
        }
    }

    @Test
    void namesTheTasksWhenNoneWasGiven(@TempDir Path dir) {

        // Asked for after a verb answered "Missing required parameter: TASK" on a machine where
        // Porelo knew exactly which containers it could have been given. The name is not the hard
        // part of the job; finding it is.
        final PoreloContext context = context(dir);
        tasks(
                "porelo-uc-shell-1\tExited (143)\t1700000000\t1700000100\t\n"
                        + "porelo-uc-build-2\tUp 4 minutes\t1700000000\t0\t\n");

        assertThat(execute(context, "task", "remove")).isNotZero();

        // Both, unlike the verb this replaced: removing a running task is a refusal that names its
        // own way out, and leaving it off the list would hide that the command applies to it at
        // all. Offering nothing is worse than offering something that answers.
        assertThat(err.toString()).contains("porelo-uc-shell-1").contains("porelo-uc-build-2");
    }

    @Test
    void namesTheRunningTasksWhenAttachWasGivenNoName(@TempDir Path dir) {

        // The other way round, and the reason one list for every command would be wrong twice.
        final PoreloContext context = context(dir);
        tasks(
                "porelo-uc-shell-1\tExited (143)\t1700000000\t1700000100\t\n"
                        + "porelo-uc-build-2\tUp 4 minutes\t1700000000\t0\t\n");

        assertThat(execute(context, "task", "attach")).isNotZero();

        assertThat(err.toString())
                .contains("porelo-uc-build-2")
                .doesNotContain("porelo-uc-shell-1");
    }

    @Test
    void doesNotOfferALoginContainerAsATask(@TempDir Path dir) {

        // A completion built on the 'porelo-' prefix would put the throwaway containers 'vault
        // login' creates back in front of somebody - the same defect that put them in task list.
        final PoreloContext context = context(dir);
        tasks(
                "porelo-uc-shell-1\tExited (143)\t1700000000\t1700000100\t\n"
                        + "porelo-login-1788886971400\tExited (0)\t1700000000\t1700000100\t\n");

        assertThat(execute(context, "task", "remove")).isNotZero();

        assertThat(err.toString()).contains("porelo-uc-shell-1").doesNotContain("porelo-login-");
    }

    @Test
    void saysWhatARunningTaskHoldsWithoutTryingToDestroyIt(@TempDir Path dir) throws IOException {

        // The whole reason this command exists: uncommitted work used to be reachable only by
        // running 'task stop --purge' and reading the refusal, which is a destructive command used
        // as a query.
        final PoreloContext context = context(dir);
        tasks("porelo-uc-shell-1\tUp 4 minutes\t1700000000\t0\tuc\tguarded\n");
        stateOf("porelo-uc-shell-1");
        workspaceReports(dir, "3 2");

        assertThat(execute(context, "task", "status", "porelo-uc-shell-1")).isZero();

        assertThat(out.toString())
                .contains("porelo-uc-shell-1")
                .contains("uc")
                .contains("guarded")
                .contains("never pushed to the gate");
        // The verbs, not substrings: "--format" contains "rm", which is the same trap already
        // written down about matching "rm --force" by substring.
        assertThat(runner.lines())
                .as("a query changes nothing")
                .noneMatch(
                        line ->
                                line.startsWith("podman rm")
                                        || line.startsWith("podman stop")
                                        || line.startsWith("podman kill"));
    }

    // Harm: a person takes a task for one confined as every other, which it is not.
    @Test
    void namesTheRuntimeOfEveryTaskWhatItLacksAndWhyOneIsWeaker(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = context(dir);
        final String row = "porelo-uc-shell-1\tUp 4 minutes\t1700000000\t0\tuc\toffline\t\t\t";
        Files.writeString(stateOf("porelo-uc-shell-1").resolve("lacks"), "security_label\n");
        workspaceReports(dir, "0 0");
        runner.answering("ps", row + "c0ffeec0ffee\t\tgvisor\n");

        assertThat(execute(context, "task", "status", "porelo-uc-shell-1")).isZero();
        assertThat(out.toString())
                .contains("runtime    gvisor")
                .contains("lacks      security_label")
                .as("the security label alone makes no task weaker")
                .doesNotContain("weaker");

        out.getBuffer().setLength(0);
        assertThat(execute(context, "task", "status", "porelo-uc-shell-1", "--json")).isZero();
        assertThat(out.toString())
                .contains("\"runtime\":\"gvisor\"")
                .contains("\"lacks\":[\"security_label\"]")
                .contains("\"weaker\":false");

        out.getBuffer().setLength(0);
        runner.answering("ps", row + "c0ffeec0ffee\t\tstandard\n");
        assertThat(execute(context, "task", "status", "porelo-uc-shell-1")).isZero();
        assertThat(out.toString())
                .contains("runtime    standard")
                .contains("lacks      security_label")
                .doesNotContain("weaker");

        out.getBuffer().setLength(0);
        Files.writeString(stateOf("porelo-uc-shell-1").resolve("lacks"), "gate\n");
        assertThat(execute(context, "task", "status", "porelo-uc-shell-1")).isZero();
        assertThat(out.toString())
                .contains("weaker     no gate: nobody reviews its work before it leaves");
    }

    @Test
    void saysWhatBecameOfItsMcpEndpointAndNothingForATaskWithout(@TempDir Path dir)
            throws IOException {

        // As the gate is shown: running and where, or why it is absent.
        final PoreloContext context = context(dir);
        tasks("porelo-uc-shell-1\tUp 4 minutes\t1700000000\t0\tuc\tguarded\n");
        final Path state = stateOf("porelo-uc-shell-1");
        workspaceReports(dir, "0 0");

        assertThat(execute(context, "task", "status", "porelo-uc-shell-1")).isZero();
        assertThat(out.toString()).as("no endpoint, no line").doesNotContain("mcp ");

        out.getBuffer().setLength(0);
        Files.writeString(
                state.resolve(McpWiring.RECORD),
                "{\"state\":\"unreachable\",\"socket\":\"/run/x.sock\",\"code\":3}");

        assertThat(execute(context, "task", "status", "porelo-uc-shell-1")).isZero();
        assertThat(out.toString()).contains("mcp        could not reach its daemon socket, exit 3");
    }

    @Test
    void saysTheValuesATaskWasStartedWithAndWhereEachCameFrom(@TempDir Path dir)
            throws IOException {

        // The shell that gave a value is gone by the time somebody asks why the branch has its
        // name; the record answers it, for a person and for a program.
        final PoreloContext context = context(dir);
        tasks("porelo-uc-shell-1\tUp 4 minutes\t1700000000\t0\tuc\tguarded\n");
        Files.writeString(
                stateOf("porelo-uc-shell-1").resolve(TaskInventory.PARAMETERS_FILE),
                "{\"ticket\":{\"values\":[\"AB-12\"],\"origin\":\"command line\"},"
                        + "\"type\":{\"values\":[\"feature\"],\"origin\":\"default\"}}");
        workspaceReports(dir, "0 0");

        assertThat(execute(context, "task", "status", "porelo-uc-shell-1")).isZero();
        assertThat(out.toString())
                .contains("values     ticket=AB-12 (command line), type=feature (default)");

        out.getBuffer().setLength(0);
        assertThat(execute(context, "task", "status", "porelo-uc-shell-1", "--json")).isZero();
        assertThat(out.toString())
                .contains(
                        "\"parameters\":{\"ticket\":{\"values\":[\"AB-12\"],\"origin\":\"command"
                                + " line\"}");
    }

    @Test
    void answersAProgramWhatARunningTaskIsAndWhereItBelongs(@TempDir Path dir) throws IOException {

        // A playbook starts only what is not running, so the names it reads are pinned here.
        final PoreloContext context = context(dir);
        tasks("porelo-uc-shell-1\tUp 4 minutes\t1700000000\t0\tuc\tguarded\n");
        stateOf("porelo-uc-shell-1");
        workspaceReports(dir, "3 2");

        assertThat(execute(context, "task", "status", "porelo-uc-shell-1", "--json"))
                .as("exit code")
                .isZero();

        assertThat(out.toString().strip())
                .as("one JSON object, its names in order")
                .startsWith("{\"name\":\"porelo-uc-shell-1\",\"state\":")
                .contains("\"running\":true,\"project\":\"uc\",\"repository\":");
    }

    @Test
    void answersAProgramWhetherATaskWasStartedWithoutAnAgent(@TempDir Path dir) throws IOException {

        // A window that tries waiting work reads it there: no agent can ever run in such a task.
        final PoreloContext context = context(dir);
        tasks(
                "porelo-uc-shell-1\tUp 4 minutes\t1700000000\t0\tuc\tguarded\n"
                        + "porelo-uc-shell-2\tUp 4 minutes\t1700000000\t0\tuc\tguarded\n");
        new RunPlace(
                        new org.fuin.porelo.gate.review.TaskParts(
                                org.fuin.porelo.gate.review.TaskParts.Workspace.FOREIGN,
                                java.util.List.of(),
                                true,
                                java.util.Set.of(),
                                true),
                        null,
                        "feature")
                .writeTo(stateOf("porelo-uc-shell-1"));
        stateOf("porelo-uc-shell-2");
        workspaceReports(dir, "0 0");

        assertThat(execute(context, "task", "status", "porelo-uc-shell-1", "--json")).isZero();
        assertThat(out.toString()).contains("\"noAgent\":true");
        out.getBuffer().setLength(0);
        assertThat(execute(context, "task", "status", "porelo-uc-shell-2", "--json")).isZero();
        assertThat(out.toString()).contains("\"noAgent\":false");
    }

    @Test
    void answersAProgramThatATaskIsAbsentRatherThanFailing(@TempDir Path dir) {

        // What a first run of a playbook meets: no task yet. An answer, so the play starts it.
        final PoreloContext context = context(dir);
        tasks("");

        assertThat(execute(context, "task", "status", "porelo-uc-shell-9", "--json"))
                .as("exit code")
                .isZero();

        assertThat(out.toString().strip())
                .as("one JSON object")
                .isEqualTo(
                        "{\"name\":\"porelo-uc-shell-9\",\"state\":\"absent\",\"running\":false,"
                                + "\"project\":null,\"repository\":null,\"parameters\":{}}");
    }

    @Test
    void paintsNothingWhenTheOutputIsNotATerminal(@TempDir Path dir) throws IOException {

        // The colour marks work that exists nowhere else, and it must reach a person's terminal and
        // nowhere else: escapes in a pipe, a log or a fixture are noise, and this output is read by
        // scripts too. picocli's Ansi.AUTO decides, which is why it is used rather than escapes
        // written by hand.
        final PoreloContext context = context(dir);
        tasks("porelo-uc-shell-1\tUp 4 minutes\t1700000000\t0\t\n");
        stateOf("porelo-uc-shell-1");
        workspaceReports(dir, "3 2");

        execute(context, "task", "status", "porelo-uc-shell-1");

        assertThat(out.toString()).contains("never pushed to the gate").doesNotContain("\u001b[");
    }

    @Test
    void doesNotCallAStoppedTasksWorkspaceEmpty(@TempDir Path dir) throws IOException {

        // The workspace is inside the container, so once it is stopped nothing can read it. That is
        // not the same as holding nothing, and reporting "nothing" would read as nothing to lose -
        // about a task whose workspace may be full of work.
        final PoreloContext context = context(dir);
        tasks("porelo-uc-shell-1\tExited (143)\t1700000000\t1700000100\tuc\tguarded\n");
        stateOf("porelo-uc-shell-1");

        assertThat(execute(context, "task", "status", "porelo-uc-shell-1")).isZero();

        assertThat(out.toString()).contains("cannot be read").contains("left no record");
    }

    @Test
    void namesTheTasksWhenStatusWasAskedAboutOneThatIsNotThere(@TempDir Path dir) {

        final PoreloContext context = context(dir);
        tasks("porelo-uc-shell-1\tUp 4 minutes\t1700000000\t0\t\n");

        assertThat(execute(context, "task", "status", "porelo-uc-shell-404")).isEqualTo(69);
        assertThat(err.toString()).contains("porelo-uc-shell-1");
    }

    @Test
    void aResumeWhoseRuntimeCannotListItsTasksSaysItCouldNotBeAsked(@TempDir Path dir) {

        // Harm: a runtime that did not answer while the task was looked up ended the resume as an
        // unexpected failure instead of saying that the runtime could not be asked.
        final PoreloContext context = context(dir);
        runner.failing("ps", 125, "cannot connect to the runtime socket");
        final TaskResumeCommand command = new TaskResumeCommand();
        command.setContext(context);
        final CommandLine cmd = new CommandLine(command);
        cmd.setOut(new PrintWriter(out));
        cmd.setErr(new PrintWriter(err));

        assertThat(cmd.execute("porelo-uc-shell-1")).as("%s", err).isEqualTo(69);

        assertThat(err.toString())
                .startsWith("porelo: the runtime could not be asked about porelo-uc-shell-1: ")
                .contains("cannot connect to the runtime socket");
        assertThat(runner.lines()).noneMatch(line -> line.startsWith("podman start"));
    }

    @Test
    void saysATaskPredatesARestartRatherThanLettingPodmanExplain(@TempDir Path dir)
            throws IOException {

        // Reported: 'task resume' on a task from before a reboot answered sixteen frames of picocli
        // wrapping crun's "cannot stat .../vault.sock". The state directory is under
        // $XDG_RUNTIME_DIR, which the system clears on restart, and the container bind-mounts the
        // broker socket out of it - so podman cannot start it and no helper can be started that
        // would bring the socket back. No state directory is exactly that situation.
        final PoreloContext context = context(dir);
        stoppedTask(context);
        runner.answering("container inspect", "c0ffee\n");
        tasks("porelo-uc-shell-1\tExited (143)\t1700000000\t1700000100\t\n");

        assertThat(resume(context, "porelo-uc-shell-1")).isEqualTo(69);

        assertThat(err.toString())
                .contains("before this machine restarted")
                .contains("podman cp porelo-uc-shell-1:/workspace")
                .as("the workspace survives even though the container cannot start")
                .contains("porelo task remove porelo-uc-shell-1 --force");
        assertThat(runner.lines())
                .as("podman is not asked to do something that cannot work")
                .noneMatch(line -> line.startsWith("podman start"));
    }

    @Test
    void theListSendsATaskFromBeforeARestartToACommandThatRuns(@TempDir Path dir)
            throws IOException {

        // The list's start detail named 'porelo task resume', which the lifecycle cut removed:
        // whoever followed it was refused. Attaching offers to copy the workspace out and remove.
        final PoreloContext context = context(dir);
        stoppedTask(context);
        tasks("porelo-uc-shell-1\tExited (143)\t1700000000\t1700000100\t\n");

        final TaskInventory.Task listed =
                TaskInventory.derivingOnce(context).tasks().stream()
                        .filter(task -> task.name().equals("porelo-uc-shell-1"))
                        .findFirst()
                        .orElseThrow();

        assertThat(listed.startAction()).isEqualTo("PREDATES_RESTART");
        assertThat(listed.startDetail())
                .contains("before this machine restarted")
                .contains("'porelo task attach porelo-uc-shell-1' at a terminal offers both")
                .doesNotContain("task resume");
    }

    @Test
    void listsTheLogsATaskHasRatherThanTheOnesItMightHave(@TempDir Path dir) throws IOException {

        // Which files exist depends on what the task started: no gate means no gate.log. Listing a
        // fixed set would send somebody to open one that was never going to be there.
        final PoreloContext context = context(dir);
        tasks("porelo-uc-shell-1\tUp 4 minutes\t1700000000\t0\t\n");
        final Path state = stateOf("porelo-uc-shell-1");
        Files.writeString(state.resolve("gate.log"), "the gate said something\n");
        Files.writeString(state.resolve("vault.log"), "the broker said something\n");
        Files.writeString(state.resolve("watcher.pid"), "4711");

        assertThat(execute(context, "task", "logs", "porelo-uc-shell-1")).isZero();

        assertThat(out.toString())
                .contains("gate.log")
                .contains("vault.log")
                .as("only logs")
                .doesNotContain("watcher.pid");
    }

    @Test
    void countsTheTwoLogsThatDoNotSayLogInTheirName(@TempDir Path dir) throws IOException {

        // Reported: the list was short. 'events.jsonl' is what the firewall blocked - exactly what
        // somebody debugging a task that started and did nothing needs - and 'reader.err' is where
        // the reader hook's own failures go. A suffix rule hid both.
        final PoreloContext context = context(dir);
        tasks("porelo-uc-shell-1\tUp 4 minutes\t1700000000\t0\t\n");
        final Path state = stateOf("porelo-uc-shell-1");
        Files.writeString(state.resolve("events.jsonl"), "{\"host\":\"example.com\"}\n");
        Files.writeString(state.resolve("reader.err"), "the reader complained\n");

        assertThat(execute(context, "task", "logs", "porelo-uc-shell-1")).isZero();

        assertThat(out.toString()).contains("events.jsonl").contains("reader.err");
    }

    @Test
    void neverOffersOrReadsTheTasksOwnToken(@TempDir Path dir) throws IOException {

        // The state directory holds the live phantom token beside the logs, with the sockets, the
        // pid files and the ruleset. This is why the rule is an allow-list: "everything that is not
        // a secret" has to be right forever, including about files a later release adds.
        final PoreloContext context = context(dir);
        tasks("porelo-uc-shell-1\tUp 4 minutes\t1700000000\t0\t\n");
        final Path state = stateOf("porelo-uc-shell-1");
        Files.writeString(state.resolve("vault.token"), "porelo_pt_the_real_thing\n");
        Files.writeString(state.resolve("sidecar.json"), "{}");
        Files.writeString(state.resolve("gate.log"), "a line\n");

        assertThat(execute(context, "task", "logs", "porelo-uc-shell-1")).isZero();
        assertThat(out.toString())
                .contains("gate.log")
                .doesNotContain("vault.token")
                .doesNotContain("sidecar.json");

        assertThat(execute(context, "task", "logs", "porelo-uc-shell-1", "vault.token"))
                .isEqualTo(69);
        assertThat(out.toString()).doesNotContain("porelo_pt_the_real_thing");
    }

    @Test
    void saysWhatTheTwoLogsHoldWhoseNamesDoNotSay(@TempDir Path dir) throws IOException {

        // 'events.jsonl' is the file to read when a task starts and then does nothing, and a person
        // reading the list has no way to know that from the name. The sentence lives here rather
        // than in a client: a table at the other end drifts the day a file is added.
        final PoreloContext context = context(dir);
        tasks("porelo-uc-shell-1\tUp 4 minutes\t1700000000\t0\t\t\n");
        final Path state = stateOf("porelo-uc-shell-1");
        Files.writeString(state.resolve("events.jsonl"), "");
        Files.writeString(state.resolve("reader.err"), "");
        Files.writeString(state.resolve("gate.log"), "a line\n");

        final java.util.List<TaskInventory.Log> logs =
                new TaskInventory(TaskInventory.Parts.of(context)).logs("porelo-uc-shell-1");

        assertThat(logs)
                .filteredOn(log -> log.name().equals("events.jsonl"))
                .singleElement()
                .extracting(TaskInventory.Log::what)
                .asString()
                .contains("firewall stopped");
        assertThat(logs)
                .filteredOn(log -> log.name().equals("reader.err"))
                .singleElement()
                .extracting(TaskInventory.Log::what)
                .asString()
                .as("the consequence, not the description: empty is the normal case")
                .contains("may be incomplete");
        // And nothing for a name that speaks for itself. A sentence saying gate.log is the gate's
        // log is noise, and noise beside the two that matter is what stops them being read.
        assertThat(logs)
                .filteredOn(log -> log.name().equals("gate.log"))
                .singleElement()
                .extracting(TaskInventory.Log::what)
                .isNull();
    }

    @Test
    void leavesAnAbsentDescriptionOutRatherThanSendingItEmpty(@TempDir Path dir)
            throws IOException {

        // A client draws absent as nothing; an empty string under a name reads as a description
        // that failed instead of one nobody gave. The interface built its reader on that.
        final PoreloContext context = context(dir);
        tasks("porelo-uc-shell-1\tUp 4 minutes\t1700000000\t0\t\t\n");
        Files.writeString(stateOf("porelo-uc-shell-1").resolve("gate.log"), "a line\n");

        assertThat(
                        new TaskInventory(TaskInventory.Parts.of(context))
                                .logs("porelo-uc-shell-1")
                                .getFirst()
                                .asMap())
                .doesNotContainKey("what");
    }

    @Test
    void printsTheLogSomebodyAskedFor(@TempDir Path dir) throws IOException {

        final PoreloContext context = context(dir);
        tasks("porelo-uc-shell-1\tUp 4 minutes\t1700000000\t0\t\n");
        Files.writeString(stateOf("porelo-uc-shell-1").resolve("gate.log"), "a line\nanother\n");

        assertThat(execute(context, "task", "logs", "porelo-uc-shell-1", "gate.log")).isZero();

        assertThat(out.toString()).contains("a line").contains("another");
    }

    @Test
    void refusesANameThatIsNotOneOfThatTasksLogs(@TempDir Path dir) throws IOException {

        // Checked against the set this task actually has, so there is no traversal to reason about:
        // anything outside a known answer is simply not one.
        final PoreloContext context = context(dir);
        tasks("porelo-uc-shell-1\tUp 4 minutes\t1700000000\t0\t\n");
        Files.writeString(stateOf("porelo-uc-shell-1").resolve("gate.log"), "a line\n");

        assertThat(execute(context, "task", "logs", "porelo-uc-shell-1", "../../../etc/passwd"))
                .isEqualTo(69);
        assertThat(err.toString()).contains("has no log called").contains("gate.log");
        assertThat(out.toString()).doesNotContain("root:");
    }

    @Test
    void statusAndLogsSayWhatAContainerNamedLikeATaskWithNoRecordedIdIs(@TempDir Path dir)
            throws IOException {

        // Said "there is no task called" over a stopped container whose removal removes what is in
        // it.
        tasks("porelo-uc-shell-1\tExited (0) 5 days ago\n");
        final PoreloContext context = context(dir).recognizingTasks();
        Files.delete(stateOf("porelo-uc-shell-1").resolve(Sidecar.RECORDED_ID));

        assertThat(execute(context, "task", "status", "porelo-uc-shell-1")).isEqualTo(69);
        assertThat(err.toString())
                .contains("porelo-uc-shell-1 is named like a task")
                .contains("no container id")
                .contains("removing it removes what is in it")
                .contains("podman cp")
                .doesNotContain("there is no task called");

        assertThat(execute(context, "task", "logs", "porelo-uc-shell-1")).isEqualTo(69);
        assertThat(err.toString()).contains("is named like a task");
    }

    @Test
    void tellsANameThatNamesNothingApartFromATaskWithNoLogs(@TempDir Path dir) {

        // Reported: 'task logs porelo-does-not' answered "either nothing wrote one, or the machine
        // has restarted since it ran" - which describes a task that exists, about one that never
        // did. The shape of the name is not evidence that it is a task.
        final PoreloContext context = context(dir);
        tasks("porelo-uc-shell-1\tUp 4 minutes\t1700000000\t0\t\n");

        assertThat(execute(context, "task", "logs", "porelo-does-not")).isEqualTo(69);

        assertThat(err.toString())
                .contains("there is no task called porelo-does-not")
                .as("and the ones that do exist")
                .contains("porelo-uc-shell-1");
        assertThat(out.toString()).doesNotContain("machine has restarted");
    }

    @Test
    void stillReadsTheLogsOfAContainerSomebodyRemovedByHand(@TempDir Path dir) throws IOException {

        // Existing OR having logs, not existing alone: a removed container can leave its state
        // directory behind, and those logs are worth reading precisely then.
        final PoreloContext context = context(dir);
        tasks("");
        Files.writeString(stateOf("porelo-uc-shell-1").resolve("gate.log"), "what happened\n");

        assertThat(execute(context, "task", "logs", "porelo-uc-shell-1", "gate.log")).isZero();

        assertThat(out.toString()).contains("what happened");
    }

    @Test
    void saysWhyThereAreNoLogsRatherThanPrintingNothing(@TempDir Path dir) {

        // A task whose state directory went with a restart looks exactly like one that never wrote
        // anything, and an empty answer would let somebody read it as "nothing happened".
        final PoreloContext context = context(dir);
        tasks("porelo-uc-shell-1\tExited (143)\t1700000000\t1700000100\t\n");

        assertThat(execute(context, "task", "logs", "porelo-uc-shell-1")).isZero();

        assertThat(out.toString()).contains("no logs").contains("machine has restarted");
    }

    @Test
    void aStoppedTaskStaysInsideItsColumn(@TempDir Path dir) throws IOException {

        // The runtime's longest phrase is twice the width of the column, and it ran into the helper
        // count: the row stopped being a table exactly when a task had been stopped, which is when
        // an operator is reading this to find the name to resume.
        final PoreloContext context = context(dir);
        tasks("porelo-uc-shell-1\tExited (143) Less than a second ago\n");
        stateOf("porelo-uc-shell-1");

        assertThat(execute(context, "task", "list")).isZero();

        final String row =
                out.toString()
                        .lines()
                        .filter(line -> line.startsWith("shell-1"))
                        .findFirst()
                        .orElseThrow();
        assertThat(row).contains("Exited (143)").doesNotContain("Less than");
        // The helper count still starts where the header says it does.
        assertThat(row.indexOf("0"))
                .isEqualTo(out.toString().lines().findFirst().orElseThrow().indexOf("HELPERS"));
    }

    @Test
    void namesAContainerLikeATaskThatItDoesNotListInsteadOfSayingThereAreNone(@TempDir Path dir)
            throws IOException {

        // Made before Porelo recorded a container's id: it is not a task Porelo acts on, but saying
        // "No tasks" hid that a stopped container with a task's record was there, and a prune
        // removed its work unseen.
        tasks("porelo-uc-shell-1\tExited (0) 5 days ago\n");
        final PoreloContext context = context(dir).recognizingTasks();
        Files.delete(stateOf("porelo-uc-shell-1").resolve(Sidecar.RECORDED_ID));

        assertThat(execute(context, "task", "list")).isZero();
        assertThat(out.toString())
                .doesNotContain("No tasks.")
                .contains("not listed")
                .contains("porelo-uc-shell-1")
                .contains("no container id");
    }

    @Test
    void saysSoWhenThereAreNoTasks(@TempDir Path dir) {

        tasks("");

        assertThat(execute(context(dir), "task", "list")).isZero();
        assertThat(out.toString()).contains("No tasks.");
    }

    @Test
    void aTaskOfProjectPoreloUnderItsNewNameIsListedStoppedAndRemoved(@TempDir Path dir)
            throws IOException {
        // Taken for no task by its beginning, porelo_pi ran on unlisted, and stop and remove
        // refused it as somebody else's container.
        final PoreloContext context = context(dir);
        final String id = "c0ffeec0ffee";
        TaskIdentityFixture.running(context.paths(), "porelo_pi", "porelo", "pi", id);
        tasks(
                "porelo_pi\tUp 4 minutes\t1700000000\t0\tporelo\tguarded\tporelo\t\t"
                        + id
                        + "\tpi\n");

        assertThat(execute(context, "task", "list")).as("%s", err).isZero();
        assertThat(out.toString())
                .as("listed by its own task, beside its project")
                .doesNotContain("No tasks.")
                .contains("pi ")
                .contains("porelo");

        assertThat(execute(context, "task", "stop", "porelo_pi")).as("%s", err).isZero();
        assertThat(runner.lines())
                .as("stopped by the id its identity records")
                .anyMatch(line -> line.startsWith("podman stop") && line.endsWith(id));

        tasks(
                "porelo_pi\tExited (0) 1 minute ago\t1700000000\t0\tporelo\tguarded\tporelo\t\t"
                        + id
                        + "\tpi\n");
        UnhandedWork.note(
                context.paths().tasks().containerState("porelo_pi"),
                new UnhandedWork.Held(true, 0, 0, null));
        assertThat(execute(context, "task", "remove", "porelo_pi")).as("%s", err).isZero();
        assertThat(runner.lines()).anyMatch(line -> line.startsWith("podman rm"));
    }

    @Test
    void stoppingReapsTheHelpersAndSaysHowMany(@TempDir Path dir) throws Exception {

        final PoreloContext context = context(dir);
        tasks("porelo-uc-shell-1\tUp 4 minutes\n");
        final Path state = stateOf("porelo-uc-shell-1");
        final Process helper = new ProcessBuilder("sleep", "120").start();
        // Recorded the way a helper records itself - id AND start time. A bare number is refused
        // now, because an id alone can belong to anything by the time somebody reads the file.
        org.fuin.porelo.wire.HelperPid.record(state.resolve("vault.pid"), helper.toHandle());

        assertThat(execute(context, "task", "stop", "porelo-uc-shell-1")).isZero();

        assertThat(helper.waitFor(10, TimeUnit.SECONDS)).isTrue();
        assertThat(out.toString()).contains("helpers   1 of 1 stopped");
        assertThat(state).as("the logs are what an operator reads afterwards").exists();
    }

    @Test
    void stoppingEndsItsPoreloMcpAndClosesBothItsSockets(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        final java.util.List<String> closed = new java.util.ArrayList<>();
        final McpDaemonSockets.Opener before =
                McpDaemonSockets.install(
                        new McpDaemonSockets.Opener() {
                            @Override
                            public Optional<Path> open(String task, String project) {
                                return Optional.of(dir.resolve("daemon.sock"));
                            }

                            @Override
                            public void close(String task) {
                                closed.add(task);
                            }
                        });
        mcpStandIn(dir);
        try {
            tasks("porelo-uc-shell-1\tUp 4 minutes\n");
            final Path state = stateOf("porelo-uc-shell-1");
            final McpWiring.Endpoint endpoint =
                    McpWiring.open(
                                    context,
                                    "porelo-uc-shell-1",
                                    "uc",
                                    org.fuin.porelo.gate.review.TaskParts.ownWork())
                            .orElseThrow();
            McpWiring.start(context, endpoint);
            // What porelo-mcp binds, which the stand-in does not.
            Files.writeString(endpoint.socket(), "");
            final ProcessHandle process =
                    org.fuin.porelo.wire.HelperPid.verified(
                                    state.resolve(McpWiring.HELPER + ".pid"))
                            .orElseThrow();

            assertThat(execute(context, "task", "stop", "porelo-uc-shell-1")).isZero();

            process.onExit().get(10, TimeUnit.SECONDS);
            assertThat(closed).containsExactly("porelo-uc-shell-1");
            assertThat(endpoint.socket()).doesNotExist();
            assertThat(McpWiring.statusLine(context, "porelo-uc-shell-1")).isEqualTo("stopped");
        } finally {
            McpDaemonSockets.install(before);
            System.clearProperty(McpWiring.BINARY_PROPERTY);
        }
    }

    @Test
    void stoppingKeepsTheContainerSoTheTaskCanBeStartedAgain(@TempDir Path dir) throws IOException {

        // Measured: removing it instead threw away the workspace and made resume impossible, while
        // reporting that the task had been stopped.
        final PoreloContext context = context(dir);
        tasks("porelo-uc-shell-1\tUp 4 minutes\n");
        stateOf("porelo-uc-shell-1");

        assertThat(execute(context, "task", "stop", "porelo-uc-shell-1")).isZero();

        assertThat(runner.lines())
                .anyMatch(line -> line.startsWith("podman stop") && line.endsWith("c0ffeec0ffee"));
        assertThat(runner.lines())
                .as("removing it would destroy the workspace")
                .noneMatch(line -> line.startsWith("podman rm"));
        assertThat(out.toString()).contains("porelo task start");
    }

    @Test
    void removeTakesTheContainerWithIt(@TempDir Path dir) throws IOException {

        final PoreloContext context = context(dir);
        tasks("porelo-uc-shell-1\tExited (0) 1 minute ago\n");
        UnhandedWork.note(stateOf("porelo-uc-shell-1"), new UnhandedWork.Held(true, 0, 0, null));

        assertThat(execute(context, "task", "remove", "porelo-uc-shell-1")).isZero();

        assertThat(runner.lines()).anyMatch(line -> line.startsWith("podman rm"));
    }

    @Test
    void removingATaskRetainsItsUsageWithoutGivingItToTheNextTask(@TempDir Path dir)
            throws IOException {
        final PoreloContext context = context(dir);
        final String task = "porelo-uc-shell-1";
        tasks(task + "\tExited (0) 1 minute ago\n");
        UnhandedWork.note(stateOf(task), new UnhandedWork.Held(true, 0, 0, null));
        final Path usage = context.paths().tasks().usageRecord(task);
        Files.createDirectories(usage.getParent());
        // A synthetic broker record catches deletion or accidental reuse of billable history.
        Files.writeString(
                usage,
                """
                {"time":"2026-01-01T22:30:00Z","agent":"test-worker","model_answered":"model-a","input":7,"output":null}
                """);
        assertThat(execute(context, "task", "remove", task))
                .as("the stopped task can be removed")
                .isZero();
        assertThat(Files.exists(usage))
                .as("the old record cannot be inherited by a new task")
                .isFalse();
        assertThat(new TaskUsage(context).read(task).totals().requests())
                .as("removed usage is still read")
                .isEqualTo(1);
    }

    @Test
    void stoppingATaskThatHasAlreadyGoneIsNotAnError(@TempDir Path dir) {

        runner.answering("ps", "");

        assertThat(execute(context(dir), "task", "stop", "porelo-uc-shell-404")).isZero();
        assertThat(out.toString()).contains("nothing to stop");
    }

    @ParameterizedTest
    @CsvSource({"stop,false", "stop,true", "remove,false", "remove,true"})
    void anAbsentTaskIsHarmlessEvenWhenAskedTwice(
            String verb, boolean recognizing, @TempDir Path dir) {
        // Retrying cleanup must neither fail a script nor act on an unrecorded container name.
        final PoreloContext context = recognizing ? context(dir).recognizingTasks() : context(dir);
        tasks("");

        assertThat(execute(context, "task", verb, "porelo-uc-shell-404")).isZero();
        assertThat(execute(context, "task", verb, "porelo-uc-shell-404")).isZero();
        assertThat(out.toString()).contains("nothing to " + verb);
        assertThat(runner.lines()).allMatch(line -> line.startsWith("podman ps"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"status", "logs", "attach", "stop"})
    void aNameThatIsNotATaskIsRefusedAsNotATask(String verb, @TempDir Path dir) {
        // task-commands.feature: a name no task has, not shaped as one, is "not a task", never a
        // lookup's code word; nothing is acted on.
        tasks("");

        assertThat(execute(context(dir), "task", verb, "somebody-elses-container")).isNotZero();
        assertThat(err.toString())
                .contains("not a task")
                .doesNotContain("MISSING")
                .doesNotContain("cannot resolve");
        assertThat(runner.lines())
                .noneMatch(line -> line.startsWith("podman rm") || line.startsWith("podman stop"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"stop", "remove", "attach"})
    void aMatchingContainerWithoutARecordStillRefusesAnAction(String verb, @TempDir Path dir) {
        // A container with a task's name and labels must not be adopted by a cleanup or attach.
        tasks("porelo-uc-shell-1\tUp 4 minutes\t\t\tuc\tguarded\tuc\t\n");

        assertThat(execute(context(dir), "task", verb, "porelo-uc-shell-1"))
                .isEqualTo(TaskTarget.NONE);
        assertThat(err.toString()).contains("its container has no identity record");
        assertThat(runner.lines()).allMatch(line -> line.startsWith("podman ps"));
    }

    @Test
    void refusesAContainerPoreloDidNotCreate(@TempDir Path dir) {

        // This command removes containers and kills processes; a foreign name is not guessed at.
        assertThat(execute(context(dir), "task", "stop", "somebody-elses-database")).isEqualTo(64);
        assertThat(err.toString()).contains("is not a task Porelo created");
        // Listing Porelo's own tasks to offer them is reading, not touching. What must not happen
        // is this command doing anything TO the machine on a name that is not Porelo's.
        assertThat(runner.lines()).allMatch(line -> line.startsWith("podman ps"));
    }

    @Test
    void resumingStartsTheContainerAndItsRecordedHelpers(@TempDir Path dir) throws Exception {

        final PoreloContext context = context(dir);
        stoppedTask(context);
        runner.answering("{{.State.Pid}}", RUNNING + " a1b2c3d4e5f6");
        runner.answering("container inspect", RUNNING);
        final Path state = stateOf("porelo-uc-shell-1");
        new TaskHelpers(
                        java.util.List.of(
                                new TaskHelpers.Helper(
                                        "vault",
                                        brokering(
                                                state,
                                                java.util.List.of(
                                                        "/bin/sh",
                                                        "-c",
                                                        writesItsPid(state, "vault"),
                                                        "--token-file",
                                                        "x")),
                                        java.util.Map.of(),
                                        TaskHelpers.BEFORE),
                                new TaskHelpers.Helper(
                                        "watcher",
                                        comesUp(
                                                state,
                                                "watcher",
                                                "--pid",
                                                "1",
                                                "--pid-started",
                                                STARTED),
                                        java.util.Map.of(),
                                        TaskHelpers.AFTER)))
                .writeTo(state);

        assertThat(resume(context, "porelo-uc-shell-1")).isZero();
        assertThat(out.toString())
                .contains("started   porelo-uc-shell-1")
                .contains("helpers   3 of 3 started")
                // Resume starts the task; it does not put anybody inside it. Somebody told to "go
                // back in" who got their own prompt back read that as broken, so the next command
                // is printed rather than assumed known.
                .contains("attach    porelo task attach porelo-uc-shell-1");
        assertThat(runner.lines()).anyMatch(line -> line.contains("start porelo-uc-shell-1"));
    }

    @Test
    void resumingATaskWithAGateBringsItsRepositoryUpToItsSource(@TempDir Path dir)
            throws Exception {

        // What the checkout gained while the task was down reached it only when another task
        // started.
        final PoreloContext machine = context(dir);
        final Path checkout = Files.createDirectories(dir.resolve("app"));
        final org.fuin.porelo.core.process.ProcessCommandRunner git =
                new org.fuin.porelo.core.process.ProcessCommandRunner();
        // The gate runs Git through the context; only the container runtime is fake here.
        final PoreloContext context =
                new PoreloContext(
                                command ->
                                        command.program().equals("git")
                                                ? git.run(command)
                                                : machine.runner().run(command),
                                machine.paths(),
                                machine.exec())
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN)
                        .withEnforcement(org.fuin.porelo.app.testsupport.RulesLoadedAsPrepared::of);
        final java.util.function.Consumer<String[]> inCheckout =
                arguments -> {
                    final java.util.List<String> all =
                            new java.util.ArrayList<>(
                                    java.util.List.of(
                                            "git",
                                            "-C",
                                            checkout.toString(),
                                            "-c",
                                            "user.email=t@example.com",
                                            "-c",
                                            "user.name=T"));
                    all.addAll(java.util.List.of(arguments));
                    git.runOrFail(org.fuin.porelo.core.process.Command.of(all));
                };
        inCheckout.accept(new String[] {"init", "-q", "-b", "main"});
        Files.writeString(checkout.resolve("a.txt"), "a\n");
        inCheckout.accept(new String[] {"add", "."});
        inCheckout.accept(new String[] {"commit", "-q", "-m", "a"});
        new DefaultProject(context).add(checkout.toString(), "app", checkout.toString(), "");
        final org.fuin.porelo.core.project.Project project =
                GateSupport.byName(context, DefaultProject.NAME);
        final org.fuin.porelo.gate.GitGate gate =
                GateSupport.gate(context, project, project.repository("app"), null, null);
        gate.initialize();
        Files.writeString(checkout.resolve("b.txt"), "b\n");
        inCheckout.accept(new String[] {"add", "."});
        inCheckout.accept(new String[] {"commit", "-q", "-m", "b, while the task was down"});
        final String moved =
                git.runOrFail(
                                org.fuin.porelo.core.process.Command.of(
                                        "git", "-C", checkout.toString(), "rev-parse", "HEAD"))
                        .standardOutput()
                        .strip();
        runner.answering("{{.State.Pid}}", RUNNING + " a1b2c3d4e5f6");
        runner.answering("container inspect", RUNNING);
        tasks(
                "porelo-default-app-1\tExited (143)\t1700000000\t1700000100\tdefault\tguarded\tapp\n");
        final Path state = stateOf("porelo-default-app-1", "default");
        // What a gated start records: the gate's address and port, and the host's address.
        Files.writeString(
                state.resolve(org.fuin.porelo.app.taskstate.TaskRunner.HOST_ADDRESS_FILE),
                "127.0.0.1\n");
        new TaskHelpers(
                        java.util.List.of(
                                new TaskHelpers.Helper(
                                        "gate",
                                        java.util.List.of(
                                                "/bin/sh",
                                                "-c",
                                                writesItsPid(state, "gate"),
                                                "gate",
                                                "--address",
                                                "127.0.0.1",
                                                "--port",
                                                "9418"),
                                        java.util.Map.of(),
                                        TaskHelpers.BEFORE)))
                .writeTo(state);

        resume(context, "porelo-default-app-1");

        assertThat(gate.branches()).as(out + "\n" + err).containsEntry("main", moved);
        assertThat(out.toString())
                .as("said, as 'task refresh' says it")
                .contains("source    moved main -> " + moved.substring(0, 12));
    }

    @Test
    void aResumeStartsItsPoreloMcpAgainOnAnOpenedSocketWithItsKeptKey(@TempDir Path dir)
            throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(
                org.fuin.porelo.vault.KernelKeyring.available(), "no kernel keyring here");
        final PoreloContext context = context(dir);
        stoppedTask(context);
        final char[] passphrase = "correct horse battery staple".toCharArray();
        final org.fuin.porelo.vault.KernelKeyring keyring =
                new org.fuin.porelo.vault.KernelKeyring(context.paths().vault().vaultKeyringKey());
        final Path daemonSocket = dir.resolve("daemon-again.sock");
        final McpDaemonSockets.Opener before =
                McpDaemonSockets.install(opening(Optional.of(daemonSocket)));
        final Path stand = mcpStandIn(dir);
        try {
            Files.createDirectories(context.vault().path().getParent());
            context.vault()
                    .write(
                            java.util.Map.of(
                                    TaskSecrets.mcpKeyEntry("porelo-uc-shell-1"),
                                    org.fuin.porelo.vault.VaultEntry.of("d".repeat(64))),
                            passphrase);
            keyring.store(passphrase);
            runner.answering("{{.State.Pid}}", RUNNING + " a1b2c3d4e5f6");
            runner.answering("container inspect", RUNNING);
            final Path state = stateOf("porelo-uc-shell-1");
            // The recorded command is not what runs: its daemon socket was the last run's.
            new TaskHelpers(
                            java.util.List.of(
                                    new TaskHelpers.Helper(
                                            McpWiring.HELPER,
                                            java.util.List.of("/bin/false"),
                                            java.util.Map.of(),
                                            TaskHelpers.AFTER)))
                    .writeTo(state);

            resume(context, "porelo-uc-shell-1");

            assertThat(Files.readAllLines(stand.resolveSibling("args")))
                    .as(out + "\n" + err)
                    .contains("porelo-uc-shell-1", daemonSocket.toString());
            assertThat(Files.readString(stand.resolveSibling("token")))
                    .isEqualTo("d".repeat(64) + "\n");
            assertThat(McpWiring.statusLine(context, "porelo-uc-shell-1")).startsWith("running");
        } finally {
            McpWiring.stop(context, "porelo-uc-shell-1");
            McpDaemonSockets.install(before);
            System.clearProperty(McpWiring.BINARY_PROPERTY);
            keyring.forget();
        }
    }

    @Test
    void aResumeWhoseMcpKeyCannotBeReadSaysSoAndStartsNoMcp(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        stoppedTask(context);
        final McpDaemonSockets.Opener before =
                McpDaemonSockets.install(opening(Optional.of(dir.resolve("daemon.sock"))));
        final Path stand = mcpStandIn(dir);
        try {
            runner.answering("{{.State.Pid}}", RUNNING + " a1b2c3d4e5f6");
            runner.answering("container inspect", RUNNING);
            new TaskHelpers(
                            java.util.List.of(
                                    new TaskHelpers.Helper(
                                            McpWiring.HELPER,
                                            java.util.List.of("/bin/true"),
                                            java.util.Map.of(),
                                            TaskHelpers.AFTER)))
                    .writeTo(stateOf("porelo-uc-shell-1"));

            resume(context, "porelo-uc-shell-1");

            assertThat(out + "\n" + err).contains("its key is not in the vault");
            assertThat(stand.resolveSibling("args")).doesNotExist();
        } finally {
            McpDaemonSockets.install(before);
            System.clearProperty(McpWiring.BINARY_PROPERTY);
        }
    }

    private static McpDaemonSockets.Opener opening(Optional<Path> answer) {
        return new McpDaemonSockets.Opener() {
            @Override
            public Optional<Path> open(String task, String project) {
                return answer;
            }

            @Override
            public void close(String task) {
                // Nothing to close in a test.
            }
        };
    }

    /** A porelo-mcp that writes down what it was given, says ready and runs until stopped. */
    private static Path mcpStandIn(Path dir) throws IOException {
        final Path binary = dir.resolve("mcp-bin/porelo-mcp");
        Files.createDirectories(binary.getParent());
        Files.writeString(
                binary,
                "#!/bin/bash\n"
                        + "printf '%s\\n' \"$@\" > '"
                        + binary.resolveSibling("args")
                        + "'\n"
                        + "IFS= read -r line; printf '%s\\n' \"$line\" > '"
                        + binary.resolveSibling("token")
                        + "'\n"
                        + "trap 'exit 0' TERM; echo ready; sleep 30 & wait $!\n");
        Files.setPosixFilePermissions(
                binary, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        System.setProperty(McpWiring.BINARY_PROPERTY, binary.toString());
        return binary;
    }

    @Test
    void aResumeWhoseHelperNeverComesUpFailsAndStopsIt(@TempDir Path dir) throws Exception {

        // Counted as started once its process was, a gate that never came up left the resume
        // answering 0 for a task with no gate, and running where no pid file named it.
        final PoreloContext context =
                context(dir).withLimits(org.fuin.porelo.wire.LimitFactors.parse("machines=0.2"));
        stoppedTask(context);
        runner.answering("{{.State.Pid}}", RUNNING + " a1b2c3d4e5f6");
        runner.answering("container inspect", RUNNING);
        final Path state = stateOf("porelo-uc-shell-1");
        final Path silent = HelperStandIn.write(root.resolve("helpers"), false);
        new TaskHelpers(
                        java.util.List.of(
                                new TaskHelpers.Helper(
                                        "watcher",
                                        comesUp(
                                                state,
                                                "watcher",
                                                "--pid",
                                                "1",
                                                "--pid-started",
                                                STARTED),
                                        java.util.Map.of(),
                                        TaskHelpers.AFTER),
                                new TaskHelpers.Helper(
                                        "gate",
                                        java.util.List.of(
                                                silent.toString(),
                                                "--pid-file",
                                                state.resolve("gate.pid").toString()),
                                        java.util.Map.of(),
                                        TaskHelpers.AFTER)))
                .writeTo(state);

        assertThat(resume(context, "porelo-uc-shell-1"))
                .as("a helper that did not come up fails the resume: %s", out)
                .isEqualTo(70);
        assertThat(err.toString()).as("and says which").contains("the gate did not come up");
        assertThat(HelperStandIn.started(root.resolve("helpers")))
                .as("both were started")
                .isEqualTo(2);
        assertThat(HelperStandIn.running(root.resolve("helpers")))
                .as(
                        "and a resume that failed leaves none of them running, the one that came up"
                                + " either")
                .isZero();
        assertThat(org.fuin.porelo.wire.HelperPid.verified(state.resolve("watcher.pid")))
                .as("the watcher among them")
                .isEmpty();
        assertThat(runner.lines())
                .as("and the container it started is stopped again: %s", runner.lines())
                .anyMatch(line -> line.startsWith("podman stop"));
    }

    @Test
    void aResumeWhoseContainerStartIsRefusedEndsTheHelpersItStartedForIt(@TempDir Path dir)
            throws Exception {

        // Thrown past the rollback, a refused container start answered 70 while the broker
        // started for it ran on, and no poststop hook ever came to reap it.
        final PoreloContext context = context(dir);
        stoppedTask(context);
        runner.answering("{{.State.Pid}}", RUNNING + " a1b2c3d4e5f6");
        runner.answering("container inspect", RUNNING);
        runner.failing("podman start", 125, "Error: the hook refused the start");
        final Path state = stateOf("porelo-uc-shell-1");
        new TaskHelpers(
                        java.util.List.of(
                                new TaskHelpers.Helper(
                                        "vault",
                                        brokering(state, comesUp(state, "vault")),
                                        java.util.Map.of(),
                                        TaskHelpers.BEFORE)))
                .writeTo(state);

        int code;
        try {
            code = resume(context, "porelo-uc-shell-1");
        } catch (RuntimeException ex) {
            // What the command's handler answers 70 for.
            code = 70;
        }

        assertThat(code).as("the resume fails: %s", out).isEqualTo(70);
        assertThat(HelperStandIn.started(root.resolve("helpers")))
                .as("its broker came up first")
                .isEqualTo(1);
        assertThat(HelperStandIn.running(root.resolve("helpers")))
                .as("and is not left running")
                .isZero();
    }

    @Test
    void aResumeWhoseContainerCannotBeStoppedAgainDoesNotSayNothingRuns(@TempDir Path dir)
            throws Exception {

        // Its stop's failure dropped, a rollback whose 'podman stop' answered 125 still said
        // nothing of the task was left running, while its container was.
        final PoreloContext context =
                context(dir).withLimits(org.fuin.porelo.wire.LimitFactors.parse("machines=0.2"));
        stoppedTask(context);
        runner.answering("{{.State.Pid}}", RUNNING + " a1b2c3d4e5f6");
        runner.answering("container inspect", RUNNING);
        runner.failing("podman stop", 125, "Error: the container did not stop");
        final Path state = stateOf("porelo-uc-shell-1");
        final Path silent = HelperStandIn.write(root.resolve("helpers"), false);
        new TaskHelpers(
                        java.util.List.of(
                                new TaskHelpers.Helper(
                                        "gate",
                                        java.util.List.of(
                                                silent.toString(),
                                                "--pid-file",
                                                state.resolve("gate.pid").toString()),
                                        java.util.Map.of(),
                                        TaskHelpers.AFTER)))
                .writeTo(state);

        assertThat(resume(context, "porelo-uc-shell-1"))
                .as("the resume fails: %s", out)
                .isEqualTo(70);
        assertThat(err.toString())
                .as("and says its container may still run")
                .doesNotContain("nothing of it left running")
                .contains("porelo-uc-shell-1 could not be stopped");
    }

    @Test
    void aResumeThatFailsKillsAHelperThatWasUpAndIgnoresTheSignal(@TempDir Path dir)
            throws Exception {

        // Only asked to go, a watcher still running from before ignored SIGTERM and outlived a
        // resume that failed for another helper.
        final PoreloContext context =
                context(dir).withLimits(org.fuin.porelo.wire.LimitFactors.parse("machines=0.2"));
        stoppedTask(context);
        runner.answering("{{.State.Pid}}", RUNNING + " a1b2c3d4e5f6");
        runner.answering("container inspect", RUNNING);
        final Path state = stateOf("porelo-uc-shell-1");
        final Path helpers = root.resolve("helpers");
        final Path silent = HelperStandIn.write(helpers, false);
        final Path stubborn = helpers.resolve("stubborn-stand-in");
        Files.writeString(
                stubborn,
                "#!/bin/sh\ntrap '' TERM\n"
                        + HelperStandIn.lines(HelperStandIn.registry(helpers), true));
        Files.setPosixFilePermissions(
                stubborn, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        final Process running =
                new ProcessBuilder(
                                stubborn.toString(),
                                "--pid-file",
                                state.resolve("watcher.pid").toString())
                        .start();
        try {
            final long deadline =
                    org.fuin.porelo.wire.HelperPid.deadline(java.time.Duration.ofSeconds(10));
            assertThat(
                            org.fuin.porelo.wire.HelperPid.await(
                                    state.resolve("watcher.pid"),
                                    deadline,
                                    org.fuin.porelo.wire.LimitFactors.DEFAULT))
                    .as("the watcher is up before the resume")
                    .isPresent();
            new TaskHelpers(
                            java.util.List.of(
                                    new TaskHelpers.Helper(
                                            "watcher",
                                            comesUp(
                                                    state,
                                                    "watcher",
                                                    "--pid",
                                                    "1",
                                                    "--pid-started",
                                                    STARTED),
                                            java.util.Map.of(),
                                            TaskHelpers.AFTER),
                                    new TaskHelpers.Helper(
                                            "gate",
                                            java.util.List.of(
                                                    silent.toString(),
                                                    "--pid-file",
                                                    state.resolve("gate.pid").toString()),
                                            java.util.Map.of(),
                                            TaskHelpers.AFTER)))
                    .writeTo(state);

            assertThat(resume(context, "porelo-uc-shell-1"))
                    .as("the gate never came up: %s", out)
                    .isEqualTo(70);
            assertThat(running.isAlive())
                    .as("and the watcher that was up, though it ignores SIGTERM, is ended")
                    .isFalse();
        } finally {
            running.destroyForcibly();
        }
    }

    @Test
    void aResumeWhoseSocketHelperNeverComesUpStartsNoContainer(@TempDir Path dir) throws Exception {

        // The container was started whatever came of its broker, and a resume that answered 70
        // left it running with no credential behind its socket.
        final PoreloContext context =
                context(dir).withLimits(org.fuin.porelo.wire.LimitFactors.parse("machines=0.2"));
        stoppedTask(context);
        runner.answering("{{.State.Pid}}", RUNNING + " a1b2c3d4e5f6");
        runner.answering("container inspect", RUNNING);
        final Path state = stateOf("porelo-uc-shell-1");
        final Path silent = HelperStandIn.write(root.resolve("helpers"), false);
        new TaskHelpers(
                        java.util.List.of(
                                new TaskHelpers.Helper(
                                        "gate",
                                        comesUp(state, "gate"),
                                        java.util.Map.of(),
                                        TaskHelpers.BEFORE),
                                new TaskHelpers.Helper(
                                        "vault",
                                        brokering(
                                                state,
                                                java.util.List.of(
                                                        silent.toString(),
                                                        "--pid-file",
                                                        state.resolve("vault.pid").toString())),
                                        java.util.Map.of(),
                                        TaskHelpers.BEFORE),
                                new TaskHelpers.Helper(
                                        "watcher",
                                        comesUp(
                                                state,
                                                "watcher",
                                                "--pid",
                                                "1",
                                                "--pid-started",
                                                STARTED),
                                        java.util.Map.of(),
                                        TaskHelpers.AFTER)))
                .writeTo(state);

        assertThat(resume(context, "porelo-uc-shell-1"))
                .as("a helper that did not come up fails the resume: %s", out)
                .isEqualTo(70);
        assertThat(err.toString()).as("and says which").contains("the vault did not come up");
        assertThat(runner.lines())
                .as("its container is not started without it: %s", runner.lines())
                .noneMatch(line -> line.startsWith("podman start"));
        assertThat(HelperStandIn.running(root.resolve("helpers")))
                .as("and nothing the resume started still runs")
                .isZero();
    }

    @Test
    void aBrokerStartsBeforeTheContainer(@TempDir Path dir) throws Exception {

        // A bind mount is bound to the file that exists when the container starts. Measured: with
        // the container first, it held the previous run's deleted socket and every request through
        // it went nowhere, while the same request from the host was answered.
        final PoreloContext context = context(dir);
        stoppedTask(context);
        runner.answering("{{.State.Pid}}", RUNNING + " a1b2c3d4e5f6");
        runner.answering("container inspect", RUNNING);
        final Path state = stateOf("porelo-uc-shell-1");
        final Path order = dir.resolve("order.txt");
        new TaskHelpers(
                        java.util.List.of(
                                new TaskHelpers.Helper(
                                        "vault",
                                        brokering(
                                                state,
                                                java.util.List.of(
                                                        "/bin/sh",
                                                        "-c",
                                                        "echo vault >> "
                                                                + order
                                                                + "; "
                                                                + writesItsPid(state, "vault"))),
                                        java.util.Map.of(),
                                        TaskHelpers.BEFORE)))
                .writeTo(state);

        resume(context, "porelo-uc-shell-1");

        final int podmanStart =
                runner.lines()
                        .indexOf(
                                runner.lines().stream()
                                        .filter(line -> line.startsWith("podman start"))
                                        .findFirst()
                                        .orElseThrow());
        assertThat(podmanStart).isNotNegative();
        for (int i = 0; i < 50 && (!Files.exists(order) || Files.size(order) == 0); i++) {
            Thread.sleep(100);
        }
        assertThat(Files.readString(order)).contains("vault");
    }

    /** Gives project uc a room on a transport that shows a task's name, and opens the vault. */
    private PoreloContext roomContext(Path dir) throws IOException {
        final char[] passphrase = "test-passphrase".toCharArray();
        final PoreloContext context = context(dir).asking(shown -> passphrase.clone());
        Files.createDirectories(context.vault().path().getParent());
        context.vault().write(java.util.Map.of(), passphrase.clone());
        context.openerAsking(false, new PrintWriter(new StringWriter()));
        final Path adapters =
                TransportDirectory.of(context.paths().messaging()).locations().getFirst();
        Files.createDirectories(adapters);
        final Path adapter = org.fuin.porelo.testing.Adapters.file(adapters, "room");
        Files.writeString(adapter, TransportFixture.standIn(adapter) + "");
        adapter.toFile().setExecutable(true);
        runner.answering(
                "describe",
                "{"
                        + TransportFixture.SERVICES
                        + "\"scheme\":\"room\",\"display\":true,"
                        + "\"conversations\":true,\"lifecycle\":[\"setup\",\"enroll\",\"retire\"]}");
        runner.answering(
                " setup ", "{\"conversation\":\"!room\",\"reaches\":[\"127.0.0.1:18008\"]}");
        runner.answering(" enroll ", "{\"secrets\":{\"TASK\":\"t-1\"}}");
        final Path file = dir.resolve("project.yml");
        Files.writeString(
                file,
                "project:\n  name: uc\n  security_class: guarded\nimage:\n  from: ubuntu:24.04\n"
                        + "mail:\n  transports:\n    room: {}\n"
                        + "  peers:\n    reviewer: { address: 'room:', trust: vouched }\n");
        new ProjectRegistry(context.paths().projects().projectRegistry()).remember("uc", file);
        return context;
    }

    private void recordAgent(Path state, String agent) throws IOException {
        // Its start named a conversation, which the resume takes it back into.
        new org.fuin.porelo.wire.TaskProfile(
                        org.fuin.porelo.wire.TaskProfile.VERSION,
                        agent,
                        org.fuin.porelo.wire.TaskMode.AGENT,
                        null,
                        null,
                        "2026-11-09T00:00:00Z",
                        "deny",
                        null,
                        null,
                        null,
                        null,
                        0,
                        null,
                        "",
                        null,
                        null,
                        null,
                        null,
                        null,
                        false,
                        false,
                        "plan-1")
                .writeTo(state);
    }

    private java.util.List<java.util.List<String>> enrolls() {
        return runner.invocations().stream()
                .map(org.fuin.porelo.core.process.Command::arguments)
                .filter(arguments -> arguments.contains("enroll"))
                .toList();
    }

    @Test
    void aResumedTaskTheRoomHoldsNoNameForIsEnrolledUnderItsOwnName(@TempDir Path dir)
            throws Exception {
        // Resumed outside its room, a task from before names were kept answers to no head.
        final PoreloContext context = roomContext(dir);
        runner.answering("{{.State.Pid}}", RUNNING + " a1b2c3d4e5f6");
        runner.answering("container inspect", RUNNING);
        tasks("porelo-uc-shell-1\tExited (0)\t\t\tuc\tguarded\tuc\t\n");
        recordAgent(stateOf("porelo-uc-shell-1"), "preview");

        assertThat(resume(context, "porelo-uc-shell-1")).as(err.toString()).isZero();

        assertThat(enrolls())
                .as("enrolled once on its way back: %s", err)
                .singleElement()
                .satisfies(
                        arguments ->
                                assertThat(arguments)
                                        .as("under its own name, not its agent's")
                                        .containsSubsequence("--display", "Agent Shell-1"));
    }

    @Test
    void aResumedTaskThatReadsAnotherTasksWorkIsInNoConversation(@TempDir Path dir)
            throws Exception {
        // Taken into the room on its way back, a task reading another task's work could hand
        // what it read to everyone in it.
        final PoreloContext context = roomContext(dir);
        runner.answering("{{.State.Pid}}", RUNNING + " a1b2c3d4e5f6");
        runner.answering("container inspect", RUNNING);
        tasks("porelo-uc-shell-1\tExited (0)\t\t\tuc\tguarded\tuc\t\n");
        final Path state = stateOf("porelo-uc-shell-1");
        recordAgent(state, "preview");
        RunPlace.recordParts(
                state,
                org.fuin.porelo.gate.review.TaskParts.anothersWork(
                        java.util.List.of(org.fuin.porelo.gate.review.Right.REPLY)));

        assertThat(resume(context, "porelo-uc-shell-1")).as(err.toString()).isZero();

        assertThat(runner.lines())
                .as("neither set up nor enrolled: %s", err)
                .noneMatch(line -> line.contains(" setup ") || line.contains(" enroll "));
    }

    @Test
    void aResumedTaskThatHoldsItsNameInTheRoomAsksNoTransport(@TempDir Path dir) throws Exception {
        // Every resume asking the transport would make a stopped room hold up every resume.
        final PoreloContext context = roomContext(dir);
        runner.answering("{{.State.Pid}}", RUNNING + " a1b2c3d4e5f6");
        runner.answering("container inspect", RUNNING);
        tasks("porelo-uc-shell-1\tExited (0)\t\t\tuc\tguarded\tuc\t\n");
        recordAgent(stateOf("porelo-uc-shell-1"), "preview");
        final Path held =
                context.paths().xdg().state().resolve("transport/room/displays/uc/plan-1.json");
        Files.createDirectories(held.getParent());
        Files.writeString(held, "{\"porelo-uc-shell-1\":\"Agent Shell-1\"}");

        assertThat(resume(context, "porelo-uc-shell-1")).as(err.toString()).isZero();

        assertThat(runner.lines())
                .as("neither set up nor enrolled again")
                .noneMatch(line -> line.contains(" setup ") || line.contains(" enroll "));
    }

    @Test
    void aResumedTaskTheRoomStillShowsByItsAgentTakesItsOwnName(@TempDir Path dir)
            throws Exception {
        // Skipped because it holds a name, the task would stay "Agent Preview" through every
        // resume.
        final PoreloContext context = roomContext(dir);
        runner.answering("{{.State.Pid}}", RUNNING + " a1b2c3d4e5f6");
        runner.answering("container inspect", RUNNING);
        tasks("porelo-uc-shell-1\tExited (0)\t\t\tuc\tguarded\tuc\t\n");
        recordAgent(stateOf("porelo-uc-shell-1"), "preview");
        final Path held =
                context.paths().xdg().state().resolve("transport/room/displays/uc/plan-1.json");
        Files.createDirectories(held.getParent());
        Files.writeString(held, "{\"porelo-uc-shell-1\":\"Agent Preview\"}");

        assertThat(resume(context, "porelo-uc-shell-1")).as(err.toString()).isZero();

        assertThat(enrolls())
                .as("enrolled again on its way back: %s", err)
                .singleElement()
                .satisfies(
                        arguments ->
                                assertThat(arguments)
                                        .containsSubsequence("--display", "Agent Shell-1"));
    }

    @Test
    void resumingSaysSoWhenTheImageHasBeenRebuilt(@TempDir Path dir) throws IOException {

        // Told, not upgraded: everything installed in the container since it started would be lost
        // if resuming swapped the image, which is the opposite of what resuming is for.
        final PoreloContext context = context(dir);
        stoppedTask(context);
        runner.answering("container inspect --format {{.Id}}", "abc123");
        runner.answering("container inspect --format {{.ImageName}}", "porelo/uc\tsha256:old");
        runner.answering("image inspect", "sha256:new");
        runner.answering("container inspect --format {{.State.Pid}}", RUNNING + " a1b2c3d4e5f6");
        final Path state = stateOf("porelo-uc-shell-1");
        new TaskHelpers(
                        java.util.List.of(
                                new TaskHelpers.Helper(
                                        "watcher",
                                        comesUp(
                                                state,
                                                "watcher",
                                                "--pid",
                                                "1",
                                                "--pid-started",
                                                STARTED),
                                        java.util.Map.of(),
                                        TaskHelpers.AFTER)))
                .writeTo(state);

        resume(context, "porelo-uc-shell-1");

        assertThat(out.toString()).contains("has been rebuilt since this task started");
    }

    @Test
    void resumingSaysNothingWhenTheImageIsUnchanged(@TempDir Path dir) throws IOException {

        final PoreloContext context = context(dir);
        stoppedTask(context);
        runner.answering("container inspect --format {{.Id}}", "abc123");
        runner.answering("container inspect --format {{.ImageName}}", "porelo/uc\tsha256:same");
        runner.answering("image inspect", "sha256:same");
        runner.answering("container inspect --format {{.State.Pid}}", RUNNING + " a1b2c3d4e5f6");
        final Path state = stateOf("porelo-uc-shell-1");
        new TaskHelpers(
                        java.util.List.of(
                                new TaskHelpers.Helper(
                                        "watcher",
                                        comesUp(
                                                state,
                                                "watcher",
                                                "--pid",
                                                "1",
                                                "--pid-started",
                                                STARTED),
                                        java.util.Map.of(),
                                        TaskHelpers.AFTER)))
                .writeTo(state);

        resume(context, "porelo-uc-shell-1");

        // Asserted positively as well: without this the test passes when resume fails early.
        assertThat(out.toString()).contains("started   porelo-uc-shell-1");
        assertThat(out.toString()).doesNotContain("rebuilt");
    }

    @Test
    void resumingATaskThatIsAlreadyUpStartsNothing(@TempDir Path dir) throws Exception {

        // Measured on a real container: two resumes of a running task left two 'shield watch'
        // processes re-parented to init. Each helper of a given name writes the same pid file, so
        // the second one leaves the first named by nothing, and 'task stop' then reported "4 of 4
        // stopped" while they went on running.
        final PoreloContext context = context(dir);
        runner.answering("{{.State.Pid}}", RUNNING + " a1b2c3d4e5f6");
        runner.answering("container inspect", RUNNING);
        tasks("porelo-uc-shell-1\tUp 4 minutes\n");
        final Path state = stateOf("porelo-uc-shell-1");
        new TaskHelpers(
                        java.util.List.of(
                                new TaskHelpers.Helper(
                                        "watcher",
                                        java.util.List.of("sleep", "30"),
                                        java.util.Map.of(),
                                        TaskHelpers.AFTER)))
                .writeTo(state);

        assertThat(resume(context, "porelo-uc-shell-1")).isZero();

        assertThat(out.toString()).contains("already up; nothing to resume");
        assertThat(runner.lines()).noneMatch(line -> line.startsWith("podman start"));
    }

    @Test
    void resumingSomethingThatIsNotThereFails(@TempDir Path dir) throws IOException {

        runner.failing("container inspect", 125, "no such container");

        assertThat(resume(context(dir), "porelo-uc-shell-404")).isEqualTo(69);
        assertThat(err.toString()).contains("no container");
    }

    @Test
    void aResumedProxyKeepsTheTokenTheContainerAlreadyHolds(@TempDir Path dir) throws Exception {

        // The container's environment is fixed when it is created: a freshly minted token would be
        // rejected by the proxy and would read as a bad credential.
        final PoreloContext context = context(dir);
        stoppedTask(context);
        runner.answering("{{.State.Pid}}", RUNNING + " a1b2c3d4e5f6");
        runner.answering("container inspect", RUNNING);
        final Path state = stateOf("porelo-uc-shell-1");
        final Path marker = dir.resolve("argv.txt");
        new TaskHelpers(
                        java.util.List.of(
                                new TaskHelpers.Helper(
                                        "vault",
                                        brokering(
                                                state,
                                                java.util.List.of(
                                                        "/bin/sh",
                                                        "-c",
                                                        "echo \"$@\" > "
                                                                + marker
                                                                + "; "
                                                                + writesItsPid(state, "vault"),
                                                        "sh")),
                                        java.util.Map.of(),
                                        TaskHelpers.BEFORE)))
                .writeTo(state);

        resume(context, "porelo-uc-shell-1");

        // The process is started detached, so wait for the file it writes.
        for (int i = 0; i < 50 && (!Files.exists(marker) || Files.size(marker) == 0); i++) {
            Thread.sleep(100);
        }
        assertThat(Files.readString(marker)).contains("--reuse-token");
    }

    @Test
    void removeRefusesWhenWorkWouldBeLost(@TempDir Path dir) throws IOException {

        // The harm this exists for: removal is a cleanup command, and it used to destroy work that
        // existed nowhere else without saying anything.
        final PoreloContext context = context(dir);
        tasks("porelo-uc-shell-1\tExited (0) 1 minute ago\n");
        UnhandedWork.note(stateOf("porelo-uc-shell-1"), new UnhandedWork.Held(true, 3, 2, null));
        workspaceReports(dir, "3 2");

        assertThat(execute(context, "task", "remove", "porelo-uc-shell-1")).isEqualTo(65);
        assertThat(err.toString())
                .contains("2 commits and 3 changed files")
                .contains("--rescue")
                .contains("--force");
        assertThat(runner.lines()).noneMatch(line -> line.startsWith("podman rm"));
    }

    @Test
    void aStoppedTaskIsNotRemovedOnWhatNobodyCanSee(@TempDir Path dir) throws IOException {

        // The same harm, one command later: nothing can look inside a stopped container, so before
        // this the refusal simply did not apply and the work went quietly.
        final PoreloContext context = context(dir);
        tasks("porelo-uc-shell-1\tExited (0) 2 minutes ago\n");
        stateOf("porelo-uc-shell-1");

        assertThat(execute(context, "task", "remove", "porelo-uc-shell-1")).isEqualTo(65);
        assertThat(err.toString())
                .contains("nothing recorded what it holds")
                .contains("--force discards it unseen");
        assertThat(runner.lines()).noneMatch(line -> line.startsWith("podman rm"));
    }

    @Test
    void aStoppingTaskWritesDownWhatItHolds(@TempDir Path dir) throws IOException {

        // Written on the way down, because that is the last moment anyone can ask.
        final PoreloContext context = context(dir);
        tasks("porelo-uc-shell-1\tUp 4 minutes\n");
        final Path state = stateOf("porelo-uc-shell-1");
        workspaceReports(dir, "3 2");

        assertThat(execute(context, "task", "stop", "porelo-uc-shell-1")).isZero();

        // Through the reader rather than against the bytes: what matters is that a later removal
        // gets the same two numbers back, not how they were spelled on disk.
        final UnhandedWork.Held read = UnhandedWork.read(state);
        assertThat(read.readable()).isTrue();
        assertThat(read.changedFiles()).isEqualTo(3);
        assertThat(read.unpushedCommits()).isEqualTo(2);
        assertThat(read.asOf()).as("a recorded answer says when it was true").isNotNull();
    }

    @Test
    void theNoteIsWhatRefusesToRemoveAStoppedTask(@TempDir Path dir) throws IOException {

        final PoreloContext context = context(dir);
        tasks("porelo-uc-shell-1\tExited (0) 2 minutes ago\n");
        final Path state = stateOf("porelo-uc-shell-1");
        UnhandedWork.note(state, new UnhandedWork.Held(true, 0, 2, null));

        assertThat(execute(context, "task", "remove", "porelo-uc-shell-1")).isEqualTo(65);
        assertThat(err.toString()).contains("it holds 2 commits");
        assertThat(runner.lines()).noneMatch(line -> line.startsWith("podman rm"));
    }

    @Test
    void aTaskThatHeldNothingIsRemovedWithoutFuss(@TempDir Path dir) throws IOException {

        // "This held nothing" and "nobody looked" are different answers, and only the first one
        // makes removal safe without asking.
        final PoreloContext context = context(dir);
        tasks("porelo-uc-shell-1\tExited (0) 2 minutes ago\n");
        UnhandedWork.note(stateOf("porelo-uc-shell-1"), new UnhandedWork.Held(true, 0, 0, null));

        assertThat(execute(context, "task", "remove", "porelo-uc-shell-1")).isZero();
        assertThat(runner.lines()).anyMatch(line -> line.startsWith("podman rm"));
    }

    @Test
    void rescuingAStoppedTaskSaysToStartItFirst(@TempDir Path dir) throws IOException {

        // Rescue pushes from inside the container to the gate, and neither is up.
        final PoreloContext context = context(dir);
        tasks("porelo-uc-shell-1\tExited (0) 2 minutes ago\n");
        UnhandedWork.note(stateOf("porelo-uc-shell-1"), new UnhandedWork.Held(true, 0, 2, null));

        assertThat(execute(context, "task", "remove", "porelo-uc-shell-1", "--rescue"))
                .isEqualTo(70);
        assertThat(err.toString()).contains("porelo task start");
        assertThat(runner.lines()).noneMatch(line -> line.startsWith("podman rm"));
    }

    @Test
    void removingATaskThatIsGoneEntirelyIsStillNotAnError(@TempDir Path dir) {

        final PoreloContext context = context(dir);
        runner.answering("ps", "");

        assertThat(execute(context, "task", "remove", "porelo-uc-shell-1")).isZero();
        assertThat(out.toString()).contains("nothing to remove");
    }

    @Test
    void aRescueThatPushedNothingIsNotARescue(@TempDir Path dir) throws IOException {

        // Measured: a workspace whose repository had no initial commit printed "nothing to push",
        // exited zero, and the container was removed as rescued while the mirror never saw a ref.
        final PoreloContext context = context(dir);
        tasks("porelo-uc-shell-1\tUp 4 minutes\n");
        // Registered before the ref, and matched on the commit message: answers are tried in
        // insertion order, and the push command mentions PORELO_TASK_REF as well.
        runner.answering("agent: uncommitted work", "nothing to push");
        runner.answering("PORELO_TASK_REF", "refs/porelo/incoming/shell");
        stateOf("porelo-uc-shell-1");
        workspaceReports(dir, "3 0");

        assertThat(execute(context, "task", "remove", "porelo-uc-shell-1", "--rescue"))
                .isEqualTo(70);
        assertThat(err.toString()).contains("could not push the work");
        assertThat(runner.lines()).noneMatch(line -> line.startsWith("podman rm"));
    }

    @Test
    void aRescueOfAWorkspaceThatCouldNotBeAskedRemovesNothing(@TempDir Path dir)
            throws IOException {

        // The census failed, so nothing said it held work: --rescue pushed nothing and removed the
        // task, its workspace with it, unrescued and unforced.
        final PoreloContext context = context(dir);
        tasks("porelo-uc-shell-1\tUp 4 minutes\n");
        stateOf("porelo-uc-shell-1");

        assertThat(execute(context, "task", "remove", "porelo-uc-shell-1", "--rescue")).isNotZero();
        assertThat(runner.lines())
                .as("nothing removed")
                .noneMatch(line -> line.startsWith("podman rm"));
    }

    @Test
    void aStopWhoseWorkspaceCouldNotBeAskedLeavesNoNoteOfHoldingNothing(@TempDir Path dir)
            throws IOException {

        // A note of nothing held lets the next removal go without --force; written for a census
        // that failed, it let 'task remove' destroy a workspace nobody had looked into. An older
        // note must not stand in for it.
        final PoreloContext context = context(dir);
        tasks("porelo-uc-shell-1\tUp 4 minutes\n");
        final Path state = stateOf("porelo-uc-shell-1");
        UnhandedWork.note(state, new UnhandedWork.Held(true, 0, 0, null));

        assertThat(execute(context, "task", "stop", "porelo-uc-shell-1")).isZero();

        assertThat(UnhandedWork.read(state).readable())
                .as("what a later removal reads: nobody looked")
                .isFalse();
    }

    @Test
    void forceRemovesItAnyway(@TempDir Path dir) throws IOException {

        final PoreloContext context = context(dir);
        tasks("porelo-uc-shell-1\tExited (0) 1 minute ago\n");
        UnhandedWork.note(stateOf("porelo-uc-shell-1"), new UnhandedWork.Held(true, 0, 0, null));
        workspaceReports(dir, "3 2");

        assertThat(execute(context, "task", "remove", "porelo-uc-shell-1", "--force")).isZero();
        assertThat(runner.lines()).anyMatch(line -> line.startsWith("podman rm"));
    }

    @Test
    void aForcedRemovalThatRacesTheStopsCleanupStillRemovesTheContainer(@TempDir Path dir)
            throws IOException {

        // The stop starts the runtime's own cleanup, which a removal beside it can lose to, and a
        // container on its way out is listed a moment longer: neither is a container left behind.
        final PoreloContext context = context(dir);
        tasks("porelo-uc-shell-1\tExited (0) 1 minute ago\n");
        UnhandedWork.note(stateOf("porelo-uc-shell-1"), new UnhandedWork.Held(true, 0, 0, null));
        runner.refusesRemovals(1, "Error: container porelo-uc-shell-1 is locked");
        runner.listsARemovedContainer(1);

        assertThat(execute(context, "task", "remove", "porelo-uc-shell-1", "--force"))
                .as("%s", err)
                .isZero();
        assertThat(err.toString()).as("nothing reported left").doesNotContain("still exists");
        assertThat(runner.lines().stream().filter(line -> line.startsWith("podman rm ")))
                .as("the refused removal is asked once more")
                .hasSize(2);
    }

    @Test
    void aForcedRemovalOfAContainerThatNeverGoesSaysTheRuntimesReason(@TempDir Path dir)
            throws IOException {

        // The wait is bounded, and what stays is still a failure, in the runtime's own words.
        final PoreloContext context = context(dir);
        tasks("porelo-uc-shell-1\tExited (0) 1 minute ago\n");
        UnhandedWork.note(stateOf("porelo-uc-shell-1"), new UnhandedWork.Held(true, 0, 0, null));
        runner.refusesRemovals(
                Integer.MAX_VALUE,
                "Error: container porelo-uc-shell-1 has dependent containers which must be removed"
                        + " before it");

        final long began = System.nanoTime();
        assertThat(execute(context, "task", "remove", "porelo-uc-shell-1", "--force"))
                .as("a container that stays is a failed removal")
                .isNotZero();
        assertThat(java.time.Duration.ofNanos(System.nanoTime() - began))
                .as("the wait ends")
                .isLessThan(TaskControl.REMOVAL_WAIT.plusSeconds(5));
        assertThat(err.toString())
                .as("why it stayed, as the runtime said it")
                .contains(
                        "still exists: the runtime refused its removal, exit 2: dependent"
                                + " containers");
    }

    @Test
    void aCleanWorkspaceIsNotInTheWay(@TempDir Path dir) throws IOException {

        final PoreloContext context = context(dir);
        tasks("porelo-uc-shell-1\tExited (0) 1 minute ago\n");
        UnhandedWork.note(stateOf("porelo-uc-shell-1"), new UnhandedWork.Held(true, 0, 0, null));
        workspaceReports(dir, "0 0");

        assertThat(execute(context, "task", "remove", "porelo-uc-shell-1")).isZero();
        assertThat(out.toString()).doesNotContain("work      ");
    }

    @Test
    void saysWhatARemovalDestroysInsideTheContainer(@TempDir Path dir) throws IOException {

        // The workspace has the gate to arrive in; what the agent installed inside the container
        // has nowhere at all, and nothing else records that it existed. Counted before the removal,
        // because afterwards there is nothing left to ask.
        final PoreloContext context = context(dir);
        tasks("porelo-uc-shell-1\tExited (0) 3 minutes ago\n");
        runner.answering("diff", "C /etc\nA /opt/tool\nA /opt/tool/bin\nC /var\n");
        UnhandedWork.note(stateOf("porelo-uc-shell-1"), new UnhandedWork.Held(true, 0, 0, null));

        assertThat(execute(context, "task", "remove", "porelo-uc-shell-1", "--force")).isZero();

        // Added paths only: a container that ran at all has changed /etc and /var, and a number
        // that is never zero means nothing.
        assertThat(out.toString()).contains("discarded 2 files the agent added");
    }

    @Test
    void aRemovalWhoseCountCannotBeReadSaysTheNumberIsUnknown(@TempDir Path dir)
            throws IOException {

        // Harm: a count the runtime could not give shown as nothing discarded, while what the agent
        // installed in the container went with it.
        final PoreloContext context = context(dir);
        tasks("porelo-uc-shell-1\tExited (0) 3 minutes ago\n");
        runner.failing("diff", 125, "Error: runtime socket is offline");
        UnhandedWork.note(stateOf("porelo-uc-shell-1"), new UnhandedWork.Held(true, 0, 0, null));

        assertThat(execute(context, "task", "remove", "porelo-uc-shell-1", "--force")).isZero();

        assertThat(out.toString())
                .contains("removed   porelo-uc-shell-1")
                .contains("discarded an unknown number of files");
    }

    @Test
    void rescuePushesTheWorkUnderItsOwnRef(@TempDir Path dir) throws IOException {

        // Rescued work is not work an agent offered up, so it lands beside the reviewed ref rather
        // than in it.
        final PoreloContext context = context(dir);
        // The gate's mirror is asked whether the ref arrived, so the task names its project.
        tasks("porelo-uc-shell-1\tUp 4 minutes\t\t\tuc\tguarded\t\t\tc0ffeec0ffee\n");
        final String commit = "b".repeat(40);
        // Registered first: the push command mentions PORELO_TASK_REF as well, and it says the
        // commit it sent, which the mirror must hold under the ref.
        runner.answering("agent: uncommitted work", commit);
        runner.answering("rev-parse --verify --quiet", commit);
        runner.answering("PORELO_TASK_REF", "refs/porelo/incoming/shell");
        stateOf("porelo-uc-shell-1");
        workspaceReports(dir, "3 2");

        assertThat(execute(context, "task", "remove", "porelo-uc-shell-1", "--rescue")).isZero();

        assertThat(out.toString()).contains("rescued   refs/porelo/rescued/shell");
        // In the environment of the exec, not in its arguments: podman is told the name and copies
        // the value out of the environment it was started with.
        assertThat(runner.invocations())
                .anyMatch(
                        command ->
                                "refs/porelo/rescued/shell"
                                        .equals(command.environment().get("PORELO_TASK_REF")));
        assertThat(runner.lines())
                .filteredOn(line -> line.startsWith("podman"))
                .noneMatch(line -> line.contains("shell-rescued"));
        assertThat(runner.lines()).anyMatch(line -> line.startsWith("podman rm"));
    }

    @Test
    void aTaskThatPushesStraightToItsUpstreamCannotBeRescued(@TempDir Path dir) throws IOException {

        // Rescuing it would publish unreviewed work, which is the one thing the gate exists to
        // prevent.
        final PoreloContext context = context(dir);
        tasks("porelo-uc-shell-1\tUp 4 minutes\n");
        runner.answering("PORELO_TASK_REF", "refs/heads/shell");
        stateOf("porelo-uc-shell-1");
        workspaceReports(dir, "0 2");

        assertThat(execute(context, "task", "remove", "porelo-uc-shell-1", "--rescue"))
                .isEqualTo(70);
        assertThat(err.toString()).contains("without publishing it");
        assertThat(runner.lines()).noneMatch(line -> line.startsWith("podman rm"));
    }

    @Test
    void removeTakesTheStateDirectoryWithIt(@TempDir Path dir) throws IOException {

        final PoreloContext context = context(dir);
        tasks("porelo-uc-shell-1\tExited (0) 1 minute ago\n");
        final Path state = stateOf("porelo-uc-shell-1");
        UnhandedWork.note(state, new UnhandedWork.Held(true, 0, 0, null));

        assertThat(execute(context, "task", "remove", "porelo-uc-shell-1")).isZero();
        assertThat(state).doesNotExist();
    }

    private static java.util.List<String> told(final PoreloContext context) throws IOException {
        return org.fuin.porelo.app.base.EventLog.of(context).entries(null).stream()
                .map(
                        line ->
                                line.get("kind")
                                        + (line.get("values") instanceof java.util.Map<?, ?> values
                                                ? " " + values.get("outcome")
                                                : ""))
                .toList();
    }

    /** Harm: what a task did after it was resumed would be in no line of the log. */
    @Test
    void aResumedTaskHasOneNewRunThatItsStopEnds(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        stoppedTask(context);
        runner.answering("{{.State.Pid}}", RUNNING + " a1b2c3d4e5f6");
        // Before the wider answer below, which would hide that the stop worked.
        runner.answering("{{.State.Status}}", "exited");
        runner.answering("container inspect", RUNNING);
        final Path state = stateOf("porelo-uc-shell-1");
        new TaskHelpers(
                        java.util.List.of(
                                new TaskHelpers.Helper(
                                        "watcher",
                                        comesUp(
                                                state,
                                                "watcher",
                                                "--pid",
                                                "1",
                                                "--pid-started",
                                                STARTED),
                                        java.util.Map.of(),
                                        TaskHelpers.AFTER)))
                .writeTo(state);
        final TaskRunRecords records = new TaskRunRecords(context);
        records.started(
                "porelo-uc-shell-1", "uc", null, java.util.Map.of(), "an-agent", null, "default");
        records.stopped("porelo-uc-shell-1");

        assertThat(resume(context, "porelo-uc-shell-1")).as("%s", err).isZero();
        assertThat(out.toString()).contains("helpers   2 of 2 started");
        assertThat(records.since("uc", java.time.Instant.EPOCH).getFirst())
                .as("it works again")
                .containsEntry("end", null);
        assertThat(execute(context, "task", "stop", "porelo-uc-shell-1")).as("%s", err).isZero();

        assertThat(told(context))
                .containsExactly(
                        "task-created",
                        "run-started",
                        "task-stopped stopped",
                        "run-numbers stopped",
                        "run-started",
                        "task-stopped stopped",
                        "run-numbers stopped");
    }
}
