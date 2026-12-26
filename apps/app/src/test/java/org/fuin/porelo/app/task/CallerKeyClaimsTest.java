package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.fuin.porelo.app.LegacyTaskFixture;
import org.fuin.porelo.app.NoPodman;
import org.fuin.porelo.app.OwnPorelo;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.messaging.HostPerson;
import org.fuin.porelo.app.model.RunPlace;
import org.fuin.porelo.app.model.StartSteps;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.gate.review.TaskParts;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.TaskMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

/**
 * A caller's key names one task of the project for ever: the claim is made under the account's name
 * lock before anything is made, kept through a crash of nothing but a start that made its task, and
 * freed by a start that made nothing.
 */
@ExtendWith({OwnPorelo.class, NoPodman.class})
class CallerKeyClaimsTest {

    private static final String PROJECT_FILE =
            """
            project: {name: p, security_class: guarded}
            image: {from: 'ubuntu:24.04'}
            """;

    private static final String CONTAINER = "porelo-p-work";

    private static final String KEY = "offer 17/a";

    private final FakeCommandRunner runner =
            new FakeCommandRunner().answering("podman version", "5.8.1");

    @Test
    void twoStartsInParallelWithOneKeyMakeOneTask(@TempDir final Path dir) throws Exception {
        final PoreloContext context = context(dir);
        final CountDownLatch together = new CountDownLatch(2);
        final ExecutorService threads = Executors.newFixedThreadPool(2);
        try {
            final List<Future<String>> starts = new ArrayList<>();
            for (final String container : List.of("porelo-p-one", "porelo-p-two")) {
                starts.add(
                        threads.submit(
                                () -> {
                                    together.countDown();
                                    together.await();
                                    try {
                                        new CallerKeyClaims(context).claim("p", KEY, container);
                                        return "claimed";
                                    } catch (final CallerKeyClaims.Used used) {
                                        return "used by " + used.task;
                                    }
                                }));
            }
            final List<String> answers = new ArrayList<>();
            for (final Future<String> start : starts) {
                answers.add(start.get(30, TimeUnit.SECONDS));
            }

            assertThat(answers).filteredOn("claimed"::equals).hasSize(1);
            assertThat(answers)
                    .filteredOn(answer -> answer.startsWith("used by porelo-p-"))
                    .hasSize(1);
        } finally {
            threads.shutdownNow();
        }
    }

    @Test
    void aKeyOfARemovedTaskIsRefusedAndAnswersThatTask(@TempDir final Path dir) throws Exception {
        final PoreloContext context = context(dir);
        new CallerKeyClaims(context).claim("p", KEY, CONTAINER).made();
        // No container of that name is left in the runtime: the task was removed.

        assertThatThrownBy(() -> new CallerKeyClaims(context).claim("p", KEY, "porelo-p-other"))
                .isInstanceOfSatisfying(
                        CallerKeyClaims.Used.class,
                        used -> {
                            assertThat(used.task).isEqualTo(CONTAINER);
                            assertThat(used.ended).isTrue();
                            assertThat(used.startedAt).isNotBlank();
                            assertThat(used.getMessage()).contains(CONTAINER);
                        });
    }

    @Test
    void aKeyOfARunningTaskIsRefusedAsNotEnded(@TempDir final Path dir) throws Exception {
        final PoreloContext context = context(dir);
        recorded(context);
        runner.answering("ps", row("Up 4 minutes"));
        new CallerKeyClaims(context).claim("p", KEY, CONTAINER).made();

        assertThatThrownBy(() -> new CallerKeyClaims(context).claim("p", KEY, "porelo-p-other"))
                .isInstanceOfSatisfying(
                        CallerKeyClaims.Used.class,
                        used -> {
                            assertThat(used.task).isEqualTo(CONTAINER);
                            assertThat(used.ended).isFalse();
                        });
    }

    @Test
    void aKeyOfAnEndedTaskThatStillExistsIsRefusedAsEnded(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        recorded(context);
        runner.answering("ps", row("Exited (0)"));
        new CallerKeyClaims(context).claim("p", KEY, CONTAINER).made();

        assertThatThrownBy(() -> new CallerKeyClaims(context).claim("p", KEY, "porelo-p-other"))
                .isInstanceOfSatisfying(
                        CallerKeyClaims.Used.class, used -> assertThat(used.ended).isTrue());
    }

    @Test
    void aKeyIsOnlyTheProjectsOwn(@TempDir final Path dir) throws Exception {
        final PoreloContext context = context(dir);
        new CallerKeyClaims(context).claim("p", KEY, CONTAINER).made();

        assertThat(new CallerKeyClaims(context).claim("q", KEY, "porelo-q-work")).isNotNull();
    }

    @Test
    void aCrashAfterTheClaimAndBeforeTheContainerLeavesTheKeyFreeAtTheNextStart(
            @TempDir final Path dir) throws Exception {
        final PoreloContext context = context(dir);
        new CallerKeyClaims(context).claim("p", KEY, CONTAINER);
        // The start's process is gone, and its task was never made.
        diedWithoutMaking(context);

        assertThat(new CallerKeyClaims(context).claim("p", KEY, "porelo-p-other")).isNotNull();
    }

    @Test
    void aCrashAfterTheContainerAndBeforeItWasSaidMadeKeepsTheKey(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        new CallerKeyClaims(context).claim("p", KEY, CONTAINER);
        diedWithoutMaking(context);
        // The container exists: the start died between creating it and saying so.
        runner.answering("ps", row("Exited (137)"));

        assertThatThrownBy(() -> new CallerKeyClaims(context).claim("p", KEY, "porelo-p-other"))
                .isInstanceOfSatisfying(
                        CallerKeyClaims.Used.class,
                        used -> assertThat(used.task).isEqualTo(CONTAINER));
    }

    @Test
    void aClaimOfAStartThatStillRunsIsNotFreeBeforeItsTaskIsMade(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        new CallerKeyClaims(context).claim("p", KEY, CONTAINER);

        assertThatThrownBy(() -> new CallerKeyClaims(context).claim("p", KEY, "porelo-p-other"))
                .isInstanceOfSatisfying(
                        CallerKeyClaims.Used.class,
                        used -> {
                            assertThat(used.task).isEqualTo(CONTAINER);
                            assertThat(used.ended).as("it is still being made").isFalse();
                        });
    }

    @Test
    void aCrashAfterTheTaskWasMadeKeepsTheKey(@TempDir final Path dir) throws Exception {
        final PoreloContext context = context(dir);
        new CallerKeyClaims(context).claim("p", KEY, CONTAINER).made();
        diedWithoutMaking(context);

        assertThatThrownBy(() -> new CallerKeyClaims(context).claim("p", KEY, "porelo-p-other"))
                .isInstanceOf(CallerKeyClaims.Used.class);
    }

    @Test
    void aStartThatMadeNothingFreesItsClaim(@TempDir final Path dir) throws Exception {
        final PoreloContext context = context(dir);
        new CallerKeyClaims(context).claim("p", KEY, CONTAINER).free();

        assertThat(new CallerKeyClaims(context).claim("p", KEY, "porelo-p-other")).isNotNull();
    }

    @Test
    void aStartThatWasRefusedAfterItsClaimFreesItWithoutMakingAnything(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        // A vault nothing opens refuses the start once its name is reserved, before its task.
        Files.createDirectories(context.vault().path().getParent());
        context.vault().write(Map.of(), "test passphrase".toCharArray());
        final TaskLaunch launch = keyedLaunch(context, dir);

        final StartResult result = launch(launch);

        assertThat(result).isInstanceOf(StartResult.Refused.class);
        assertThat(launch.callerKeyUsed()).isNull();
        assertThat(new CallerKeyClaims(context).claim("p", KEY, "porelo-p-other")).isNotNull();
    }

    @Test
    void aStartWithAUsedKeyMakesNothingAndNamesTheTaskThatHoldsIt(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        new CallerKeyClaims(context).claim("p", KEY, "porelo-p-first").made();
        final TaskLaunch launch = keyedLaunch(context, dir);
        final StringWriter err = new StringWriter();

        final StartResult result =
                launch.launch(
                        new PrintedNotices(new PrintWriter(new StringWriter()), writer(err)),
                        running -> {
                            throw new AssertionError("a refused start must never run");
                        });

        assertThat(result.exitCode()).isEqualTo(65);
        assertThat(result)
                .isInstanceOfSatisfying(
                        StartResult.Refused.class,
                        refused ->
                                assertThat(refused.reason())
                                        .isEqualTo(StartRefusal.CALLER_KEY_USED));
        assertThat(err.toString()).contains("porelo-p-first").doesNotContain("Exception");
        assertThat(launch.callerKeyUsed()).isNotNull();
        assertThat(launch.callerKeyUsed().task).isEqualTo("porelo-p-first");
        assertThat(launch.callerKeyUsed().ended).isTrue();
        assertThat(context.paths().xdg().state().resolve("task-identities"))
                .as("not even the name was claimed")
                .doesNotExist();
    }

    @Test
    void aStartThatBringsAnExistingTaskBackWithItsOwnKeyIsNotRefused(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        installHooks(context);
        recorded(context);
        runner.answering("ps", row("Up 4 minutes"));
        new CallerKeyClaims(context).claim("p", KEY, CONTAINER).made();
        final Path files = Files.writeString(dir.resolve("project.yml"), PROJECT_FILE);
        final LaunchRequest launchRequest = request(files).build();
        final TaskLaunch launch =
                new TaskLaunch(
                        context,
                        launchRequest,
                        new StartSteps(step -> {}),
                        LaunchOptions.builder(launchRequest).keyedBy(KEY).build());
        final List<Notice> notices = new ArrayList<>();

        final LaunchExisting existing =
                launch.startExisting(
                        new StartNotices() {
                            @Override
                            public void notice(final Notice notice) {
                                notices.add(notice);
                            }

                            @Override
                            public void flush() {}

                            @Override
                            public void ended(final StartResult result) {}
                        },
                        false);

        assertThat(existing).isNotNull();
        assertThat(existing.reason())
                .as("the running task is answered as such, never as a used key")
                .isEqualTo(StartRefusal.TASK_RUNNING);
        assertThat(launch.callerKeyUsed()).isNull();
        assertThatThrownBy(() -> new CallerKeyClaims(context).claim("p", KEY, "porelo-p-other"))
                .as("and the claim stays as it was")
                .isInstanceOfSatisfying(
                        CallerKeyClaims.Used.class,
                        used -> assertThat(used.task).isEqualTo(CONTAINER));
    }

    @Test
    void theKeyOfATaskRemovedBeforeTheRecordsAreKeptAnyLongerIsFree(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        new CallerKeyClaims(context).claim("p", KEY, CONTAINER).made();
        final Path file = onlyClaim(context);
        final Map<?, ?> claim = (Map<?, ?>) Json.parse(Files.readString(file));
        final Map<String, Object> aged = new java.util.LinkedHashMap<>();
        claim.forEach((name, value) -> aged.put(String.valueOf(name), value));
        aged.put(
                "startedAt",
                java.time.Instant.now()
                        .minus(java.time.Duration.ofDays(context.account().keptDays() + 1))
                        .toString());
        Files.writeString(file, Json.write(aged));

        assertThat(new CallerKeyClaims(context).claim("p", KEY, "porelo-p-other")).isNotNull();
    }

    private StartResult launch(final TaskLaunch launch) {
        return launch.launch(
                new PrintedNotices(
                        new PrintWriter(new StringWriter()), new PrintWriter(new StringWriter())),
                running -> {
                    throw new AssertionError("a refused start must never run");
                });
    }

    private static PrintWriter writer(final StringWriter text) {
        return new PrintWriter(text, true);
    }

    private TaskLaunch keyedLaunch(final PoreloContext context, final Path dir) throws IOException {
        final Path file = Files.writeString(dir.resolve("project.yml"), PROJECT_FILE);
        final LaunchRequest launchRequest = request(file).dryRun(false).task("work").build();
        return new TaskLaunch(
                context,
                launchRequest,
                new StartSteps(step -> {}, new PrintWriter(new StringWriter())),
                new HostPerson(context),
                null,
                org.fuin.porelo.app.account.OrganizationProjects.of(context),
                context::agents,
                LaunchOptions.builder(launchRequest).keyedBy(KEY).build());
    }

    /** Makes the one claim's holder a process that no longer exists. */
    private static void diedWithoutMaking(final PoreloContext context) throws IOException {
        final Path file = onlyClaim(context);
        final Map<?, ?> claim = (Map<?, ?>) Json.parse(Files.readString(file));
        final Map<String, Object> dead = new java.util.LinkedHashMap<>();
        claim.forEach((name, value) -> dead.put(String.valueOf(name), value));
        dead.put("pid", "0");
        Files.writeString(file, Json.write(dead));
    }

    private static Path onlyClaim(final PoreloContext context) throws IOException {
        try (Stream<Path> files =
                Files.list(context.paths().xdg().state().resolve("caller-keys").resolve("p"))) {
            return files.filter(file -> file.toString().endsWith(".json"))
                    .findFirst()
                    .orElseThrow();
        }
    }

    private static void installHooks(final PoreloContext context) throws IOException {
        final Path bin = Files.createDirectories(context.paths().binaryDirectory());
        for (final String name :
                List.of("porelo-hook-nft", "porelo-hook-supervisor", "porelo-hook-reader")) {
            final Path binary = Files.writeString(bin.resolve(name), "#!/bin/sh\n");
            Files.setPosixFilePermissions(
                    binary, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        }
    }

    private static String row(final String state) {
        return CONTAINER + "\t" + state + "\t\t\tp\tguarded\tp\t\tc0ffeec0ffee\n";
    }

    private void recorded(final PoreloContext context) throws IOException {
        LegacyTaskFixture.record(context, CONTAINER, "p", "c0ffeec0ffee");
        RunPlace.recordParts(context.paths().tasks().taskRecord(CONTAINER), TaskParts.ownWork());
    }

    private static LaunchRequest.Builder request(final Path file) {
        return LaunchRequest.builder()
                .task("work")
                .projectFile(file)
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
                .minutes(1)
                .repository("p");
    }

    private PoreloContext context(final Path dir) throws IOException {
        final XdgPaths paths =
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
        final XdgPaths xdg =
                new XdgPaths(
                        paths.config(),
                        paths.data(),
                        paths.state(),
                        org.fuin.porelo.app.testsupport.SocketPaths.shortest(paths.runtime()),
                        paths.home());
        return new PoreloContext(
                        runner,
                        new PoreloPaths(xdg, dir.resolve("bin")),
                        arguments -> {
                            throw new AssertionError("a start refused must never attach");
                        })
                .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
    }
}
