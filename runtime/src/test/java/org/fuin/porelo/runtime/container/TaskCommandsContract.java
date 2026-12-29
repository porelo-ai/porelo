package org.fuin.porelo.runtime.container;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.runtime.ContainerException;
import org.fuin.porelo.runtime.PinnedBinary;
import org.fuin.porelo.runtime.RunTimedOut;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * What every {@link TaskCommands} does for the same task: written against the interface alone, so
 * each implementation runs it over its own way of running a command in a container.
 */
public abstract class TaskCommandsContract {

    /** The task Porelo recorded. */
    protected static final String TASK = "porelo-p-real";

    /** A name shaped like a task that Porelo has no record of. */
    protected static final String UNRECORDED = "porelo-p-fake";

    /**
     * How a command answers in the container.
     *
     * @param exit Its exit code.
     * @param output What it prints on standard output.
     * @param duration How long it runs before answering.
     */
    public record Answer(int exit, String output, Duration duration) {

        /**
         * A command that answers at once.
         *
         * @param exit Its exit code.
         * @param output What it prints on standard output.
         */
        public Answer(final int exit, final String output) {
            this(exit, output, Duration.ZERO);
        }
    }

    /**
     * One command as it reached the task's container.
     *
     * @param user The user it ran as.
     * @param command The program and its arguments, in the container.
     * @param input What it was given on standard input, or {@code null} for nothing.
     * @param detached Whether it was started and left to run.
     */
    public record Ran(
            String user, List<String> command, @Nullable String input, boolean detached) {}

    /**
     * Returns the commands of a machine holding {@link #TASK}, where a command answers as its first
     * word says, and any other with nothing and an exit code of 0.
     *
     * @param answers By a command's first word.
     * @return The commands.
     */
    protected abstract TaskCommands given(Map<String, Answer> answers);

    /**
     * Returns every command that reached the task's container since {@link #given}.
     *
     * @return The commands.
     */
    protected abstract List<Ran> ran();

    /** What happens to the task while an unattended command runs in it. */
    protected enum Meanwhile {
        /** The task is removed, and the command with it. */
        REMOVED,
        /** The task is stopped and started again. */
        STARTED_AGAIN,
        /** The runtime stops answering. */
        SILENT
    }

    /**
     * Has something happen to {@link #TASK} while the next unattended command runs, after {@link
     * #given}.
     *
     * @param happens What.
     */
    protected abstract void meanwhile(Meanwhile happens);

    @TempDir protected Path directory;

    @Test
    void asksAsTheAgentAndGivesWhatItPrintedAndItsExitCode() {
        final CommandResult result =
                given(Map.of("echo", new Answer(0, "marker\n")))
                        .ask(TASK, Map.of(), List.of("echo", "marker"));

        assertThat(result.exitCode()).isZero();
        assertThat(result.standardOutput()).isEqualTo("marker\n");
        assertThat(ran()).containsExactly(new Ran("agent", List.of("echo", "marker"), null, false));
    }

    @Test
    void anAskThatFailsGivesItsExitCode() {
        assertThat(
                        given(Map.of("false", new Answer(1, "")))
                                .ask(TASK, Map.of(), List.of("false"))
                                .exitCode())
                .isEqualTo(1);
    }

    @Test
    void asksAsARunOfTheAgentWithinALimitAndGivesItsExitCode() {
        final CommandResult result =
                given(Map.of("echo", new Answer(3, "marker\n")))
                        .askAsRun(TASK, List.of("echo", "marker"), Duration.ofSeconds(30));

        assertThat(result.exitCode()).isEqualTo(3);
        assertThat(ran()).containsExactly(new Ran("agent", List.of("echo", "marker"), null, false));
    }

    @Test
    void asksAsRootOnlyWhenAskedAsRoot() {
        final CommandResult result =
                given(Map.of("echo", new Answer(0, "marker\n")))
                        .askAsRoot(TASK, List.of("echo", "marker"));

        assertThat(result.standardOutput()).isEqualTo("marker\n");
        assertThat(ran()).containsExactly(new Ran("root", List.of("echo", "marker"), null, false));
    }

    @Test
    void runsAsRootWithAFilesBytesOnStandardInput() throws IOException {
        final Path input = Files.writeString(directory.resolve("input"), "marker\n");

        final int exit =
                given(Map.of())
                        .asRoot(TASK, List.of("dd", "of=/porelo/marker", "status=none"), input);

        assertThat(exit).isZero();
        assertThat(ran())
                .containsExactly(
                        new Ran(
                                "root",
                                List.of("dd", "of=/porelo/marker", "status=none"),
                                "marker\n",
                                false));
    }

    @Test
    void runsAsRootWithoutInputAndGivesItsExitCode() {
        final int exit =
                given(Map.of("false", new Answer(2, ""))).asRoot(TASK, List.of("false"), null);

        assertThat(exit).isEqualTo(2);
        assertThat(ran()).containsExactly(new Ran("root", List.of("false"), null, false));
    }

    @Test
    void whatRunsAsRootWithinALimitAnswersAsWithoutOne() {
        final TaskCommands commands = given(Map.of("echo", new Answer(3, "marker\n")));
        final Duration limit = Duration.ofSeconds(30);

        final CommandResult asked = commands.askAsRoot(TASK, List.of("echo", "marker"), limit);
        commands.asRootDetached(TASK, List.of("true"), limit);

        assertThat(asked.exitCode()).isEqualTo(3);
        assertThat(asked.standardOutput()).isEqualTo("marker\n");
        assertThat(ran())
                .containsExactly(
                        new Ran("root", List.of("echo", "marker"), null, false),
                        new Ran("root", List.of("true"), null, true));
    }

    @Test
    void aStartAsRootIsWaitedForNoLongerThanItsLimit() {
        final TaskCommands commands =
                given(Map.of("late", new Answer(0, "", Duration.ofSeconds(20))));
        final Duration limit = Duration.ofMillis(200);

        assertThatThrownBy(() -> commands.asRootDetached(TASK, List.of("late"), limit))
                .isInstanceOf(RunTimedOut.class);
    }

    @Test
    void startsAndLeavesACommandAsRoot() {
        final TaskCommands commands = given(Map.of());

        assertThat(commands.asRootDetached(TASK, List.of("echo", "marker"))).isZero();

        assertThat(ran()).containsExactly(new Ran("root", List.of("echo", "marker"), null, true));
    }

    @Test
    void runsAnUnattendedCommandAsTheAgentIntoItsLog() throws IOException {
        final Path log = directory.resolve("task.log");

        final CommandOutcome outcome =
                given(Map.of("echo", new Answer(3, "marker\n")))
                        .execute(
                                TASK,
                                Map.of(),
                                List.of("echo", "marker"),
                                log,
                                Duration.ofSeconds(30),
                                null);

        assertThat(outcome).isEqualTo(new CommandOutcome.Ended(3));
        assertThat(log).content().isEqualTo("marker\n");
        assertThat(ran()).containsExactly(new Ran("agent", List.of("echo", "marker"), null, false));
    }

    private CommandOutcome run(
            final int code, final @Nullable Meanwhile happens, final boolean mayRun) {
        final TaskCommands commands = given(Map.of("echo", new Answer(code, "marker\n")));
        if (happens != null) {
            meanwhile(happens);
        }
        return commands.execute(
                TASK,
                Map.of(),
                List.of("echo", "marker"),
                directory.resolve("task.log"),
                Duration.ofSeconds(30),
                new RunClient(directory.resolve("exit"), process -> {}, () -> mayRun));
    }

    // Harm: a run whose connection was lost is recorded as failed, and its agent loses its limit.
    @ParameterizedTest
    @ValueSource(ints = {1, 125, 129, 137, 255})
    void aClientThatEndedWhileItsCommandMayGoOnIsUnknownAndKeepsItsCode(final int code) {
        assertThat(run(code, null, true))
                .isInstanceOfSatisfying(
                        CommandOutcome.Unknown.class,
                        unknown -> assertThat(unknown.code()).isEqualTo(code));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 7, 125, 126, 127, 137})
    void aRunsCommandThatNoLongerRunsInARunningTaskEndedWithItsCode(final int code) {
        assertThat(run(code, null, false)).isEqualTo(new CommandOutcome.Ended(code));
    }

    // Harm: a task a person stopped or the kernel ended is told as an agent that failed.
    @ParameterizedTest
    @ValueSource(ints = {125, 137, 255})
    void aTaskRemovedDuringARunIsGone(final int code) {
        assertThat(run(code, Meanwhile.REMOVED, true)).isEqualTo(new CommandOutcome.TaskGone(code));
    }

    @Test
    void aRunThatFailedByItselfRightBeforeItsTaskWentKeepsItsCode() {
        assertThat(run(1, Meanwhile.REMOVED, true)).isEqualTo(new CommandOutcome.Ended(1));
    }

    @Test
    void aTaskStartedAgainDuringARunIsNotTheOneItBeganIn() {
        assertThat(run(137, Meanwhile.STARTED_AGAIN, false))
                .isEqualTo(new CommandOutcome.TaskGone(137));
    }

    @Test
    void aRuntimeThatDoesNotAnswerLeavesARunUnknown() {
        assertThat(run(137, Meanwhile.SILENT, false))
                .isInstanceOfSatisfying(
                        CommandOutcome.Unknown.class,
                        unknown -> assertThat(unknown.code()).isEqualTo(137));
    }

    // Harm: a set-up step that lost its connection is taken for one that was done or refused.
    @Test
    void aCommandNobodyWatchesIsUnknownWhileItsTaskRunsAndGoneWithIt() {
        assertThat(watchedByNobody(137, null)).isInstanceOf(CommandOutcome.Unknown.class);
        assertThat(watchedByNobody(137, Meanwhile.REMOVED))
                .isEqualTo(new CommandOutcome.TaskGone(137));
        assertThat(watchedByNobody(137, Meanwhile.SILENT))
                .isInstanceOf(CommandOutcome.Unknown.class);
        assertThat(watchedByNobody(1, null)).isEqualTo(new CommandOutcome.Ended(1));
    }

    private CommandOutcome watchedByNobody(final int code, final @Nullable Meanwhile happens) {
        final TaskCommands commands = given(Map.of("echo", new Answer(code, "marker\n")));
        if (happens != null) {
            meanwhile(happens);
        }
        return commands.execute(
                TASK,
                Map.of(),
                List.of("echo", "marker"),
                directory.resolve("task.log"),
                Duration.ofSeconds(30),
                null);
    }

    @Test
    void aCommandThatOutlastsItsLimitThrowsRunTimedOut() throws IOException {
        final Duration limit = Duration.ofMillis(100);
        final Path output = directory.resolve("task.log");
        final TaskCommands commands =
                given(Map.of("slow", new Answer(0, "finished\n", Duration.ofSeconds(2))));

        assertThatThrownBy(
                        () ->
                                commands.execute(
                                        TASK, Map.of(), List.of("slow"), output, limit, null))
                .as("a caller must be told that the command exceeded its limit")
                .isInstanceOf(RunTimedOut.class)
                .extracting(failure -> ((RunTimedOut) failure).limit())
                .as("the timeout identifies the limit supplied by the caller")
                .isEqualTo(limit);
        assertThat(Files.exists(output) ? Files.readString(output) : "")
                .as("a reply produced only after the limit is not written to the log")
                .isEmpty();
    }

    @Test
    void aNameThatCannotBePinnedIsRefusedWithoutAskingTheContainer() {
        assertThat(given(Map.of()).pinnedBinary(TASK, "x y"))
                .isEqualTo(new PinnedBinary.Unpinned(PinnedBinary.Reason.UNRECORDED, "x y"));
        assertThat(ran()).isEmpty();
    }

    @Test
    void aPinCheckThatAnsweredNothingIsNoYesAndRanAsRoot() {
        assertThat(given(Map.of()).pinnedBinary(TASK, "preview"))
                .isEqualTo(new PinnedBinary.Unpinned(PinnedBinary.Reason.UNCHECKED, ""));
        assertThat(ran()).extracting(Ran::user).containsExactly("root");
    }

    @Test
    void aTaskNamePoreloHasNoRecordOfIsActedOnByNothing() throws IOException {
        final TaskCommands commands = given(Map.of());
        final Path input = Files.writeString(directory.resolve("input"), "marker\n");

        assertThatThrownBy(() -> commands.ask(UNRECORDED, Map.of(), List.of("true")))
                .isInstanceOf(ContainerException.class)
                .hasMessageContaining(UNRECORDED);
        assertThatThrownBy(() -> commands.asRoot(UNRECORDED, List.of("true"), input))
                .isInstanceOf(ContainerException.class);
        assertThatThrownBy(() -> commands.asRootDetached(UNRECORDED, List.of("true")))
                .isInstanceOf(ContainerException.class);
        assertThatThrownBy(
                        () ->
                                commands.execute(
                                        UNRECORDED,
                                        Map.of(),
                                        List.of("true"),
                                        directory.resolve("task.log"),
                                        Duration.ofSeconds(30),
                                        null))
                .isInstanceOf(ContainerException.class);
        assertThat(ran()).isEmpty();
    }
}
