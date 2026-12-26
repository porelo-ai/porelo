package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.app.HelperStandIn;
import org.fuin.porelo.app.NoPodman;
import org.fuin.porelo.app.OwnPorelo;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.account.PoreloBinary;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.messaging.HostPerson;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.MadeCheckouts;
import org.fuin.porelo.app.model.StartSteps;
import org.fuin.porelo.app.model.UnhandedWork;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.runtime.container.ProbeResult;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.testing.GitCalls;
import org.fuin.porelo.wire.Sidecar;
import org.fuin.porelo.wire.TaskMode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** What a start that made its container leaves of the new checkout it made, through a launch. */
@ExtendWith({OwnPorelo.class, NoPodman.class})
class FailedStartCheckoutTest {

    private static final String CONTAINER = "porelo-default_t1";

    @TempDir Path dir;

    private final RecordingRuntime runtime = new RecordingRuntime();

    private final StringWriter said = new StringWriter();

    /** Whether a helper ran at each question to git once the container was gone. */
    private final List<Boolean> servedWhileRead = new ArrayList<>();

    private PoreloContext context;

    private Path place;

    @BeforeEach
    void machine() throws IOException {
        place = Files.createDirectories(dir.resolve("work")).toRealPath().resolve("both");
        context =
                StartRunPinTest.context(new RealGit(), dir)
                        .withRuntimes(settings -> runtime)
                        .withEnforcement(org.fuin.porelo.app.testsupport.RulesLoadedAsPrepared::of);
    }

    // Harm: the person who starts again after a failure has to think up another name.
    @Test
    void aStartWhoseTaskWasRemovedAgainLeavesItsNameFree() throws IOException {
        runtime.state().probe = new ProbeResult.Open("169.254.1.2:41234, a port no rule opens");

        final StartResult failed = start(0);

        assertThat(failed.exitCode()).as("refused: %s", said).isEqualTo(69);
        assertThat(runtime.state().asked)
                .as("its container was made and ran")
                .contains("create " + CONTAINER, "start " + CONTAINER);
        assertThat(runtime.state().tasks).as("and was removed").isEmpty();
        assertThat(HelperStandIn.started(helpers())).as("its gate helper had started").isPositive();
        assertThat(place).as("the checkout: %s", said).doesNotExist();
        assertThat(gate()).as("its gate repository").doesNotExist();
        assertThat(servedWhileRead)
                .as("the gate helper had ended before its repository was looked at to be removed")
                .isNotEmpty()
                .containsOnly(false);

        runtime.state().probe = new ProbeResult.Holds();
        final StartResult again = start(0);

        assertThat(again).as("%s", said).isInstanceOf(StartResult.Started.class);
    }

    // Harm: a person is told to go back into a task whose checkout is gone.
    @Test
    void aStartWhoseTaskIsKeptKeepsItsCheckout() throws IOException {
        runtime.state().refusing.put("start", "crun failed");

        final StartResult failed = start(0);

        assertThat(failed).as("%s", said).isNotInstanceOf(StartResult.Started.class);
        assertThat(said.toString()).contains("kept      " + CONTAINER);
        assertThat(runtime.state().tasks).containsKey(CONTAINER);
        checkoutStays();
    }

    // Harm: a container that is still there, or may still run, loses what it works on.
    @ParameterizedTest(name = "it runs on: {0}")
    @ValueSource(booleans = {false, true})
    void aStartWhoseTaskCouldNotBeRemovedKeepsItsCheckout(final boolean runsOn) throws IOException {
        runtime.state().probe = new ProbeResult.Open("169.254.1.2:41234, a port no rule opens");
        runtime.state()
                .during
                .put(
                        "remove",
                        () -> runtime.state().tasks.values().forEach(t -> t.running = runsOn));
        runtime.state().refusing.put("remove", "the storage is busy");
        runtime.state().refusing.put("forceRemove", "the storage is busy");

        final StartResult failed = start(0);

        assertThat(failed.exitCode()).as("%s", said).isEqualTo(69);
        assertThat(runtime.state().asked).anyMatch(line -> line.startsWith("remove "));
        assertThat(runtime.state().tasks).containsKey(CONTAINER);
        checkoutStays();
    }

    // Harm: of two tasks in one checkout, the one that fails takes the other's work along.
    @Test
    void aStartThatFailsBesideASecondTaskOnItsCheckoutKeepsTheCheckout() throws IOException {
        runtime.state().probe = new ProbeResult.Open("169.254.1.2:41234, a port no rule opens");
        final RecordingRuntime.Task second = new RecordingRuntime.Task("porelo-default_t2", "0a1b");
        second.labels.put(Sidecar.PROJECT_LABEL, DefaultProject.NAME);
        second.labels.put(Sidecar.REPOSITORY_LABEL, "both");
        runtime.state().during.put("remove", () -> runtime.state().tasks.put(second.name, second));

        final StartResult failed = start(0);

        assertThat(failed.exitCode()).as("%s", said).isEqualTo(69);
        assertThat(runtime.state().tasks).as("only its own is gone").containsOnlyKeys(second.name);
        checkoutStays();
        assertThat(said.toString()).contains("a task may work on it: " + second.name);
    }

    // Harm: the person's own checkout goes with the task they finished in it.
    @ParameterizedTest(name = "it ended with {0}")
    @ValueSource(ints = {0, 3})
    void aTaskThatWasHandedOnKeepsItsCheckoutHoweverItEnded(final int code) throws IOException {
        final StartResult ended = start(code);

        assertThat(ended).as("%s", said).isInstanceOf(StartResult.Started.class);
        assertThat(runtime.state().tasks.containsKey(CONTAINER))
                .as("only a task that ended well is removed")
                .isEqualTo(code != 0);
        checkoutStays();
    }

    private void checkoutStays() {
        assertThat(place.resolve("one/file")).as("the checkout").hasContent("one");
        assertThat(gate().resolve("objects")).as("its gate repository").isDirectory();
        assertThat(new MadeCheckouts(context).of(DefaultProject.NAME, "both"))
                .as("its record")
                .isNotNull();
    }

    private StartResult start(final int code) throws IOException {
        final LaunchRequest request =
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
                        .keep(false)
                        .mode(TaskMode.SHELL)
                        .sources(
                                List.of(
                                        new ChosenSource(repository("one").toString(), null, null),
                                        new ChosenSource(repository("two").toString(), null, null)))
                        .checkout(new NewCheckout(place.getParent().toString(), "both"))
                        .build();
        final PrintWriter out = new PrintWriter(said, true);
        return new TaskLaunch(
                        context,
                        request,
                        new StartSteps(step -> {}, out),
                        new HostPerson(context),
                        null)
                .launch(
                        new PrintedNotices(out, out),
                        running -> {
                            // Ended by itself, with nothing in it that is not at the gate.
                            runtime.state().tasks.get(CONTAINER).running = false;
                            UnhandedWork.note(
                                    context.paths().tasks().containerState(CONTAINER),
                                    new UnhandedWork.Held(true, 0, 0, null));
                            return running.cleanUp().applyAsInt(code);
                        });
    }

    private Path gate() {
        return GateSupport.mirror(context, DefaultProject.NAME, "both");
    }

    private Path repository(final String name) throws IOException {
        final Path made = dir.resolve(name);
        if (Files.isDirectory(made)) {
            return made;
        }
        Files.createDirectories(made);
        git(made, "init", "-q", "-b", "main");
        git(made, "config", "user.name", "Test");
        git(made, "config", "user.email", "test@example.org");
        git(made, "config", "commit.gpgsign", "false");
        Files.writeString(made.resolve("file"), name);
        git(made, "add", "file");
        git(made, "commit", "-q", "-m", "first");
        return made;
    }

    private static void git(final Path in, final String... arguments) {
        final List<String> line = new ArrayList<>(List.of("git", "-C", in.toString()));
        line.addAll(List.of(arguments));
        new ProcessCommandRunner().runOrFail(Command.of(line));
    }

    /** Where the gate helper's stand-in records itself. */
    private static Path helpers() {
        return Path.of(System.getProperty(PoreloBinary.NAMED)).getParent();
    }

    /** This machine's git; every other program is answered by a fake. */
    private final class RealGit extends FakeCommandRunner {

        private final ProcessCommandRunner real = new ProcessCommandRunner();

        @Override
        public CommandResult run(final Command command) {
            if (!GitCalls.isGit(command)) {
                return super.run(command);
            }
            if (runtime.state().made > 0
                    && runtime.state().tasks.isEmpty()
                    && Files.isDirectory(gate())) {
                try {
                    servedWhileRead.add(HelperStandIn.anyRunning(helpers()));
                } catch (final IOException ex) {
                    throw new java.io.UncheckedIOException(ex);
                }
            }
            return real.run(command);
        }
    }
}
