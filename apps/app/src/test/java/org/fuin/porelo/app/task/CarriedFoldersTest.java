package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.fuin.porelo.app.NoPodman;
import org.fuin.porelo.app.OwnPorelo;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.messaging.HostPerson;
import org.fuin.porelo.app.model.StartSteps;
import org.fuin.porelo.app.model.WorkOrigin;
import org.fuin.porelo.app.project.DefaultAddition;
import org.fuin.porelo.app.taskstate.TaskResult;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.testing.GitCalls;
import org.fuin.porelo.wire.TaskMode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

/** A task whose runtime shares no folder with this machine, from its start to its removal. */
@ExtendWith({OwnPorelo.class, NoPodman.class})
@Timeout(120)
class CarriedFoldersTest {

    private static final String CONTAINER = "porelo-default_t1";

    private static final String ANSWER = "/run/porelo/result/answer.txt";

    private static final List<String> CARRIED =
            List.of("/porelo/host-ca.pem", "/run/porelo/guide", "/run/porelo/given");

    @TempDir Path dir;

    private final RecordingRuntime runtime = new RecordingRuntime();

    private final StringWriter said = new StringWriter();

    private PoreloContext context;

    private Path checkout;

    @BeforeEach
    void aCheckoutAndAnAuthority() throws Exception {
        runtime.state().sharesFolders = false;
        context =
                StartRunPinTest.context(new RealGit(), dir)
                        .withRuntimes(settings -> runtime)
                        .withEnforcement(
                                asking ->
                                        org.fuin.porelo.app.testsupport.RulesLoadedAsPrepared.of(
                                                asking,
                                                task ->
                                                        runtime.state()
                                                                .asked
                                                                .add("rules " + CONTAINER)));
        checkout = Files.createDirectories(dir.resolve("work/shop")).toRealPath();
        git("init", "-q", "-b", "main");
        git("config", "user.name", "Test");
        git("config", "user.email", "test@example.org");
        git("config", "commit.gpgsign", "false");
        git("commit", "-q", "--allow-empty", "-m", "first");
        new DefaultAddition(DefaultAddition.Parts.of(context)).addCheckout(checkout, null);
        final Path authority = context.paths().taskCaCertificates();
        Files.createDirectories(authority.getParent());
        try (var in = getClass().getResourceAsStream("/tls/task-authority.pem")) {
            Files.copy(Objects.requireNonNull(in), authority);
        }
        Files.setPosixFilePermissions(authority, PosixFilePermissions.fromString("rw-------"));
    }

    private RecordingRuntime.Task container() {
        return runtime.state().tasks.get(CONTAINER);
    }

    private StartResult started() {
        final StartResult result = launch();
        assertThat(result).as("%s", said).isInstanceOf(StartResult.Started.class);
        return result;
    }

    /** What the runtime was asked from the container's start on, its questions left out. */
    private List<String> acts() {
        final List<String> asked = runtime.state().asked;
        final int start = asked.lastIndexOf("start " + CONTAINER);
        return asked.subList(Math.max(0, start), asked.size()).stream()
                .filter(
                        line ->
                                line.matches(
                                        "(start|startAgain|rules|stop|remove|carryIn|openFolder|read|ask"
                                                + "|askAsRun|asRoot|askAsRoot|asRootDetached"
                                                + "|execute) .*"))
                .filter(line -> line.contains(CONTAINER) || line.contains(container0()))
                .toList();
    }

    private String container0() {
        final RecordingRuntime.Task task = container();
        return task == null ? CONTAINER : task.id;
    }

    // Harm: a program runs in the task before its files are there, or puts its own in their place.
    @Test
    void everythingIsInTheTaskBeforeAnythingElseEntersIt() {
        started();

        assertThat(runtime.state().described.getFirst().volumes()).as("no mount").isEmpty();
        assertThat(acts())
                .startsWith(
                        "start " + CONTAINER,
                        "rules " + CONTAINER,
                        "carryIn " + CONTAINER + " /porelo/host-ca.pem",
                        "carryIn " + CONTAINER + " /run/porelo/guide",
                        "carryIn " + CONTAINER + " /run/porelo/given",
                        "openFolder " + CONTAINER + " /run/porelo/result");
        assertThat(container().files).containsEntry("/run/porelo/given/note.txt", "read me");
        assertThat(container().owners).containsEntry("/run/porelo/given/note.txt", "root");
        assertThat(said.toString()).contains("its mailbox and its screen are not there");
    }

    // Harm: an agent works without the files it was to have, in a task nobody knows to be broken.
    @Test
    void aStartWithAFolderMissingNamesItAndLeavesNoContainer() {
        runtime.state().refusing.put("carryIn /run/porelo/given", "the archive broke off");

        final StartResult result = launch();

        assertThat(result)
                .as("%s", said)
                .isInstanceOfSatisfying(
                        StartResult.Failed.class,
                        failed -> {
                            assertThat(failed.reason()).isEqualTo(StartRefusal.SETUP_FAILED);
                            assertThat(failed.detail())
                                    .singleElement()
                                    .asString()
                                    .contains(
                                            "the files it is given did not arrive",
                                            "/run/porelo/given",
                                            "the archive broke off");
                        });
        assertThat(runtime.state().tasks).isEmpty();
        assertThat(runtime.state().asked).noneMatch(line -> line.startsWith("askAsRoot"));
    }

    @Test
    void aTaskBroughtBackIsGivenThemAgainBeforeAnythingElseEntersIt() {
        started();
        new TaskControl(context).stop(CONTAINER);
        runtime.state().asked.clear();

        assertThat(new TaskResumer(context).resume(CONTAINER).outcome())
                .isEqualTo(TaskControl.Outcome.RESUMED);

        assertThat(acts().stream().filter(line -> !line.startsWith("start")).toList())
                .startsWith(
                        "rules " + CONTAINER,
                        "carryIn " + CONTAINER + " /porelo/host-ca.pem again",
                        "carryIn " + CONTAINER + " /run/porelo/guide again",
                        "carryIn " + CONTAINER + " /run/porelo/given again",
                        "openFolder " + CONTAINER + " /run/porelo/result");
    }

    @Test
    void aTaskBroughtBackWithAFolderMissingIsStoppedAgain() {
        started();
        new TaskControl(context).stop(CONTAINER);
        runtime.state().refusing.put("carryIn /run/porelo/guide", "no room");

        final TaskControl.Resumed resumed = new TaskResumer(context).resume(CONTAINER);

        assertThat(resumed.outcome()).isEqualTo(TaskControl.Outcome.HELPERS_INCOMPLETE);
        assertThat(resumed.problems())
                .anyMatch(each -> each.contains("its instructions did not arrive"));
        assertThat(container().running).isFalse();
    }

    private void answers(final String text) {
        container().files.put(ANSWER, text);
    }

    private void endedThenReadThen(final String last) {
        final List<String> acts = acts();
        final int read = acts.lastIndexOf("read " + CONTAINER);
        assertThat(acts.get(read - 1)).as("the agent's end").isEqualTo("askAsRun " + CONTAINER);
        assertThat(container().runs.getLast().command())
                .containsExactly("/bin/sh", "-c", "kill -9 -1");
        assertThat(acts.subList(read, acts.size())).anyMatch(line -> line.startsWith(last + " "));
    }

    // Harm: what the agent wrote in the last second before a stop is gone.
    @Test
    void aStopEndsTheAgentAndFetchesTheResultBeforeTheContainerStops() {
        started();
        answers("the last word");

        new TaskControl(context).stop(CONTAINER);

        endedThenReadThen("stop");
        assertThat(new TaskResult(context.paths()).answer(CONTAINER))
                .extracting(TaskResult.Answer::content)
                .isEqualTo("the last word");
    }

    // Harm: an agent that stops the shell which is to end it holds up every stop behind its own.
    @Test
    void aStopGoesOnWhereTheAgentsEndDoesNotAnswer() {
        started();
        answers("the last word");
        container()
                .answers
                .put(
                        "/bin/sh",
                        new RecordingRuntime.Reply(0, "", java.time.Duration.ofSeconds(30)));

        assertThat(new TaskControl(context).stop(CONTAINER).clean()).isTrue();

        endedThenReadThen("stop");
        assertThat(container().running).isFalse();
        assertThat(kept()).extracting(TaskResult.Answer::content).isEqualTo("the last word");
    }

    private Path carriedMark() {
        return context.paths().tasks().containerState(CONTAINER).resolve("carried-in");
    }

    // Harm: Porelo ended while it carried, and an agent starts without its certificate.
    @Test
    void aRunningTaskWhoseCarryingBrokeOffIsTakenDownAndNotCalledReady() {
        started();
        assertThat(new TaskResumer(context).resume(CONTAINER).outcome())
                .as("everything is there")
                .isEqualTo(TaskControl.Outcome.ALREADY_RUNNING);
        new TaskControl(context).stop(CONTAINER);
        // Called off while it carries: nothing stops the container either.
        runtime.state().refusing.put("carryIn /run/porelo/guide", "called off");
        runtime.state().refusing.put("stop", "called off");
        assertThat(new TaskResumer(context).resume(CONTAINER).outcome())
                .isEqualTo(TaskControl.Outcome.NOT_TAKEN_BACK);
        assertThat(container().running).isTrue();
        runtime.state().refusing.clear();

        final TaskControl.Resumed second = new TaskResumer(context).resume(CONTAINER);

        assertThat(second.outcome()).isEqualTo(TaskControl.Outcome.HELPERS_INCOMPLETE);
        assertThat(second.problems()).anyMatch(each -> each.contains("not all in"));
        assertThat(container().running).isFalse();
        assertThat(new TaskResumer(context).resume(CONTAINER).outcome())
                .as("the next one gives it everything")
                .isEqualTo(TaskControl.Outcome.RESUMED);
        assertThat(carriedMark()).isRegularFile();
    }

    // Harm: a removal throws the result away with the container.
    @Test
    void aRemovalKeepsTheResult() {
        started();
        answers("the last word");
        final RecordingRuntime.Task task = container();
        task.added = 7;

        new TaskControl(context).remove(CONTAINER, false, true);

        assertThat(runtime.state().tasks).isEmpty();
        assertThat(task.runs).anyMatch(run -> run.command().contains("kill -9 -1"));
        assertThat(new TaskResult(context.paths()).answer(CONTAINER))
                .extracting(TaskResult.Answer::content)
                .isEqualTo("the last word");
        assertThat(runtime.state().asked)
                .as("Porelo's own folders are no work of the task's")
                .anyMatch(
                        line ->
                                line.startsWith("addedPaths")
                                        && line.contains("/porelo/host-ca.pem")
                                        && line.contains("/run/porelo"));
    }

    private TaskResult.@org.jspecify.annotations.Nullable Answer kept() {
        return new TaskResult(context.paths()).answer(CONTAINER);
    }

    /** A stopped task whose result this machine keeps. */
    private void stoppedWithItsResult() {
        started();
        answers("the last word");
        new TaskControl(context).stop(CONTAINER);
        assertThat(kept()).extracting(TaskResult.Answer::content).isEqualTo("the last word");
    }

    // Harm: the only copy on this machine is deleted by a resume that never came up.
    @Test
    void aResumeWithoutAHelperLeavesTheResultForAReaderAndForARemoval() throws Exception {
        stoppedWithItsResult();
        final Path state = context.paths().tasks().containerState(CONTAINER);
        final Path program = dir.resolve("does-not-come-up");
        Files.writeString(program, "#!/bin/sh\nexit 1\n");
        Files.setPosixFilePermissions(program, PosixFilePermissions.fromString("rwx------"));
        final List<org.fuin.porelo.app.taskstate.TaskHelpers.Helper> helpers =
                new ArrayList<>(
                        org.fuin.porelo.app.taskstate.TaskHelpers.readFrom(state).helpers());
        helpers.add(
                new org.fuin.porelo.app.taskstate.TaskHelpers.Helper(
                        "extra",
                        List.of(
                                program.toString(),
                                "--pid-file",
                                state.resolve("extra.pid").toString()),
                        Map.of(),
                        org.fuin.porelo.app.taskstate.TaskHelpers.BEFORE));
        new org.fuin.porelo.app.taskstate.TaskHelpers(helpers).writeTo(state);

        final TaskControl.Resumed resumed = new TaskResumer(context).resume(CONTAINER);

        assertThat(resumed.outcome()).isEqualTo(TaskControl.Outcome.HELPERS_INCOMPLETE);
        assertThat(resumed.problems()).anyMatch(each -> each.contains("extra"));
        stillThereAndAfterARemoval();
    }

    @Test
    void aResumeWithAFolderMissingLeavesTheResultForAReaderAndForARemoval() {
        stoppedWithItsResult();
        runtime.state().refusing.put("carryIn /run/porelo/guide", "no");

        assertThat(new TaskResumer(context).resume(CONTAINER).outcome())
                .isEqualTo(TaskControl.Outcome.HELPERS_INCOMPLETE);

        stillThereAndAfterARemoval();
    }

    @Test
    void aResumeWithoutHelpersAndWithAFolderMissingLeavesTheResultToo() throws Exception {
        stoppedWithItsResult();
        new org.fuin.porelo.app.taskstate.TaskHelpers(List.of())
                .writeTo(context.paths().tasks().containerState(CONTAINER));
        runtime.state().refusing.put("carryIn /run/porelo/guide", "no");

        final TaskControl.Resumed resumed = new TaskResumer(context).resume(CONTAINER);

        assertThat(resumed.problems()).anyMatch(each -> each.contains("its instructions"));
        stillThereAndAfterARemoval();
    }

    private void stillThereAndAfterARemoval() {
        assertThat(container().running).isFalse();
        assertThat(kept()).extracting(TaskResult.Answer::content).isEqualTo("the last word");
        new TaskControl(context).remove(CONTAINER, false, true);
        assertThat(runtime.state().tasks).isEmpty();
        assertThat(kept()).extracting(TaskResult.Answer::content).isEqualTo("the last word");
    }

    // Harm: a machine that dies after a good resume takes the last run's result with it.
    @Test
    void aTaskBroughtBackThatDiesKeepsTheResultOfItsLastRun() {
        stoppedWithItsResult();
        final String takenAt = java.util.Objects.requireNonNull(kept()).takenAt();
        assertThat(new TaskResumer(context).resume(CONTAINER).outcome())
                .isEqualTo(TaskControl.Outcome.RESUMED);

        container().running = false;

        assertThat(kept()).extracting(TaskResult.Answer::content).isEqualTo("the last word");
        assertThat(kept())
                .as("when it was taken, which is before this run")
                .extracting(TaskResult.Answer::takenAt)
                .isEqualTo(takenAt);
    }

    // Harm: a file the last run wrote passes for one that this run handed back.
    @Test
    void aRunThatLeavesNoFileAnswersNoneAfterItsStop() {
        stoppedWithItsResult();
        new TaskResumer(context).resume(CONTAINER);
        container().files.remove(ANSWER);

        new TaskControl(context).stop(CONTAINER);

        assertThat(kept())
                .extracting(answer -> answer.taken().state())
                .isEqualTo(TaskResult.State.MISSING);
    }

    /** What is recorded of a stopped task: that it holds no work. */
    private void holdsNoWork() throws Exception {
        org.fuin.porelo.app.model.UnhandedWork.note(
                context.paths().tasks().containerState(CONTAINER),
                new org.fuin.porelo.app.model.UnhandedWork.Held(true, 0, 0, null));
    }

    // Harm: a result nobody has is removed with its container, and only a log line says so.
    @Test
    void aRemovalAfterAStopThatCouldNotFetchIsRefusedUntilItIsForced() throws Exception {
        started();
        answers("the last word");
        runtime.state().refusing.put("read", "the runtime is busy");
        new TaskControl(context).stop(CONTAINER);
        holdsNoWork();
        runtime.state().asked.clear();

        final TaskControl.Stopped refused =
                new TaskControl(context).remove(CONTAINER, false, false);

        assertThat(refused.removed()).isFalse();
        assertThat(refused.why()).contains("its result", "the runtime is busy");
        assertThat(runtime.state().tasks).containsKey(CONTAINER);
        assertThat(runtime.state().asked).noneMatch(line -> line.startsWith("remove "));

        final TaskControl.Stopped forced = new TaskControl(context).remove(CONTAINER, false, true);

        assertThat(forced.removed()).isTrue();
        assertThat(forced.detail()).contains("its result is lost", "the runtime is busy");
        assertThat(runtime.state().tasks).isEmpty();
    }

    // Harm: only force is left, though the file could be fetched by now.
    @Test
    void aTaskWhoseFetchFailedCanBeRemovedOnceALaterFetchSucceeded() throws Exception {
        started();
        answers("the last word");
        runtime.state().refusing.put("read", "the runtime is busy");
        new TaskControl(context).stop(CONTAINER);
        runtime.state().refusing.clear();
        assertThat(new TaskResumer(context).resume(CONTAINER).outcome())
                .isEqualTo(TaskControl.Outcome.RESUMED);
        new TaskControl(context).stop(CONTAINER);
        holdsNoWork();

        assertThat(new TaskControl(context).remove(CONTAINER, false, false).removed()).isTrue();

        assertThat(kept()).extracting(TaskResult.Answer::content).isEqualTo("the last word");
        final Path left = context.paths().tasks().result(CONTAINER);
        assertThat(left.resolve("unfetched")).as("ends with the task").doesNotExist();
    }

    // Harm: a task that died after a reader's fetch failed is removed as if nothing were missing.
    @Test
    void aFetchAReaderAskedForIsOwedTooOnceTheTaskDied() throws Exception {
        started();
        answers("the last word");
        runtime.state().refusing.put("read", "the runtime is busy");
        org.assertj.core.api.Assertions.catchThrowable(
                () -> TaskResult.of(context).takeNow(CONTAINER));
        container().running = false;
        holdsNoWork();

        final TaskControl.Stopped refused =
                new TaskControl(context).remove(CONTAINER, false, false);

        assertThat(refused.removed()).isFalse();
        assertThat(refused.why()).contains("its result", "the runtime is busy");
    }

    // Harm: on a full disk the failure cannot be noted, and the next removal loses the file.
    @Test
    void aFailureThatCannotBeWrittenDownStillHoldsTheRemovalBack() throws Exception {
        started();
        answers("the last word");
        final Path full =
                Files.createDirectory(
                        context.paths().tasks().result(CONTAINER).resolve("unfetched.new"));
        Files.createFile(full.resolve("in-the-way"));
        runtime.state().refusing.put("read", "no space left");
        new TaskControl(context).stop(CONTAINER);
        holdsNoWork();

        final TaskControl.Stopped refused =
                new TaskControl(context).remove(CONTAINER, false, false);

        assertThat(container()).isNotNull();
        assertThat(refused.why()).contains("its result");
    }

    // Harm: a removal that is refused has already ended the agent or pushed its work.
    @Test
    void aRemovalOfARunningTaskThatCannotFetchIsRefusedBeforeItDoesAnything() {
        started();
        answers("the last word");
        container().answers.put("sh", new RecordingRuntime.Reply(0, "0 0"));
        runtime.state().refusing.put("read", "the runtime is busy");

        final TaskControl.Stopped refused = new TaskControl(context).remove(CONTAINER, true, false);

        assertThat(refused.removed()).isFalse();
        assertThat(refused.why()).contains("its result", "the runtime is busy");
        assertThat(container().running).isTrue();
        assertThat(container().runs).noneMatch(run -> run.command().contains("kill -9 -1"));

        runtime.state().refusing.clear();
        assertThat(new TaskControl(context).remove(CONTAINER, true, false).removed()).isTrue();
        assertThat(kept()).extracting(TaskResult.Answer::content).isEqualTo("the last word");
    }

    // Harm: a task that is removed at its end, with nobody there, takes its result along.
    @Test
    void aTaskRemovedAtItsEndIsKeptWhereItsResultCannotBeFetched() {
        final StartResult result =
                task(builder -> builder.keep(false))
                        .launch(
                                notices(),
                                running -> {
                                    answers("the last word");
                                    container()
                                            .answers
                                            .put("sh", new RecordingRuntime.Reply(0, "0 0"));
                                    runtime.state().refusing.put("read", "the runtime is busy");
                                    return running.cleanUp().applyAsInt(0);
                                });

        assertThat(result).as("%s", said).isInstanceOf(StartResult.Started.class);
        assertThat(runtime.state().tasks).as("%s", said).containsKey(CONTAINER);
        assertThat(container().running).as("not left up unwatched").isFalse();
        assertThat(said.toString())
                .contains("kept      " + CONTAINER, "the runtime is busy", "--force");
    }

    // Harm: a person's look ends the agent that still works.
    @Test
    void aReadersRequestFetchesItAndLetsTheAgentGoOn() throws Exception {
        started();
        answers("so far");

        assertThat(TaskResult.of(context).takeNow(CONTAINER))
                .extracting(TaskResult.Answer::content)
                .isEqualTo("so far");

        assertThat(container().running).isTrue();
        assertThat(container().runs).noneMatch(run -> run.command().contains("kill -9 -1"));
    }

    // Harm: a folder of the person's is opened to a task that can never have it.
    @Test
    void aDirectoryOfThisHostIsRefusedBeforeAnythingIsDone() throws Exception {
        final Path shared = Files.createDirectory(dir.toRealPath().resolve("shared"));

        final StartResult result =
                task(builder ->
                                builder.hostDirectory(
                                        new LaunchRequest.HostDirectoryAsked(
                                                shared.toString(), true)))
                        .launch(notices(), running -> 0);

        assertThat(result)
                .as("%s", said)
                .isInstanceOfSatisfying(
                        StartResult.Refused.class,
                        refused -> {
                            assertThat(refused.reason())
                                    .isEqualTo(StartRefusal.MACHINE_UNSUPPORTED);
                            assertThat(refused.detail())
                                    .anyMatch(each -> each.contains("--host-directory"));
                        });
        assertThat(runtime.state().described).isEmpty();
        assertThat(context.paths().tasks().hostDirectories()).doesNotExist();
    }

    // Harm: a task with its folders mounted is killed or read on a stop as one without.
    @Test
    void aTaskWithMountsIsGivenNothingAndNotReadAtItsStop() {
        runtime.state().sharesFolders = true;
        started();

        new TaskControl(context).stop(CONTAINER);

        assertThat(runtime.state().asked)
                .noneMatch(line -> line.matches("(carryIn|openFolder|read) .*"));
        assertThat(container().runs).noneMatch(run -> run.command().contains("kill -9 -1"));
        assertThat(runtime.state().described.getFirst().volumes().values())
                .extracting(volume -> volume.mountPoint())
                .containsAll(CARRIED)
                .contains("/run/porelo/result");
    }

    private StartResult launch() {
        return task(builder -> builder).launch(notices(), running -> 0);
    }

    private PrintedNotices notices() {
        final PrintWriter out = new PrintWriter(said, true);
        return new PrintedNotices(out, out);
    }

    private TaskLaunch task(final java.util.function.UnaryOperator<LaunchRequest.Builder> more) {
        return new TaskLaunch(
                context,
                more.apply(
                                LaunchRequest.builder()
                                        .task("t1")
                                        .projectFile(new DefaultProject(context).file())
                                        .agentName(null)
                                        .providerName(null)
                                        .credentialType(null)
                                        .tokenHours(8)
                                        .upstream(null)
                                        .noGate(false)
                                        .dryRun(false)
                                        .clearance("deny")
                                        .keep(true)
                                        .mode(TaskMode.SHELL)
                                        .given(Map.of("note.txt", "read me"))
                                        .screenGiven(false)
                                        .result("answer.txt")
                                        .repository(
                                                WorkOrigin.fromCheckout(context, checkout)
                                                        .repository()))
                        .build(),
                new StartSteps(step -> {}, new PrintWriter(said, true)),
                new HostPerson(context),
                null);
    }

    private void git(final String... arguments) {
        final List<String> line = new ArrayList<>(List.of("git", "-C", checkout.toString()));
        line.addAll(List.of(arguments));
        new ProcessCommandRunner().runOrFail(Command.of(line));
    }

    /** This machine's git; every other program is answered by a fake. */
    private static final class RealGit extends FakeCommandRunner {

        private final ProcessCommandRunner real = new ProcessCommandRunner();

        @Override
        public CommandResult run(final Command command) {
            return GitCalls.isGit(command) ? real.run(command) : super.run(command);
        }
    }
}
