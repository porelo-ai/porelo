package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.app.NoPodman;
import org.fuin.porelo.app.OwnPorelo;
import org.fuin.porelo.app.account.FileLocks;
import org.fuin.porelo.app.account.Offer;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.StartSteps;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.process.PersonWait;
import org.fuin.porelo.core.process.StepLog;
import org.fuin.porelo.runtime.container.ImageCache;
import org.fuin.porelo.runtime.container.ImagePart;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.TaskMode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests the step log's lines of whole starts, one way a start ends at a time. Harm: a start that
 * ended leaves a step without its end, which reads as one still running or cut off.
 */
@ExtendWith({OwnPorelo.class, NoPodman.class})
class LaunchStepLinesTest {

    private static final String CONTAINER = StartRunPinTest.CONTAINER;

    @TempDir Path dir;

    private final List<String> lines = new ArrayList<>();

    /** Open once a start has written the end of what it does before it asks for the image. */
    private final CountDownLatch prepared = new CountDownLatch(1);

    private final StepLog.Installed installed =
            StepLog.install(
                    StepLog.of(
                            "porelo",
                            line -> {
                                lines.add(
                                        line.replaceAll("^\\S+ porelo\\[\\d+\\] ", "")
                                                .replaceAll(" ms=\\d+$", ""));
                                if (line.contains(" image-prepare end ")) {
                                    prepared.countDown();
                                }
                            }));

    private final FakeCommandRunner runner = new FakeCommandRunner();

    @AfterEach
    void putBack() {
        installed.close();
        Thread.interrupted();
    }

    @Test
    void aStartNamesItsTaskOnceItsProjectIsReadAndEndsEveryStep() throws Exception {
        final StartResult result = launch(StartRunPinTest.context(runner, dir), TaskMode.SHELL);

        assertThat(result.exitCode()).as("podman gives back no container id").isEqualTo(70);
        assertThat(lines.get(0)).isEqualTo("step=1 task=- start-source start");
        assertThat(lines.get(1))
                .isEqualTo("step=1 task=" + CONTAINER + " start-source end result=ok");
        assertThat(lines)
                .last()
                .isEqualTo(
                        "step="
                                + lines.size() / 2
                                + " task="
                                + CONTAINER
                                + " start-container end result=failed");
        assertThat(names())
                .contains("start-checks", "start-image", "start-container")
                .doesNotContain("start-conversation", "start-agent");
        assertThat(lines).filteredOn(line -> line.contains("result=failed")).hasSize(1);
        everyStepEnded();
        assertThat(String.join("\n", lines)).doesNotContain(dir.toString(), "ubuntu", "acme ");
    }

    @Test
    void aStartThatAnswersARefusalEndsItsStepAsFailed() throws Exception {
        final PoreloContext context = StartRunPinTest.context(runner, dir);

        final StartResult result = launch(context, TaskMode.AGENT);

        assertThat(result.exitCode()).isNotZero();
        assertThat(lines).last().asString().endsWith("end result=failed");
        everyStepEnded();
    }

    @Test
    void aStartThatBeginsAgainEndsItsStepAsCanceled() throws Exception {
        final PoreloContext context = StartRunPinTest.context(runner, dir);
        final LaunchRequest request = request(TaskMode.AGENT);
        final Offer yes =
                new Offer(question -> "y", false, false, new PrintWriter(new StringWriter()));

        final StartResult result =
                new TaskLaunch(
                                context,
                                request,
                                steps(),
                                LaunchOptions.builder(request).offering(yes).build())
                        .launch(notices(), running -> 0);

        assertThat(result.exitCode()).isEqualTo(TaskLaunch.RETRY);
        assertThat(lines).last().asString().endsWith("end result=canceled");
        assertThat(lines).noneMatch(line -> line.contains("result=failed"));
        everyStepEnded();
    }

    // Harm: the count never reaches the start's steps, and a start of many repositories stands
    // still.
    @Test
    void aStartThatReadsItsWholeProjectTellsItsStepsOfEveryRepository() throws Exception {
        final Path project =
                StartRunPinTest.projectFile(
                        dir,
                        StartRunPinTest.MINIMAL
                                + """
                                repositories:
                                  front:
                                  back:
                                """);
        final List<String> counted = new java.util.concurrent.CopyOnWriteArrayList<>();
        final StartSteps.Listed listed =
                (StartSteps.Listed)
                        java.lang.reflect.Proxy.newProxyInstance(
                                getClass().getClassLoader(),
                                new Class<?>[] {StartSteps.Listed.class},
                                (proxy, method, arguments) -> {
                                    if (method.getName().equals("counted")) {
                                        counted.add(arguments[0] + " of " + arguments[1]);
                                    }
                                    return method.getReturnType() == boolean.class ? false : null;
                                });

        new TaskLaunch(
                        StartRunPinTest.context(runner, dir),
                        StartRunPinTest.request(project)
                                .repository(null)
                                .allRepositories(true)
                                .mode(TaskMode.SHELL)
                                .build(),
                        steps().within(StartSteps.Whole.begin().listedAt(listed)))
                .launch(
                        notices(),
                        running -> {
                            throw new AssertionError("no start here runs");
                        });

        assertThat(counted)
                .as("each repository, those left out too")
                .containsExactly("0 of 3", "1 of 3", "2 of 3", "3 of 3");
    }

    @Test
    void aRuntimeFailureEndsItsStepAsFailed() throws Exception {
        final IllegalStateException failure = new IllegalStateException("marker");

        assertThat(catchThrowable(() -> launchFailing("podman version", failure)))
                .isSameAs(failure);

        assertThat(lines).last().asString().endsWith("end result=failed");
        everyStepEnded();
    }

    @Test
    void aCommandCalledOffBeforeTheTaskIsMadeEndsItsStepAsCanceled() throws Exception {
        final CommandException canceled =
                CommandException.cancelled(Command.of("echo", "marker"), "");

        assertThat(catchThrowable(() -> launchFailing("podman version", canceled)))
                .isSameAs(canceled);

        assertThat(lines).last().asString().endsWith("end result=canceled");
        everyStepEnded();
    }

    @Test
    void aBuildCalledOffEndsTheImagesStepAsCanceled() throws Exception {
        launchFailing(
                " build ", CommandException.cancelled(Command.of("echo", "marker"), "marker"));

        assertThat(lines)
                .last()
                .asString()
                .endsWith("task=" + CONTAINER + " start-image end result=canceled");
        assertThat(lines)
                .as("the part that was built")
                .anyMatch(line -> line.contains(" image-base end result=canceled cache=all"));
        everyStepEnded();
    }

    @Test
    void thePartsOfAStartsImageNameItsTaskWithinTheImagesOwnTwoLines() throws Exception {
        final RecordingRuntime runtime = new RecordingRuntime();
        runtime.state().building =
                progress -> {
                    progress.partBegan(ImagePart.PROJECT);
                    progress.partEnded(ImageCache.SOME, null);
                };
        runtime.state().refusing.put("create", "marker");

        launch(
                StartRunPinTest.context(runner, dir).withRuntimes(settings -> runtime),
                TaskMode.SHELL);

        assertThat(lines)
                .extracting(line -> line.replaceAll("^step=\\d+ ", ""))
                .containsSubsequence(
                        "task=" + CONTAINER + " start-image start",
                        "task=" + CONTAINER + " image-prepare start",
                        "task=" + CONTAINER + " image-prepare end result=ok",
                        "task=" + CONTAINER + " image-project start",
                        "task=" + CONTAINER + " image-project end result=ok cache=some",
                        "task=" + CONTAINER + " start-image end result=ok");
    }

    /** Guards a wait for another build of the project that is counted as the start's own work. */
    @Test
    void theWaitForAnotherBuildOfTheProjectIsNoPartOfTheImage() throws Exception {
        final PoreloContext context = StartRunPinTest.context(runner, dir);
        final Path lock =
                context.paths().tasks().buildContext("acme").resolveSibling("acme.build.lock");
        final CountDownLatch building = new CountDownLatch(1);
        final CompletableFuture<Boolean> otherBuild =
                CompletableFuture.supplyAsync(
                        () -> {
                            try {
                                return FileLocks.holding(
                                        lock,
                                        () -> {
                                            building.countDown();
                                            return awaited(prepared);
                                        });
                            } catch (java.io.IOException ex) {
                                throw new java.io.UncheckedIOException(ex);
                            }
                        });
        assertThat(awaited(building)).as("the other build holds the lock").isTrue();

        launch(context, TaskMode.SHELL);

        assertThat(otherBuild.get(30, TimeUnit.SECONDS))
                .as("the preparing ended while the other build still ran")
                .isTrue();
        assertThat(names()).contains("image-base");
    }

    private static boolean awaited(final CountDownLatch latch) {
        try {
            return latch.await(20, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    @Test
    void aStartCalledOffStillNamesItsTask() throws Exception {
        // The real runner leaves the thread interrupted and refuses whatever is asked next.
        final PoreloContext original = StartRunPinTest.context(runner, dir);
        final CommandRunner calledOff =
                command -> {
                    if (command.describe().contains(" build ")) {
                        Thread.currentThread().interrupt();
                    }
                    if (Thread.currentThread().isInterrupted()) {
                        throw CommandException.cancelled(command, "");
                    }
                    return runner.run(command);
                };

        catchThrowable(() -> launch(running(calledOff, original), TaskMode.SHELL));

        assertThat(lines)
                .last()
                .asString()
                .endsWith("task=" + CONTAINER + " start-image end result=canceled");
        everyStepEnded();
    }

    @Test
    void theLinesOfAStartAskPodmanForTheTasksNameOnlyOnce() throws Exception {
        final long with = listingsOfAStart(dir.resolve("with"));
        final int written = lines.size();
        installed.close();

        final long without = listingsOfAStart(dir.resolve("without"));

        assertThat(written).as("lines of the first start").isGreaterThan(6);
        assertThat(lines).as("the second start writes none").hasSize(written);
        assertThat(with - without).as("listings only the lines asked for").isEqualTo(1);
    }

    private long listingsOfAStart(final Path home) throws Exception {
        final FakeCommandRunner own = new FakeCommandRunner();
        java.nio.file.Files.createDirectories(home);
        final PoreloContext context = StartRunPinTest.context(own, home);
        new TaskLaunch(
                        context,
                        StartRunPinTest.request(
                                        StartRunPinTest.projectFile(home, StartRunPinTest.MINIMAL))
                                .mode(TaskMode.SHELL)
                                .build(),
                        steps())
                .launch(
                        notices(),
                        running -> {
                            throw new AssertionError("no start here runs");
                        });
        return own.lines().stream().filter(line -> line.contains(" ps --all")).count();
    }

    private static PoreloContext running(final CommandRunner runner, final PoreloContext from) {
        return new PoreloContext(runner, from.paths(), from.exec())
                .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
    }

    @Test
    void anErrorThatPassesEveryCatchLeavesNoStepOpen() throws Exception {
        final Error failure = new Error("marker");

        assertThat(catchThrowable(() -> launchFailing(" build ", failure))).isSameAs(failure);

        assertThat(lines).last().asString().endsWith(" start-image end result=failed");
        everyStepEnded();
    }

    private StartResult launchFailing(final String part, final Throwable failure) throws Exception {
        final PoreloContext original = StartRunPinTest.context(runner, dir);
        final CommandRunner failing =
                command -> {
                    if (command.describe().contains(part)) {
                        if (failure instanceof Error error) {
                            throw error;
                        }
                        throw (RuntimeException) failure;
                    }
                    return runner.run(command);
                };
        return launch(running(failing, original), TaskMode.SHELL);
    }

    private StartResult launch(final PoreloContext context, final TaskMode mode) throws Exception {
        return new TaskLaunch(context, request(mode), steps())
                .launch(
                        notices(),
                        running -> {
                            throw new AssertionError("no start here runs");
                        });
    }

    private LaunchRequest request(final TaskMode mode) throws Exception {
        return StartRunPinTest.request(StartRunPinTest.projectFile(dir, StartRunPinTest.MINIMAL))
                .mode(mode)
                .build();
    }

    private static StartSteps steps() {
        return new StartSteps(step -> {}, new PrintWriter(new StringWriter()));
    }

    private static StartNotices notices() {
        return new PrintedNotices(
                new PrintWriter(new StringWriter()), new PrintWriter(new StringWriter()));
    }

    private Set<String> names() {
        final Set<String> names = new HashSet<>();
        lines.forEach(line -> names.add(line.split(" ")[2]));
        return names;
    }

    /**
     * Every step has one start and after it one end; only a part of the image is within another.
     */
    private void everyStepEnded() {
        assertThat(lines).isNotEmpty();
        String open = null;
        String part = null;
        for (final String line : lines) {
            final String[] words = line.split(" ");
            final String step = words[0] + " " + words[2];
            final boolean within = words[2].startsWith("image-");
            if (words[3].equals("start")) {
                assertThat(within ? part : open).as("open before %s", line).isNull();
            } else {
                assertThat(within ? part : open).as("open before %s", line).isEqualTo(step);
            }
            final String now = words[3].equals("start") ? step : null;
            if (within) {
                assertThat(open).as("around %s", line).endsWith(" start-image");
                part = now;
            } else {
                assertThat(part).as("open part before %s", line).isNull();
                open = now;
            }
        }
        assertThat(open).as("still open at the end of %s", lines).isNull();
    }

    @Test
    void whatAStartAsksAPersonNamesItsTaskAndNothingAfterItDoes() throws Exception {
        // The daemon starts many tasks at once: a name kept past its start lands on another's wait.
        final PoreloContext original = StartRunPinTest.context(runner, dir);
        final CommandRunner asking =
                command -> {
                    if (command.describe().contains(" build ")) {
                        PersonWait.asked(StepLog.Name.WAIT_QUESTION, () -> "y");
                        throw new IllegalStateException("marker");
                    }
                    return runner.run(command);
                };

        catchThrowable(() -> launch(running(asking, original), TaskMode.SHELL));
        PersonWait.asked(StepLog.Name.WAIT_SECRET, () -> "y");

        assertThat(lines)
                .filteredOn(line -> line.contains(" wait-") && line.endsWith(" start"))
                .extracting(line -> line.replaceAll("^step=\\d+ ", ""))
                .containsExactly(
                        "task=" + CONTAINER + " wait-question start", "task=- wait-secret start");
    }
}
