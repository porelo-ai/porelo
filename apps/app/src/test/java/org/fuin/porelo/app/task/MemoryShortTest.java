package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.fuin.porelo.app.FixtureAgent;
import org.fuin.porelo.app.NoPodman;
import org.fuin.porelo.app.OwnPorelo;
import org.fuin.porelo.app.TaskIdentityFixture;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.messaging.HostPerson;
import org.fuin.porelo.app.model.StartSteps;
import org.fuin.porelo.core.project.Parameters;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.vault.VaultEntry;
import org.fuin.porelo.wire.TaskMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Asks {@link StartCheck} and {@link TaskLaunch} the same starts over the same files while the
 * person's memory is short.
 *
 * <p>What can never succeed comes before the memory, or a plan waits for memory for a start that is
 * refused all the same. Everything else comes after it, or whoever starts tasks by itself is told
 * of a shut vault and tries again and again.
 */
@ExtendWith({OwnPorelo.class, NoPodman.class})
class MemoryShortTest {

    private static final String PARAMETERS =
            "parameters:\n  type:\n    values: [feature, bugfix]\n";

    private final FakeCommandRunner runner = new FakeCommandRunner();

    @TempDir Path dir;

    /** Makes the obstacle on the machine. */
    @FunctionalInterface
    private interface Obstacle {
        void put(PoreloContext context, Path dir) throws IOException;
    }

    /** Shapes a request over the test's directory. */
    @FunctionalInterface
    private interface Shape<T> {
        T of(T request, Path dir);
    }

    /**
     * One start, asked of both.
     *
     * @param name What stands in its way.
     * @param project What its project says beyond the least.
     * @param obstacle What the machine lacks.
     * @param launch The start.
     * @param check The same, as it is asked ahead.
     * @param checked What {@code CanStart} names with memory enough.
     * @param refused What the start is refused for with memory enough.
     */
    private record Case(
            String name,
            String project,
            Obstacle obstacle,
            Shape<LaunchRequest.Builder> launch,
            Shape<StartCheckRequest.Builder> check,
            StartCheck.Outcome checked,
            StartRefusal refused) {

        @Override
        public String toString() {
            return name;
        }
    }

    static Stream<Case> neverSucceeds() {
        final Obstacle none = (context, dir) -> {};
        final Map<String, Parameters.Given> value =
                Map.of("type", new Parameters.Given(List.of("nonsense"), "command line"));
        return Stream.of(
                new Case(
                        "options that do not go together",
                        "",
                        none,
                        (launch, dir) -> launch.readOnly(true).allRepositories(true),
                        (check, dir) -> check.readOnly(true).allRepositories(true),
                        StartCheck.Outcome.READ_ONLY_REFUSED,
                        StartRefusal.WRONG_USE),
                new Case(
                        "a project that is not there",
                        "",
                        (context, dir) -> Files.delete(dir.resolve("project.yml")),
                        (launch, dir) -> launch,
                        (check, dir) -> check,
                        StartCheck.Outcome.NO_PROJECT_FILE,
                        StartRefusal.PROJECT_REFUSED),
                new Case(
                        "a refused task name",
                        "",
                        none,
                        (launch, dir) -> launch.task("not a name"),
                        (check, dir) -> check.taskName("not a name"),
                        StartCheck.Outcome.BAD_TASK_NAME,
                        StartRefusal.WRONG_USE),
                new Case(
                        "a value the project refuses",
                        PARAMETERS,
                        none,
                        (launch, dir) -> launch.parameters(value),
                        (check, dir) -> check.parameters(value),
                        StartCheck.Outcome.PARAMETER_REFUSED,
                        StartRefusal.WRONG_USE),
                new Case(
                        "a runtime this machine cannot carry a task on",
                        "",
                        (context, dir) -> {
                            final Path file = dir.resolve("project.yml");
                            Files.writeString(
                                    file,
                                    Files.readString(file)
                                            .replace(
                                                    "security_class: guarded",
                                                    "security_class: offline\n  runtime: gvisor"));
                        },
                        (launch, dir) -> launch,
                        (check, dir) -> check,
                        StartCheck.Outcome.RUNTIME_UNAVAILABLE,
                        StartRefusal.MACHINE_UNSUPPORTED));
    }

    static Stream<Case> maySucceedLater() {
        return Stream.of(
                new Case(
                        "no agent",
                        "",
                        (context, dir) -> {},
                        (launch, dir) -> launch.mode(TaskMode.AGENT),
                        (check, dir) -> check,
                        StartCheck.Outcome.NO_AGENT,
                        StartRefusal.AGENT_MISSING),
                new Case(
                        "a shut vault",
                        "credentials:\n  marker: preview\n",
                        (context, dir) -> {
                            brokered(context);
                            Files.createDirectories(context.vault().path().getParent());
                            context.vault()
                                    .write(
                                            Map.of("marker", new VaultEntry("fixture", "key")),
                                            "test passphrase".toCharArray());
                        },
                        (launch, dir) -> unattended(launch),
                        (check, dir) -> check.agentName(FixtureAgent.name()),
                        StartCheck.Outcome.VAULT_LOCKED,
                        StartRefusal.VAULT_LOCKED),
                new Case(
                        "a missing credential",
                        "credentials:\n  marker: preview\n",
                        (context, dir) -> brokered(context),
                        (launch, dir) -> unattended(launch),
                        (check, dir) -> check.agentName(FixtureAgent.name()),
                        StartCheck.Outcome.CREDENTIAL_MISSING,
                        StartRefusal.CREDENTIAL_REFUSED),
                new Case(
                        "a checkout's directory that is taken",
                        "",
                        (context, dir) -> Files.createDirectories(dir.resolve("work/both")),
                        (launch, dir) ->
                                launch.repository(null).sources(sources()).checkout(checkout(dir)),
                        (check, dir) ->
                                check.repository(null).sources(sources()).checkout(checkout(dir)),
                        StartCheck.Outcome.CHECKOUT_REFUSED,
                        StartRefusal.CHECKOUT_REFUSED),
                new Case(
                        "an upstream at a host never met",
                        "repositories:\n  backend:\n    upstream: ssh://git@forge.example/acme.git\n",
                        (context, dir) -> StartRunPinTest.installStub(context),
                        (launch, dir) ->
                                launch.repository("backend").agentName(FixtureAgent.name()),
                        (check, dir) -> check.repository("backend").agentName(FixtureAgent.name()),
                        StartCheck.Outcome.UNKNOWN_HOST_KEY,
                        StartRefusal.HOST_NEVER_MET));
    }

    @ParameterizedTest
    @MethodSource("neverSucceeds")
    void aStartThatCanNeverSucceedIsNamedAsThatByBoth(final Case asked) throws Exception {
        final PoreloContext context = machine(asked);
        MemorySlice.free(context, 100);

        assertThat(check(context, asked).outcome()).as("asked ahead").isEqualTo(asked.checked());
        assertThat(launch(context, asked).memoryRefusal())
                .as("nor does the daemon answer it for its memory")
                .isEmpty();
        assertThat(refused(context, asked)).as("started").isEqualTo(asked.refused());
    }

    @ParameterizedTest
    @MethodSource("maySucceedLater")
    void everyOtherObstacleIsHiddenByAShortMemoryInBoth(final Case asked) throws Exception {
        final PoreloContext context = machine(asked);
        MemorySlice.free(context, 100);
        final int before = runner.lines().size();

        final StartCheck.Result checked = check(context, asked);
        assertThat(checked.outcome()).as("asked ahead").isEqualTo(StartCheck.Outcome.MEMORY_SHORT);
        assertThat(checked.detail()).contains("8.0 GiB", "100 MiB are free", "stop a task");
        assertThat(launch(context, asked).memoryRefusal())
                .as("the daemon asks it before the hosts and the credentials")
                .hasValueSatisfying(
                        refused ->
                                assertThat(refused.reason()).isEqualTo(StartRefusal.MEMORY_SHORT));
        final StartResult.Refused refused = refusal(context, asked);
        assertThat(refused.reason()).as("started").isEqualTo(StartRefusal.MEMORY_SHORT);
        assertThat(refused.exitCode()).isEqualTo(75);
        assertThat(refused.nothingCreated()).isTrue();
        assertThat(runner.lines().subList(before, runner.lines().size()))
                .as("no container made and no network asked")
                .noneMatch(line -> line.contains(" create "))
                .noneMatch(line -> line.contains("ls-remote") || line.contains("fetch"));
    }

    @ParameterizedTest
    @MethodSource("maySucceedLater")
    void withEnoughFreeEveryAnswerIsTheOneItWas(final Case asked) throws Exception {
        final PoreloContext context = machine(asked);
        MemorySlice.free(context, 512);

        assertThat(check(context, asked).outcome()).as("asked ahead").isEqualTo(asked.checked());
        assertThat(launch(context, asked).memoryRefusal()).as("the memory").isEmpty();
        assertThat(refused(context, asked)).as("started").isEqualTo(asked.refused());
    }

    // Harm: a small task is refused though it fits, or a large one is let start over the bound.
    @Test
    void aTaskIsWeighedWithItsOwnLimitOnlyWhereThatIsLessThanATaskAtRestTakes() throws Exception {
        assertThat(weighed("256m", 256)).as("held to 256 MiB, as much free").isNull();
        assertThat(weighed("256m", 255)).contains("256 MiB to start");
        assertThat(weighed("4g", 512)).as("held to 4 GiB, 512 MiB free").isNull();
        assertThat(weighed("4g", 511)).contains("512 MiB to start");
    }

    private String weighed(final String limit, final long free) throws IOException {
        final PoreloContext context = StartRunPinTest.context(runner, dir);
        MemorySlice.free(context, free);
        final Path project =
                StartRunPinTest.projectFile(
                        dir, StartRunPinTest.MINIMAL + "limits:\n  memory: " + limit + "\n");
        return StartMemory.refusal(context, context.projectReader().read(project).limits());
    }

    // Harm: a person is told to stop a task before going into one that runs already.
    @Test
    void aTaskThatIsUpIsNotWeighedWhenItsStartIsAskedAhead() throws Exception {
        final RecordingRuntime runtime = new RecordingRuntime();
        final PoreloContext context =
                StartRunPinTest.context(runner, dir).withRuntimes(settings -> runtime);
        StartRunPinTest.projectFile(dir, StartRunPinTest.MINIMAL);
        final String id = "c0ffeec0ffee";
        TaskIdentityFixture.running(context.paths(), StartRunPinTest.CONTAINER, "acme", "t1", id);
        final RecordingRuntime.Task task = new RecordingRuntime.Task(StartRunPinTest.CONTAINER, id);
        runtime.state().tasks.put(StartRunPinTest.CONTAINER, task);
        MemorySlice.free(context, 100);
        final Case plain = maySucceedLater().findFirst().orElseThrow();

        task.running = false;
        assertThat(check(context, plain).outcome())
                .as("stopped, it would start")
                .isEqualTo(StartCheck.Outcome.MEMORY_SHORT);
        task.running = true;
        assertThat(check(context, plain).outcome())
                .as("up, it holds its memory")
                .isEqualTo(StartCheck.Outcome.NO_AGENT);
    }

    // Harm: every start over the daemon reads its project and screens its given files twice.
    @Test
    void whereAnyTaskFitsTheDaemonsQuestionReadsNothingOfTheStart() throws Exception {
        final java.util.concurrent.atomic.AtomicInteger read =
                new java.util.concurrent.atomic.AtomicInteger();
        final PoreloContext context =
                StartRunPinTest.context(runner, dir)
                        .withProjectReader(
                                org.fuin.porelo.core.project.file.ProjectReader.placing(
                                        project -> {
                                            read.incrementAndGet();
                                            return project;
                                        }));
        StartRunPinTest.projectFile(dir, StartRunPinTest.MINIMAL);
        final TaskLaunch launch = launch(context, launchRequest());

        assertThat(launch.memoryRefusal()).as("a machine without a bound").isEmpty();
        MemorySlice.free(context, 512);
        assertThat(launch.memoryRefusal()).as("a bound with room").isEmpty();
        assertThat(read).as("times the project was read").hasValue(0);

        MemorySlice.free(context, 100);
        assertThat(launch.memoryRefusal()).as("no room").isPresent();
        assertThat(read.get()).as("read for its limit").isPositive();
    }

    @Test
    void aDryRunMakesNoTaskAndIsNotWeighed() throws Exception {
        final Case asked = maySucceedLater().findFirst().orElseThrow();
        final PoreloContext context = machine(asked);
        StartRunPinTest.installStub(context);
        MemorySlice.free(context, 100);
        final TaskLaunch launch =
                launch(context, launchRequest().agentName(FixtureAgent.name()).dryRun(true));

        assertThat(launch.memoryRefusal()).isEmpty();
        assertThat(started(launch)).isInstanceOf(StartResult.Previewed.class);
    }

    private PoreloContext machine(final Case asked) throws IOException {
        final PoreloContext context = StartRunPinTest.context(runner, dir);
        Files.createDirectories(dir.resolve("work"));
        StartRunPinTest.projectFile(dir, StartRunPinTest.MINIMAL + asked.project());
        asked.obstacle().put(context, dir);
        return context;
    }

    private StartCheck.Result check(final PoreloContext context, final Case asked) {
        return StartCheck.check(
                context,
                asked.check()
                        .of(
                                StartCheckRequest.builder()
                                        .projectFile(dir.resolve("project.yml"))
                                        .taskName("t1")
                                        .agentName(null)
                                        .providerName(null)
                                        .credentialType(null)
                                        .repository("acme")
                                        .needsRepository(true),
                                dir)
                        .build());
    }

    private StartRefusal refused(final PoreloContext context, final Case asked) {
        return refusal(context, asked).reason();
    }

    private StartResult.Refused refusal(final PoreloContext context, final Case asked) {
        final StartResult result = started(launch(context, asked));
        assertThat(result).isInstanceOf(StartResult.Refused.class);
        return (StartResult.Refused) result;
    }

    private static StartResult started(final TaskLaunch launch) {
        final PrintWriter nowhere = new PrintWriter(new StringWriter());
        return launch.launch(
                new PrintedNotices(nowhere, nowhere),
                running -> {
                    throw new AssertionError("a refused start must never be handed over");
                });
    }

    private TaskLaunch launch(final PoreloContext context, final Case asked) {
        return launch(context, asked.launch().of(launchRequest(), dir));
    }

    private static TaskLaunch launch(
            final PoreloContext context, final LaunchRequest.Builder request) {
        return new TaskLaunch(
                context,
                request.build(),
                new StartSteps(step -> {}, new PrintWriter(new StringWriter())),
                new HostPerson(context),
                null);
    }

    private LaunchRequest.Builder launchRequest() {
        return StartRunPinTest.request(dir.resolve("project.yml"));
    }

    /** Installs the agent with a provider whose token Porelo brokers, so it needs one. */
    private static void brokered(final PoreloContext context) throws IOException {
        StartRunPinTest.installStub(context);
        Files.writeString(
                context.paths().xdg().data().resolve("providers/preview.yaml"),
                "token_env: {_default: PREVIEW_TOKEN}\n",
                java.nio.file.StandardOpenOption.APPEND);
    }

    private static LaunchRequest.Builder unattended(final LaunchRequest.Builder launch) {
        return launch.agentName(FixtureAgent.name())
                .mode(TaskMode.UNATTENDED)
                .prompt("echo marker");
    }

    private static List<ChosenSource> sources() {
        return List.of(
                new ChosenSource("https://forge.example/you/one.git", null, "one"),
                new ChosenSource("https://forge.example/you/two.git", null, "two"));
    }

    private static NewCheckout checkout(final Path dir) {
        return new NewCheckout(dir.resolve("work").toString(), "both");
    }
}
