package org.fuin.porelo.app.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.fuin.porelo.app.TaskIdentityFixture;
import org.fuin.porelo.app.account.NeedCredentials;
import org.fuin.porelo.app.account.PoreloBinary;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.taskstate.TaskHelpers;
import org.fuin.porelo.app.taskstate.TaskLifecycle;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.project.Builds;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.core.project.SecurityClass;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.gate.SubtreeRelease;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.Sidecar;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Each source a task was released to is followed by a helper of its own, started by that release,
 * and the task counts as built over all of them.
 */
class SourceBuildsTest {

    private static final String TASK = "porelo-demo-fix";

    private static final String ID = "0123456789ab";

    private static final String SECRET = "stub-secret-value";

    private static final String REVIEWED = "1".repeat(40);

    private static final String PUSHED = "2".repeat(40);

    private static final SubtreeSources.Build KEPT =
            new SubtreeSources.Build("stub-ci", "https://ci.example/", null, "ci-entry", "all");

    /** A name no file may have, and letters outside ASCII. */
    private static final TaskSources.Source SPACED =
            source("docs/with space \u00fc", "https://ci.example/docs.git", KEPT);

    private static final TaskSources.Source LIB =
            source("lib", "git@ci.example:team/lib.git", KEPT);

    private static final TaskSources.Source UNREAD =
            source("other", "https://elsewhere.example/x.git", null);

    private static final TaskSources SOURCES =
            new TaskSources("c".repeat(40), List.of(SPACED, LIB, UNREAD));

    @TempDir Path dir;

    private PoreloContext context;

    private Path state;

    private Path mirror;

    private String previous;

    private final Map<String, SubtreeRelease.State> ends = new LinkedHashMap<>();

    /** The runtime the task runs on. */
    private final RecordingRuntime runtime = new RecordingRuntime();

    /** The project whose task is followed. */
    private String owner = "demo";

    @BeforeEach
    void aRunningTaskOnThreeSources() throws Exception {
        final RecordingRuntime.Task running = new RecordingRuntime.Task(TASK, ID);
        running.running = true;
        running.labels.putAll(
                Map.of(
                        Sidecar.PROJECT_LABEL,
                        "demo",
                        Sidecar.CLASS_LABEL,
                        "online",
                        Sidecar.REPOSITORY_LABEL,
                        "demo",
                        Sidecar.TASK_LABEL,
                        "fix"));
        runtime.state().tasks.put(TASK, running);
        context =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(
                                        new XdgPaths(
                                                dir.resolve("config"),
                                                dir.resolve("data"),
                                                dir.resolve("state"),
                                                dir.resolve("run"),
                                                dir),
                                        dir.resolve("bin")),
                                arguments -> 0,
                                name -> "CI_TOKEN".equals(name) ? SECRET : null)
                        .withRuntimes(settings -> runtime);
        project("online", "");
        TaskIdentityFixture.running(context.paths(), TASK, "demo", "fix", ID);
        state = context.paths().tasks().containerState(TASK);
        mirror = GateSupport.mirror(context, "demo", "demo");
        SOURCES.writeTo(state);
        SOURCES.writeForGate(mirror, "fix");
        new TaskHelpers(
                        List.of(
                                new TaskHelpers.Helper(
                                        "gate", List.of("gate"), Map.of(), TaskHelpers.AFTER)))
                .writeTo(state);
        adapter("stub-ci");
        credential("ci-entry", "stub-ci", "https://ci.example/");
        // Stays until it is stopped, as the real helper does.
        final Path helper =
                Files.writeString(
                        dir.resolve("recording-porelo"),
                        """
                        #!/bin/sh
                        # Moved into place, so whoever finds it finds all of it.
                        printf '%%s\\n' "$@" > '%1$s/staged-'$$
                        mv -- '%1$s/staged-'$$ '%1$s/called-'$$
                        exec sleep 60
                        """
                                .formatted(dir));
        helper.toFile().setExecutable(true);
        previous = System.getProperty(PoreloBinary.NAMED);
        System.setProperty(PoreloBinary.NAMED, helper.toString());
    }

    @AfterEach
    void noHelperOutlivesItsTest() {
        TaskLifecycle.stopHelpers(state);
        if (previous == null) {
            System.clearProperty(PoreloBinary.NAMED);
        } else {
            System.setProperty(PoreloBinary.NAMED, previous);
        }
    }

    @Test
    void eachPushedSourceGetsOneHelperAtItsReleaseAndNoneBefore() throws Exception {
        assertThat(helpers()).as("nothing is at the sources before a release").isEmpty();

        release();
        final List<ProcessHandle> first = TaskLifecycle.running(state);
        release();

        assertThat(helpers())
                .as("the source nothing reads has none")
                .containsExactlyInAnyOrder(name(SPACED), name(LIB));
        assertThat(TaskLifecycle.running(state))
                .as("a second release starts none again")
                .containsExactlyInAnyOrderElementsOf(first);
        assertThat(command(SPACED))
                .contains("--source=docs/with space \u00fc", "--builds-only")
                .containsSequence("--branch", "porelo/fix")
                .containsSequence("--upstream", "https://ci.example/docs.git")
                .containsSequence("--credential", "ci-entry")
                .as("a failed job's log alone, whatever the kept source names")
                .containsSequence("--logs", "failure");
        assertThat(name(SPACED)).matches("builds-0-[0-9a-f]{12}");
    }

    @Test
    void eachHelperIsToldTheNameItRecordsItselfUnderAndNoTraceOfAnother() throws Exception {
        final Path told = dir.resolve("told");
        final Path helper = Path.of(System.getProperty(PoreloBinary.NAMED));
        Files.writeString(
                helper,
                Files.readString(helper)
                        .replace(
                                "exec sleep",
                                "env > '%1$s.staged'\nmv -- '%1$s.staged' '%1$s'\nexec sleep"
                                        .formatted(told)));

        release();

        final long until = System.nanoTime() + java.time.Duration.ofSeconds(10).toNanos();
        while (System.nanoTime() < until && !Files.exists(told)) {
            Thread.sleep(20);
        }
        assertThat(Files.readAllLines(told))
                .contains("OTEL_SERVICE_NAME=porelo-builds")
                .noneMatch(line -> line.startsWith("TRACEPARENT="));
    }

    @Test
    void theCredentialsValueIsInNoCommandAndNoFile() throws Exception {
        // Late, as on a busy machine: a helper goes on by itself after the release.
        final Path helper = Path.of(System.getProperty(PoreloBinary.NAMED));
        Files.writeString(helper, Files.readString(helper).replace("mv --", "sleep 0.3\nmv --"));

        release();

        assertThat(helpers()).hasSize(2);
        command(SPACED);
        command(LIB);
        final List<String> read = new ArrayList<>();
        try (Stream<Path> files = Files.walk(dir)) {
            for (final Path file : files.filter(Files::isRegularFile).toList()) {
                assertThat(new String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1))
                        .as(file.toString())
                        .doesNotContain(SECRET);
                read.add(file.getFileName().toString());
            }
        }
        assertThat(read)
                .as("what each of the two helpers was called with is among the files read")
                .filteredOn(name -> name.startsWith("called-"))
                .hasSize(2);
    }

    @Test
    void anUnchangedSourceIsNotFollowed() {
        ends.put("lib", SubtreeRelease.State.UNCHANGED);

        release();

        assertThat(helpers()).containsExactly(name(SPACED));
        assertThat(row("lib")).containsEntry("buildReader", "").containsEntry("buildProblem", "");
    }

    @ParameterizedTest
    @CsvSource({"guarded", "offline"})
    void noOtherClassFollowsASource(final String securityClass) throws Exception {
        project(securityClass, "");

        release();

        assertThat(helpers()).isEmpty();
        assertThat(state.resolve(TaskBuilds.READER_FILE)).doesNotExist();
        assertThat(task())
                .as("the row goes by the class the helpers go by, not by the one at the start")
                .doesNotContainKey("built");
        assertThat(row("lib")).containsEntry("buildReader", "").containsEntry("buildProblem", "");
    }

    // Harm: an online task of 'default' is listed as if nothing followed its pushes, or a guarded
    // one as if something did, since both share the project's file.
    @ParameterizedTest
    @CsvSource({"ONLINE, true", "GUARDED, false"})
    void aTaskOfDefaultIsListedByTheClassItsStartRecorded(
            final org.fuin.porelo.core.project.SecurityClass started, final boolean followed)
            throws Exception {
        owner = "default";
        final String container = "porelo-default-fix";
        final RecordingRuntime.Task online = new RecordingRuntime.Task(container, ID);
        online.running = true;
        online.labels.putAll(runtime.state().tasks.remove(TASK).labels);
        online.labels.put(Sidecar.PROJECT_LABEL, owner);
        runtime.state().tasks.put(container, online);
        TaskIdentityFixture.running(context.paths(), container, owner, "fix", ID);
        state = context.paths().tasks().containerState(container);
        SOURCES.writeTo(state);
        mirror = GateSupport.mirror(context, "default", "demo");
        SOURCES.writeForGate(mirror, "fix");
        new WorkTarget(WorkTarget.Kind.FORGE, "https://ci.example/demo.git", "porelo/fix", started)
                .writeTo(state);

        release();

        assertThat(helpers()).as("the helpers of %s", task()).hasSize(followed ? 2 : 0);
        assertThat(task().containsKey("built")).as("the row %s", task()).isEqualTo(followed);
    }

    @Test
    void oneSourcesMissingCredentialLeavesTheOthersFollowedAndSaysWhich() throws Exception {
        final TaskSources.Source lacking =
                source(
                        "lib",
                        "https://nocred.example/lib.git",
                        new SubtreeSources.Build(
                                "stub-ci", "https://nocred.example/", null, "no-entry", null));
        final TaskSources sources = new TaskSources("c".repeat(40), List.of(SPACED, lacking));
        sources.writeTo(state);
        sources.writeForGate(mirror, "fix");

        release();

        assertThat(helpers()).containsExactly(SourceBuilds.helper(sources, SPACED));
        assertThat(row("lib"))
                .containsEntry("buildReader", "stub-ci")
                .containsKey("buildsCredential")
                .extractingByKey("buildProblem")
                .asString()
                .contains("cannot be read");
        assertThat(row(SPACED.directory())).containsEntry("buildProblem", "");

        credential("no-entry", "stub-ci", "https://nocred.example/");
        release();

        assertThat(helpers())
                .as("the next push follows it once the credential is there")
                .contains(SourceBuilds.helper(sources, lacking));
        assertThat(row("lib"))
                .containsEntry("buildProblem", "")
                .doesNotContainKey("buildsCredential");
    }

    @Test
    void theTasksEndStopsThemAndAResumeBringsBackWhatWasPushedTo() throws Exception {
        release();
        assertThat(TaskHelpers.readFrom(state).helpers())
                .as("a resume waits for each helper named here, and fails without it")
                .extracting(TaskHelpers.Helper::name)
                .containsExactly("gate");

        assertThat(TaskLifecycle.stopHelpers(state)).isEqualTo(2);
        assertThat(helpers()).isEmpty();

        SourceBuilds.resumed(context, "demo", "demo", "fix", TASK);

        assertThat(TaskLifecycle.running(state)).hasSize(2);
    }

    @Test
    void aHelperFollowsTheRunItWasStartedForAndAResumedOneTheRunAfterIt() throws Exception {
        release();
        final String first = "--run=" + context.containers().markOf(TASK).orElseThrow().value();
        assertThat(command(SPACED)).as("bound to the run its release found").contains(first);
        TaskLifecycle.stopHelpers(state);
        try (Stream<Path> files = Files.list(dir)) {
            for (final Path file :
                    files.filter(each -> each.getFileName().toString().startsWith("called-"))
                            .toList()) {
                Files.delete(file);
            }
        }
        // Stopped and started again under the same name: another run.
        context.containers().stop(TASK);
        context.containers().start(TASK);

        SourceBuilds.resumed(context, "demo", "demo", "fix", TASK);

        final String later = "--run=" + context.containers().markOf(TASK).orElseThrow().value();
        assertThat(later).isNotEqualTo(first);
        assertThat(command(SPACED)).contains(later).doesNotContain(first);
    }

    @Test
    void aResumeWhoseRunCannotBeReadStartsNoHelper() throws Exception {
        release();
        TaskLifecycle.stopHelpers(state);
        runtime.state().refusing.put("markOf", "runtime is offline");

        SourceBuilds.resumed(context, "demo", "demo", "fix", TASK);

        assertThat(helpers()).as("none follows a run it could not be told").isEmpty();
    }

    @Test
    void aSourcesHelperThatDoesNotComeUpFailsNoResume() throws Exception {
        release();
        TaskLifecycle.stopHelpers(state);
        Files.delete(
                context.paths().adapterRoots().getFirst().resolve("stub-ci").resolve("adapter"));

        SourceBuilds.resumed(context, "demo", "demo", "fix", TASK);

        assertThat(helpers()).as("its adapter is gone").isEmpty();
        assertThat(row("lib").get("buildProblem")).asString().isNotEmpty();

        adapter("stub-ci");
        System.setProperty(PoreloBinary.NAMED, dir.resolve("no-such-program").toString());
        SourceBuilds.resumed(context, "demo", "demo", "fix", TASK);

        // What wraps a helper starts and ends by itself when its program is missing.
        final long until = System.nanoTime() + java.time.Duration.ofSeconds(20).toNanos();
        while ("".equals(row("lib").get("buildProblem")) && System.nanoTime() < until) {
            Thread.sleep(20);
        }
        assertThat(row("lib").get("buildProblem")).asString().contains("is not running");
    }

    @ParameterizedTest
    @CsvSource({"REFUSED", "UNCERTAIN"})
    void aSourcePushedToBeforeIsFollowedWhateverBecameOfItsLatestRelease(
            final SubtreeRelease.State latest) {
        release();
        ends.put("lib", latest);
        release();
        TaskLifecycle.stopHelpers(state);

        assertThat(row("lib").get("buildProblem")).asString().contains("is not running");

        SourceBuilds.resumed(context, "demo", "demo", "fix", TASK);

        assertThat(helpers()).contains(name(LIB));
        assertThat(row("lib")).containsEntry("buildProblem", "");
    }

    @ParameterizedTest
    @CsvSource({"REFUSED", "UNCERTAIN"})
    void aSourceTheWorkDidNotReachKeepsTheTaskFromCountingAsBuilt(final SubtreeRelease.State first)
            throws Exception {
        ends.put("lib", first);
        release();

        new TaskBuilds(context.paths().tasks())
                .write(TASK, SPACED.directory(), seen(PUSHED, "success"));

        assertThat(task()).containsEntry("built", "pending");
    }

    @Test
    void workReleasedAfterItsTaskIsGoneStartsNothing() throws Exception {
        new TaskSources("d".repeat(40), List.of(UNREAD)).writeTo(state);

        release();

        assertThat(helpers()).as("another task took the name").isEmpty();
    }

    @Test
    void theProjectsBuildsServeTheAddressesTheyReadAndTheKeptOnesTheRest() throws Exception {
        final String builds =
                """
                builds:
                  adapter: project-ci
                  address: https://ci.example/
                """;
        final Project project = project("online", builds);

        assertThat(SourceBuilds.reading(context, project, LIB))
                .as("the project's come first")
                .isEqualTo(
                        new Builds("project-ci", "https://ci.example/", "", Builds.FAILURE, null));
        final TaskSources.Source elsewhere =
                source(
                        "x",
                        "https://elsewhere.example/x.git",
                        new SubtreeSources.Build(
                                "stub-ci", "https://elsewhere.example/", null, null, null));
        assertThat(SourceBuilds.reading(context, project, elsewhere).adapter())
                .isEqualTo("stub-ci");
        assertThatThrownBy(() -> SourceBuilds.reading(context, project, UNREAD))
                .isInstanceOf(ProjectException.class)
                .hasMessageNotContaining("elsewhere.example");
        assertThatThrownBy(
                        () ->
                                SourceBuilds.reading(
                                        context,
                                        project,
                                        source("x", "https://elsewhere.example/x.git", KEPT)))
                .as("a credential of one host is never lent for another's repository")
                .isInstanceOf(ProjectException.class);
    }

    @ParameterizedTest
    @CsvSource({
        "https://ci.example/, https://ci.example/a.git, true",
        "https://ci.example/, https://CI.example:443/a.git, true",
        "https://ci.example/, https://ci.example:8443/a.git, false",
        "https://ci.example:8443/, https://ci.example:8443/a.git, true",
        "https://ci.example:8443/, ssh://git@ci.example:2222/a.git, true",
        "https://ci.example/, git@ci.example:team/a.git, true",
        "https://ci.example/, https://ci.example.org/a.git, false",
        "https://ci.example/, https://sub.ci.example/a.git, false",
        "https://ci.example/, /srv/ci.example/a.git, false",
        "http://127.0.0.1:3000/, http://127.0.0.1:3000/a.git, true",
        "http://127.0.0.1:3000/, https://127.0.0.1:3000/a.git, false"
    })
    void anInstanceServesTheRepositoriesAtItAlone(
            final String instance, final String repository, final boolean serves) {
        assertThat(SourceBuilds.serves(instance, repository)).isEqualTo(serves);
    }

    @Test
    void theTaskIsBuiltOnceEachFollowedSourcesNewestCommitIs() throws Exception {
        assertThat(task()).as("before the first release").doesNotContainKey("built");
        release();
        final TaskBuilds builds = new TaskBuilds(context.paths().tasks());
        assertThat(task()).containsEntry("built", "pending");

        builds.write(TASK, SPACED.directory(), seen(PUSHED, "success"));
        assertThat(task()).as("the other's is not there yet").containsEntry("built", "pending");

        builds.write(TASK, "lib", seen(PUSHED, "queued"));
        assertThat(task()).containsEntry("built", "pending");

        builds.write(TASK, "lib", seen(PUSHED, "failure"));
        assertThat(task()).containsEntry("built", "failure");
        assertThat(row("lib").get("builds")).asList().hasSize(1);

        builds.write(TASK, "lib", seen(PUSHED, "success"));
        assertThat(task())
                .as("the source nothing reads is left out and says so")
                .containsEntry("built", "success");
        assertThat(row("other").get("buildProblem"))
                .asString()
                .contains("nothing reads its builds");
    }

    @Test
    void anEarlierPushesVerdictNeverStandsForTheNewest() {
        final Map<String, SourceReleases.Push> pushes =
                Map.of("lib", push("lib", SubtreeRelease.State.PUSHED));

        assertThat(
                        SourceBuilds.built(
                                pushes,
                                Map.of("lib", view(false, seen(REVIEWED, "failure"))),
                                null))
                .as("red, then fixed: the fix's own build decides")
                .isEqualTo("pending");
        assertThat(
                        SourceBuilds.built(
                                pushes,
                                Map.of(
                                        "lib",
                                        view(
                                                false,
                                                seen(PUSHED, "success"),
                                                seen(REVIEWED, "failure"))),
                                null))
                .isEqualTo("success");
    }

    @Test
    void theCheckoutsOwnRepositoryCountsWhereItsBuildsAreFollowed() {
        final Map<String, SourceReleases.Push> pushes =
                Map.of("lib", push("lib", SubtreeRelease.State.PUSHED));
        final Map<String, TaskBuilds.SourceView> green =
                Map.of("lib", view(false, seen(PUSHED, "success")));

        assertThat(SourceBuilds.built(pushes, green, "")).isEqualTo("pending");
        assertThat(SourceBuilds.built(pushes, green, "cancelled")).isEqualTo("failure");
        assertThat(SourceBuilds.built(pushes, green, "success")).isEqualTo("success");
        assertThat(SourceBuilds.built(pushes, Map.of("lib", view(true)), null))
                .as("no build is followed at all")
                .isNull();
        assertThat(
                        SourceBuilds.built(
                                Map.of("lib", push("lib", SubtreeRelease.State.REFUSED)),
                                green,
                                null))
                .as("newer work did not reach a source pushed to before")
                .isEqualTo("pending");
    }

    @Test
    void aCheckoutPoreloMadeHasNoRepositoryOfItsOwnToFollow() throws Exception {
        project(
                "online",
                """
                builds:
                  adapter: stub-ci
                  address: https://ci.example/
                """);
        assertThat(task().get("buildProblem"))
                .as("the checkout of a repository a forge builds")
                .asString()
                .contains("has not started");

        new MadeCheckouts(context)
                .keep(new MadeCheckouts.Made(dir.resolve("made").toString(), "demo", "demo"));
        release();

        assertThat(task()).containsEntry("buildReader", "").containsEntry("buildProblem", "");
        assertThat(row("lib")).containsEntry("buildReader", "stub-ci");
        assertThat(task()).containsEntry("built", "pending");
    }

    @Test
    void aHelperGetsNothingOfTheGateThatStartsIt() {
        final Map<String, String> environment =
                new LinkedHashMap<>(
                        Map.of(
                                "PORELO_GATE_TOKEN",
                                "marker",
                                "PORELO_GATE_UPSTREAM",
                                "x",
                                "A",
                                "b"));

        SourceBuilds.withoutTheGates(environment);

        assertThat(environment).isEqualTo(Map.of("A", "b"));
    }

    @Test
    void aSecondHelperOfOneSourceEndsWithoutTakingTheFirstsPlace() throws Exception {
        final Path pid = state.resolve(name(LIB) + ".pid");
        final java.util.concurrent.CountDownLatch held = new java.util.concurrent.CountDownLatch(1);
        final java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
        final Thread first =
                Thread.ofPlatform()
                        .start(
                                () -> {
                                    try {
                                        org.fuin.porelo.app.account.FileLocks.holdingInside(
                                                state.resolve("b1.lock"),
                                                () -> {
                                                    held.countDown();
                                                    try {
                                                        done.await();
                                                    } catch (final InterruptedException ex) {
                                                        Thread.currentThread().interrupt();
                                                    }
                                                    return pid;
                                                });
                                    } catch (final IOException ex) {
                                        throw new java.io.UncheckedIOException(ex);
                                    }
                                });
        try {
            held.await();

            assertThat(watch("lib", LIB.address(), pid)).isZero();

            assertThat(pid).as("it never named itself the helper").doesNotExist();
        } finally {
            done.countDown();
            first.join();
        }
    }

    @Test
    void aHelperFollowsOnlyASourceItsTasksStartRecorded() {
        final Path pid = state.resolve(name(LIB) + ".pid");

        assertThat(watch("unknown", LIB.address(), pid)).isEqualTo(1);
        assertThat(watch("lib", "https://elsewhere.example/lib.git", pid)).isEqualTo(1);

        assertThat(pid).doesNotExist();
    }

    private int watch(final String directory, final String address, final Path pid) {
        final org.fuin.porelo.app.task.TaskWatchBuildsCommand command =
                new org.fuin.porelo.app.task.TaskWatchBuildsCommand();
        command.setContext(context);
        return new picocli.CommandLine(command)
                .setErr(new java.io.PrintWriter(new java.io.StringWriter()))
                .execute(
                        TASK,
                        "--source=" + directory,
                        "--builds-only",
                        "--branch",
                        "porelo/fix",
                        "--upstream",
                        address,
                        "--forge",
                        "stub-ci",
                        "--address",
                        "https://ci.example/",
                        "--pid-file",
                        pid.toString());
    }

    @Test
    void whatAHelperSaysAsItComesUpIsNotTakenBack() throws Exception {
        final TaskBuilds builds = new TaskBuilds(context.paths().tasks());
        builds.source(
                TASK,
                "lib",
                new TaskBuilds.SourceView("stub-ci", "an earlier one", true, List.of(), null));
        final List<String> met = new java.util.ArrayList<>();

        SourceBuilds.launched(
                builds,
                TASK,
                "lib",
                "stub-ci",
                () -> {
                    met.add(builds.source(TASK, "lib").problem());
                    builds.source(
                            TASK,
                            "lib",
                            new TaskBuilds.SourceView(
                                    "stub-ci", "it speaks another version", true, List.of(), null));
                });

        assertThat(met).as("the earlier problem is gone before it starts").containsExactly("");
        assertThat(builds.source(TASK, "lib").problem()).isEqualTo("it speaks another version");
    }

    @Test
    void aHelperThatEndedWhileItsTaskRunsIsNamed() {
        release();
        TaskLifecycle.stopHelpers(state);

        assertThat(row("lib").get("buildProblem")).asString().contains("is not running");
        assertThat(task()).containsEntry("built", "pending");
    }

    private static final String PROJECTS_BUILDS =
            """
            builds:
              adapter: stub-ci
              address: https://ci.example/
            """;

    @Test
    void aCredentialForAPartReadsTheSourcesInItAndTheOthersSayWhy() throws Exception {
        project("online", PROJECTS_BUILDS);
        new CredentialDeclarations(context).forget("ci-entry");
        credential("team-entry", "stub-ci", "https://ci.example/", "team");
        final TaskSources.Source one = source("one", "https://ci.example/team/one.git", null);
        final TaskSources.Source two = source("two", "git@ci.example:team/two.git", null);
        final TaskSources.Source outside =
                source("outside", "https://ci.example/teamwork/x.git", null);
        final TaskSources sources = new TaskSources("c".repeat(40), List.of(one, two, outside));
        sources.writeTo(state);
        sources.writeForGate(mirror, "fix");

        release();

        assertThat(helpers())
                .containsExactlyInAnyOrder(
                        SourceBuilds.helper(sources, one), SourceBuilds.helper(sources, two));
        assertThat(row("one")).containsEntry("buildProblem", "");
        assertThat(row("two")).containsEntry("buildProblem", "");
        assertThat(row("outside"))
                .extractingByKey("buildProblem")
                .asString()
                .contains("cannot be read")
                .contains("https://ci.example/teamwork/x");
    }

    @Test
    void theStatusSaysOfEachSourceWhatTheListingDoes() throws Exception {
        release();
        final java.io.StringWriter said = new java.io.StringWriter();
        final picocli.CommandLine cli = org.fuin.porelo.app.PoreloCli.commandLine(context);
        cli.setOut(new java.io.PrintWriter(said));

        assertThat(cli.execute("task", "status", TASK, "--json")).isZero();

        final Object sources =
                ((Map<?, ?>) org.fuin.porelo.contracts.base.Json.parse(said.toString()))
                        .get("sources");
        assertThat(sources)
                .isEqualTo(
                        org.fuin.porelo.contracts.base.Json.parse(
                                org.fuin.porelo.contracts.base.Json.write(task().get("sources"))));
        assertThat(String.valueOf(sources))
                .contains("nothing reads its builds")
                .contains("buildReader=stub-ci");
    }

    private void release() {
        new SourceReleases(
                        (source, reviewed, sent, journal) ->
                                new SubtreeRelease.Result(
                                        ends.getOrDefault(
                                                source.directory(), SubtreeRelease.State.PUSHED),
                                        ends.containsKey(source.directory()) ? "" : PUSHED,
                                        ""),
                        Clock.systemUTC(),
                        (task, source) -> SourceBuilds.follow(context, owner, task, source))
                .release(mirror, "fix", REVIEWED);
    }

    private Map<String, Object> task() {
        final TaskInventory inventory = new TaskInventory(TaskInventory.Parts.of(context), null);
        return inventory.row(inventory.tasks().getFirst());
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> row(final String directory) {
        return ((List<Map<String, Object>>) task().get("sources"))
                .stream()
                        .filter(each -> directory.equals(each.get("directory")))
                        .findFirst()
                        .orElseThrow();
    }

    private static String name(final TaskSources.Source source) {
        return SourceBuilds.helper(SOURCES, source);
    }

    private List<String> helpers() {
        try (Stream<Path> files = Files.list(state)) {
            return files.map(each -> each.getFileName().toString())
                    .filter(each -> each.endsWith(".pid"))
                    .map(each -> each.substring(0, each.length() - ".pid".length()))
                    .toList();
        } catch (final IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
    }

    /** What the helper of a source was called with, as it wrote that down itself. */
    private List<String> command(final TaskSources.Source source) throws Exception {
        final long until = System.nanoTime() + java.time.Duration.ofSeconds(20).toNanos();
        while (System.nanoTime() < until) {
            try (Stream<Path> files = Files.list(dir)) {
                for (final Path file :
                        files.filter(each -> each.getFileName().toString().startsWith("called-"))
                                .toList()) {
                    final String called = Files.readString(file);
                    if (called.endsWith("\n")
                            && called.contains("--source=" + source.directory() + "\n")) {
                        return called.lines().toList();
                    }
                }
            }
            Thread.sleep(10);
        }
        throw new AssertionError("no helper was started for " + source.directory());
    }

    private Project project(final String securityClass, final String builds) throws IOException {
        final Path file = context.paths().projects().defaultProjectFile("demo");
        Files.createDirectories(file.getParent());
        Files.writeString(
                file,
                """
                project:
                  name: demo
                  security_class: %s
                %s
                image:
                  from: ubuntu:24.04
                %s"""
                        .formatted(
                                securityClass,
                                // An offline project's file may name no address.
                                "offline".equals(securityClass)
                                        ? ""
                                        : "  upstream: https://forge.example/demo.git",
                                builds));
        return ProjectReader.plain().read(file);
    }

    private void adapter(final String name) throws IOException {
        final Path adapter =
                Files.createDirectories(context.paths().adapterRoots().getFirst().resolve(name));
        Files.setPosixFilePermissions(adapter, PosixFilePermissions.fromString("rwxr-xr-x"));
        Files.writeString(adapter.resolve("adapter"), "#!/bin/sh\nexit 1\n");
        Files.setPosixFilePermissions(
                adapter.resolve("adapter"), PosixFilePermissions.fromString("rwxr-xr-x"));
    }

    private void credential(final String id, final String adapter, final String address)
            throws IOException {
        credential(id, adapter, address, null);
    }

    private void credential(
            final String id, final String adapter, final String address, final String part)
            throws IOException {
        new CredentialDeclarations(context)
                .recordOnly(
                        new Credential(
                                id,
                                new Credential.Instance(adapter, address, part),
                                null,
                                NeedCredentials.PERSON,
                                null,
                                "token",
                                Map.of(),
                                Map.of(),
                                Credential.Source.ENVIRONMENT,
                                "CI_TOKEN",
                                null,
                                false));
    }

    private static TaskSources.Source source(
            final String directory, final String address, final SubtreeSources.Build build) {
        return new TaskSources.Source(
                directory, address, "porelo/fix", true, "a".repeat(40), "b".repeat(40), build);
    }

    private static TaskBuilds.Seen seen(final String commit, final String verdict) {
        return new TaskBuilds.Seen(commit, verdict, List.of(), "2026-01-01T00:00:00Z", "", ID);
    }

    private static TaskBuilds.SourceView view(
            final boolean unread, final TaskBuilds.Seen... builds) {
        return new TaskBuilds.SourceView("stub-ci", "", unread, List.of(builds), null);
    }

    private static SourceReleases.Push push(
            final String directory, final SubtreeRelease.State state) {
        return new SourceReleases.Push(
                directory,
                "https://ci.example/a.git",
                "porelo/fix",
                state,
                state == SubtreeRelease.State.PUSHED ? PUSHED : "",
                "",
                "");
    }

    @Test
    void onlyAnOnlineProjectsSourcesAreFollowed() {
        assertThat(Stream.of(SecurityClass.values()).filter(SourceBuilds::follows))
                .containsExactly(SecurityClass.ONLINE);
        assertThat(SourceBuilds.follows(null)).isFalse();
    }
}
