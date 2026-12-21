package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.function.BooleanSupplier;
import org.fuin.porelo.runtime.container.RunMark;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.junit.jupiter.api.Test;

/**
 * When the helper that follows a task's builds ends: with the run it was started for, and never for
 * a question the runtime could not answer. Harm guarded: a watcher ended by one failed question
 * leaves a running task without word of its builds, and one that outlives its run hands a later
 * task of the same name the verdicts of another's pushes.
 */
class BuildWatchRunTest {

    private static final String TASK = "porelo-uc-writer";

    private final RecordingRuntime runtime = new RecordingRuntime();

    private RunMark running() {
        final RecordingRuntime.Task task = new RecordingRuntime.Task(TASK, "c0ffee");
        task.running = true;
        runtime.state().tasks.put(TASK, task);
        return runtime.containers().markOf(TASK).orElseThrow();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"--run=", "--run=two words"})
    void aRunThatIsNoMarkIsAUsageErrorThatSaysSo(final String run) {
        final java.io.StringWriter err = new java.io.StringWriter();
        final picocli.CommandLine line =
                new picocli.CommandLine(new TaskWatchBuildsCommand())
                        .setErr(new java.io.PrintWriter(err, true));

        final int code =
                line.execute(
                        TASK,
                        "--branch",
                        "porelo/writer",
                        "--upstream",
                        "https://forge.example/uc.git",
                        "--forge",
                        "stub-ci",
                        "--address",
                        "https://forge.example/",
                        run);

        assertThat(code).as("said: %s", err).isEqualTo(64);
        assertThat(err.toString()).contains("is no run's mark");
    }

    @Test
    void aRuntimeThatDoesNotAnswerOnceEndsNoWatcherAndAnEndedRunDoes() {
        final RunMark mark = running();
        final BooleanSupplier runs =
                TaskWatchBuildsCommand.running(runtime.containers(), TASK, mark);
        final boolean[] answers = {false};
        runtime.state().asking = () -> answers[0];

        assertThat(runs.getAsBoolean()).as("a question left unanswered ends nothing").isTrue();
        answers[0] = true;
        assertThat(runs.getAsBoolean()).as("asked again at the next look").isTrue();
        runtime.state().tasks.get(TASK).running = false;
        assertThat(runs.getAsBoolean()).as("its run ended").isFalse();
    }

    @Test
    void aWatcherOfAnEarlierRunEndsOnceTheTaskIsStartedAgain() {
        final RunMark mark = running();
        final BooleanSupplier runs =
                TaskWatchBuildsCommand.running(runtime.containers(), TASK, mark);
        runtime.state().tasks.get(TASK).running = false;

        runtime.restarts().orElseThrow().startAgain(TASK);

        assertThat(runs.getAsBoolean())
                .as("the same name runs again, as another run than the one followed")
                .isFalse();
    }

    @Test
    void aWatcherStartedWithoutAMarkFollowsTheRunItFindsAndWaitsOutAnUnansweredQuestion() {
        running();
        runtime.state().refusing.put("markOf", "the runtime does not answer");
        final BooleanSupplier runs =
                TaskWatchBuildsCommand.running(runtime.containers(), TASK, null);

        assertThat(runs.getAsBoolean()).as("no mark could be read: it waits").isTrue();
        runtime.state().refusing.remove("markOf");
        assertThat(runs.getAsBoolean()).as("the run found is followed").isTrue();
        runtime.state().tasks.get(TASK).running = false;
        runtime.restarts().orElseThrow().startAgain(TASK);
        assertThat(runs.getAsBoolean()).as("and only that run").isFalse();
    }
}
