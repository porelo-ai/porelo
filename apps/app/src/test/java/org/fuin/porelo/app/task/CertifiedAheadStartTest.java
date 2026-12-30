package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.fuin.porelo.app.NoPodman;
import org.fuin.porelo.app.OwnPorelo;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.certify.KeyRelease;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.messaging.HostPerson;
import org.fuin.porelo.app.model.StartSteps;
import org.fuin.porelo.app.taskstate.TaskReservations;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.TaskMode;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

/**
 * A start that draws its key from a stock: the caller key's claim comes first, so a start it
 * refuses draws nothing; with no key left the start waits for the person; a start refused before
 * its container gives its key back.
 */
@ExtendWith({OwnPorelo.class, NoPodman.class})
class CertifiedAheadStartTest {

    private static final String PROJECT_FILE =
            """
            project: {name: p, security_class: guarded}
            image: {from: 'ubuntu:24.04'}
            """;

    private static final String KEY = "offer 17/a";

    private static final String PURPOSE = "nightly build";

    @TempDir Path dir;

    private PoreloContext context;

    private KeyStock stock;

    /** What each stage of a start saw of the stock: how many certified keys it still held. */
    private final List<Integer> leftDuring = new java.util.concurrent.CopyOnWriteArrayList<>();

    /** The vault entries of tasks each stage of a start saw. */
    private final List<List<String>> heldDuring = new java.util.concurrent.CopyOnWriteArrayList<>();

    private String certifier;

    private String projectFile = PROJECT_FILE;

    private final FakeCommandRunner runner =
            new FakeCommandRunner().answering("podman version", "5.8.1");

    @Test
    void aStartWithAnEmptyStockWaitsForThePersonAndSaysSo() throws Exception {
        machine(0);
        final TaskLaunch launch = launchWith(PURPOSE);

        final StartResult result = launch(launch);

        assertThat(result).isInstanceOf(StartResult.Refused.class);
        assertThat(result.exitCode()).isEqualTo(StartRefusal.NO_CERTIFIED_KEY.exitCode());
        assertThat(launch.noCertifiedKey()).isNotNull();
        assertThat(launch.noCertifiedKey().project).isEqualTo("p");
        assertThat(launch.noCertifiedKey().purpose).isEqualTo(PURPOSE);
        assertThat(new CallerKeyClaims(context).claim("p", KEY, "porelo-p-other"))
                .as("the claim was freed")
                .isNotNull();
    }

    @Test
    void aKeyOfAnotherPurposeIsNotTaken() throws Exception {
        machine(1);
        final TaskLaunch launch = launchWith("another purpose");

        final StartResult result = launch(launch);

        assertThat(result.exitCode()).isEqualTo(StartRefusal.NO_CERTIFIED_KEY.exitCode());
        assertThat(stock.left("p", PURPOSE)).as("the key is left").hasSize(1);
    }

    @Test
    void aStartRefusedForItsCallerKeyDrawsNothing() throws Exception {
        machine(2);
        new CallerKeyClaims(context).claim("p", KEY, "porelo-p-first").made();
        final TaskLaunch launch = launchWith(PURPOSE);

        final StartResult result = launch(launch);

        assertThat(result)
                .isInstanceOfSatisfying(
                        StartResult.Refused.class,
                        refused ->
                                assertThat(refused.reason())
                                        .isEqualTo(StartRefusal.CALLER_KEY_USED));
        assertThat(launch.callerKeyUsed()).isNotNull();
        assertThat(launch.callerKeyUsed().task).isEqualTo("porelo-p-first");
        assertThat(stock.left("p", PURPOSE)).as("no second key was drawn").hasSize(2);
        assertThat(heldByTasks()).as("no key of a task in the vault").isEmpty();
    }

    @Test
    void aStartRefusedBeforeItsContainerGivesTheKeyBack() throws Exception {
        machine(1);
        final String name = stock.left("p", PURPOSE).get(0).name();
        final TaskLaunch launch = launchWith(PURPOSE);

        final StartResult result = launch(launch);

        assertThat(leftDuring)
                .as("the start drew the key, and it was not in the stock then")
                .contains(0);
        assertThat(heldDuring)
                .as("and the task held a copy of it by then")
                .anySatisfy(held -> assertThat(held).isNotEmpty());
        assertThat(result)
                .as("the machine of this test cannot run a task")
                .isInstanceOf(StartResult.class);
        assertThat(result.exitCode()).isNotZero();
        assertThat(stock.left("p", PURPOSE))
                .extracting(KeyStock.Left::name)
                .as("the key is in its stock again")
                .containsExactly(name);
        assertThat(heldByTasks()).as("and no task keeps a copy").isEmpty();
        assertThat(new CallerKeyClaims(context).claim("p", KEY, "porelo-p-other"))
                .as("the claim was freed")
                .isNotNull();
    }

    // Harm: a stop while the task is prepared uses up a key a person certified.
    @Test
    void aStartStoppedOnceItDrewItsKeyGivesTheKeyBack() throws Exception {
        machine(1);
        final String name = stock.left("p", PURPOSE).get(0).name();
        final List<java.util.concurrent.CompletableFuture<TaskControl.Stopped>> stops =
                new ArrayList<>();
        final TaskLaunch launch =
                launchWith(
                        PURPOSE,
                        null,
                        KEY,
                        step -> {
                            if (stops.isEmpty() && leftDuring.getLast() == 0) {
                                stops.add(
                                        java.util.concurrent.CompletableFuture.supplyAsync(
                                                () ->
                                                        new TaskControl(context)
                                                                .stopStarting(
                                                                        "porelo-p_" + name,
                                                                        stopped -> {})));
                                final long until = System.nanoTime() + 30_000_000_000L;
                                while (!Thread.currentThread().isInterrupted()
                                        && System.nanoTime() < until) {
                                    Thread.onSpinWait();
                                }
                            }
                        });

        final StartResult result = launch(launch);

        assertThat(StartLines.lines(result))
                .containsExactly("porelo: " + name + " was stopped while it was being started");
        assertThat(Thread.interrupted()).isFalse();
        assertThat(stops.getFirst().get(60, java.util.concurrent.TimeUnit.SECONDS).outcome())
                .isEqualTo(TaskControl.Outcome.STOPPED);
        assertThat(stock.left("p", PURPOSE))
                .extracting(KeyStock.Left::name)
                .as("the key is in its stock again")
                .containsExactly(name);
        assertThat(heldByTasks()).as("and no task keeps a copy").isEmpty();
        assertThat(new CallerKeyClaims(context).claim("p", KEY, "porelo-p-other"))
                .as("the claim was freed")
                .isNotNull();
    }

    // Harm: each try at an image that can never start uses up a key a person certified.
    @Test
    void aStartRefusedForAnImageOfAnotherProcessorSpendsNoKeyAndLeavesNothing() throws Exception {
        machine(1);
        final String name = stock.left("p", PURPOSE).get(0).name();
        final String copied = "registry.test/tool@sha256:" + "0123456789abcdef".repeat(4);
        final boolean arm = List.of("aarch64", "arm64").contains(System.getProperty("os.arch"));
        runner.answering("RootlessNetworkCmd", "pasta\n")
                .answering("cat /etc/hosts", "169.254.1.2\thost.containers.internal\n")
                .answering("{{.Architecture}} " + copied, (arm ? "amd64" : "arm64") + "\n");
        installHooks();
        projectFile =
                PROJECT_FILE.replace(
                        "24.04'", "24.04', run: 'COPY --from=" + copied + " /tool /tool'");

        final StartResult result = launch(launchShaped(PURPOSE, b -> b.noGate(true)));

        assertThat(leftDuring).as("the start drew the key").contains(0);
        assertThat(stock.left("p", PURPOSE))
                .extracting(KeyStock.Left::name)
                .as("the key is in its stock again")
                .containsExactly(name);
        assertThat(StartLines.lines(result))
                .containsExactly(
                        "porelo: the image "
                                + copied
                                + " is made for "
                                + (arm ? "amd64" : "arm64")
                                + ", and this machine is "
                                + (arm ? "arm64" : "amd64"));
        assertThat(heldByTasks()).as("and no task keeps a copy").isEmpty();
        assertThat(context.paths().tasks().containerState("porelo-p_" + name))
                .as("nothing of the task is left")
                .doesNotExist();
    }

    /** What a start asks of the machine's hooks, so that it goes on to its image. */
    private void installHooks() throws IOException {
        final PoreloPaths paths = context.paths();
        Files.createDirectories(paths.binaryDirectory());
        for (final String name :
                List.of("porelo-hook-nft", "porelo-hook-supervisor", "porelo-hook-reader")) {
            final Path binary = paths.binaryDirectory().resolve(name);
            Files.writeString(binary, "#!/bin/sh\n");
            binary.toFile().setExecutable(true);
        }
        new org.fuin.porelo.runtime.HookInstaller(paths.hooksDirectory(), paths.binaryDirectory())
                .install();
    }

    @Test
    void aLaunchWithAPurposeNeedsACallerKeyAndNoTaskName() throws Exception {
        machine(0);

        assertThat(TaskLaunch.certifiedAheadRefusal(PURPOSE, null, false))
                .contains("needs a caller key");
        assertThat(TaskLaunch.certifiedAheadRefusal(PURPOSE, KEY, true))
                .contains("takes no task name");
        assertThat(TaskLaunch.certifiedAheadRefusal("", KEY, false)).isNotNull();
        assertThat(TaskLaunch.certifiedAheadRefusal(PURPOSE, KEY, false)).isNull();
    }

    @Test
    void aHeldUnattendedStartWithAPurposeDrawsAndClaimsNothing() throws Exception {
        machine(2);
        final Path boot = context.paths().tasks().startsLetGo();
        Files.createDirectories(boot.getParent());
        Files.writeString(
                boot, "{\"boot\": \"66666666-7777-8888-9999-000000000000\", \"initStart\": 1}");
        final TaskLaunch launch = launchWith(PURPOSE, "echo marker", KEY, step -> {});

        final StartResult result = launch(launch);

        assertThat(result.exitCode()).isEqualTo(StartRefusal.STARTS_HELD.exitCode());
        assertThat(stock.left("p", PURPOSE)).as("nothing was drawn").hasSize(2);
        assertThat(leftDuring).doesNotContain(0, 1);
        assertThat(heldByTasks()).isEmpty();
        assertThat(new CallerKeyClaims(context).claim("p", KEY, "porelo-p-other"))
                .as("nothing was claimed")
                .isNotNull();
    }

    @Test
    void aDrawnNameThatMatchesAnExistingTaskNeverTouchesThatTasksVaultEntries() throws Exception {
        machine(1);
        final String name = stock.left("p", PURPOSE).get(0).name();
        final String container = "porelo-p_" + name;
        org.fuin.porelo.app.TaskIdentityFixture.record(
                context.paths(), container, "p", name, "0123456789abcdef");
        context.vault()
                .update(
                        context.opener().orElseThrow(),
                        entries -> {
                            final Map<String, org.fuin.porelo.vault.VaultEntry> updated =
                                    new java.util.LinkedHashMap<>(entries);
                            updated.put(
                                    "task/" + container + "/signing-key",
                                    org.fuin.porelo.vault.VaultEntry.of("other-seed"));
                            updated.put(
                                    "task/" + container + "/certificate",
                                    org.fuin.porelo.vault.VaultEntry.of("other-certificate"));
                            return updated;
                        });

        final StartResult result = launch(launchWith(PURPOSE));

        final Map<String, org.fuin.porelo.vault.VaultEntry> after =
                context.vault().read(context.opener().orElseThrow());
        assertThat(after.get("task/" + container + "/signing-key"))
                .as("the other task's key was not overwritten")
                .isNotNull()
                .extracting(org.fuin.porelo.vault.VaultEntry::value)
                .isEqualTo("other-seed");
        assertThat(after.get("task/" + container + "/certificate"))
                .isNotNull()
                .extracting(org.fuin.porelo.vault.VaultEntry::value)
                .isEqualTo("other-certificate");
        assertThat(result.exitCode()).isEqualTo(StartRefusal.NO_CERTIFIED_KEY.exitCode());
        assertThat(stock.left("p", PURPOSE)).as("and the key stays in its stock").hasSize(1);
    }

    @Test
    void aStartThatDrawsAKeyIsNeverRefusedForTheNameOfTheTaskItMakes() throws Exception {
        machine(1);
        final String name = stock.left("p", PURPOSE).get(0).name();

        final StartResult result = launch(launchWith(PURPOSE));

        assertThat(leftDuring).as("the start drew the key").contains(0);
        assertThat(result instanceof StartResult.Refused refused ? refused.reason() : null)
                .as("the vault's copy of the drawn key is the task's own, never another's")
                .isNotEqualTo(StartRefusal.NAME_TAKEN);
        assertThat(stock.left("p", PURPOSE))
                .extracting(KeyStock.Left::name)
                .as("the machine of this test cannot run a task, so the key is back")
                .containsExactly(name);
    }

    // Harm: a person sees a start under a name no task has, and cannot go into it.
    @Test
    void aStartThatDrawsAKeyIsListedAsANewTaskUntilItHasTheKeysName() throws Exception {
        machine(1);
        final String name = stock.left("p", PURPOSE).get(0).name();
        final StartsUnderWay starts = StartsUnderWay.of(context);
        final List<String> shown = new java.util.concurrent.CopyOnWriteArrayList<>();

        try (StartUnderWay accepted =
                        starts.begin(new StartEntry.Described("p", "", "", "", "SHELL", KEY));
                StartSteps.Whole whole = StartSteps.Whole.begin().listedAt(accepted)) {
            shown.add(starts.list().getFirst().described().display());
            launch(
                    launchWith(
                            PURPOSE,
                            null,
                            KEY,
                            step -> shown.add(starts.list().getFirst().described().display()),
                            builder -> builder,
                            whole));
        }

        assertThat(shown).startsWith("A new task").endsWith(name);
        assertThat(starts.list().getFirst().described().task()).isEqualTo(name);
    }

    @Test
    void aStartThatDrawsAKeyIsLoggedUnderTheNameItTookWithTheKey() throws Exception {
        // Harm: the lines name a task that never existed, and the real one has none.
        machine(1);
        final String name = stock.left("p", PURPOSE).get(0).name();
        final List<String> lines = new ArrayList<>();

        try (org.fuin.porelo.core.process.StepLog.Installed _ =
                org.fuin.porelo.core.process.StepLog.install(
                        org.fuin.porelo.core.process.StepLog.of("porelo", lines::add))) {
            launch(launchWith(PURPOSE));
        }

        assertThat(lines.getFirst()).contains(" task=- start-source start");
        assertThat(lines.subList(1, lines.size()))
                .as("every line once the key was drawn")
                .allMatch(line -> line.contains(" task=porelo-p_" + name + " "));
    }

    @Test
    void aKeyThatCannotBeUsedDoesNotStopTheNextOneFromBeingDrawn() throws Exception {
        machine(2);
        final String broken = stock.left("p", PURPOSE).get(0).name();
        final Path file = onlyStockFile(broken);
        Files.writeString(
                file,
                Files.readString(file)
                        .replaceAll(
                                "\"certificate\": ?\"[^\"]*\"", "\"certificate\": \"garbage\""));

        final TaskLaunch launch = launchWith(PURPOSE);

        launch(launch);

        assertThat(launch.noCertifiedKey()).as("a key was drawn").isNull();
        assertThat(leftDuring)
                .as("the second key was drawn while the broken one stayed")
                .contains(1);
    }

    @Test
    void aLockedVaultIsRefusedAsAStartThatNeedsTheVaultIs() throws Exception {
        machine(1);
        context.vaultSession().forgetAll();

        final StartResult result = launch(launchWith(PURPOSE));

        assertThat(result)
                .isInstanceOfSatisfying(
                        StartResult.Refused.class,
                        refused ->
                                assertThat(refused.reason()).isEqualTo(StartRefusal.VAULT_NEEDED));
        assertThat(stock.left("p", PURPOSE)).hasSize(1);
    }

    @Test
    void twoStartsAtOnceDrawTwoDifferentKeysAndAThirdWaitsForThePerson() throws Exception {
        machine(2);
        final java.util.concurrent.CyclicBarrier both = new java.util.concurrent.CyclicBarrier(2);
        final java.util.Set<String> drawn = java.util.concurrent.ConcurrentHashMap.newKeySet();
        final java.util.concurrent.ExecutorService threads =
                java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            final List<java.util.concurrent.Future<StartResult>> starts = new ArrayList<>();
            for (final String key : List.of("one", "two")) {
                final java.util.concurrent.atomic.AtomicBoolean waited =
                        new java.util.concurrent.atomic.AtomicBoolean();
                final TaskLaunch launch =
                        launchWith(
                                PURPOSE,
                                null,
                                key,
                                step -> {
                                    if (!waited.get() && stock.left("p", PURPOSE).size() < 2) {
                                        waited.set(true);
                                        try {
                                            both.await(20, java.util.concurrent.TimeUnit.SECONDS);
                                        } catch (Exception ex) {
                                            throw new AssertionError(ex);
                                        }
                                        drawn.addAll(heldByTasks());
                                    }
                                });
                starts.add(threads.submit(() -> launch(launch)));
            }
            for (final java.util.concurrent.Future<StartResult> start : starts) {
                start.get(60, java.util.concurrent.TimeUnit.SECONDS);
            }
        } finally {
            threads.shutdownNow();
        }

        assertThat(drawn.stream().filter(each -> each.endsWith("/signing-key")))
                .as("each drew a key of its own")
                .hasSize(2);
        final TaskLaunch third = launchWith(PURPOSE, null, "three", step -> {});
        launch(third);
        assertThat(third.noCertifiedKey())
                .as("both keys were given back, so a third start draws one again")
                .isNull();
    }

    @Test
    void aKeyWhoseNameAnotherStartHoldsIsLeftInTheStockAndNeverRefusesThisStart() throws Exception {
        machine(2);
        final List<KeyStock.Left> both = stock.left("p", PURPOSE);
        final String held = both.get(0).name();
        final String other = both.get(1).name();
        try (TaskReservations.Lease ignored =
                new TaskReservations(context).start("p", held, "porelo-p_" + held)) {
            final TaskLaunch launch = launchWith(PURPOSE);

            final StartResult result = launch(launch);

            assertThat(launch.containerNameTaken())
                    .as("the held name is no refusal of this start")
                    .satisfiesAnyOf(
                            taken -> assertThat(taken).isNull(),
                            taken -> assertThat(taken.container).isNotEqualTo("porelo-p_" + held));
            assertThat(leftDuring)
                    .as("the start drew the other key, the held name's stayed")
                    .contains(1);
            assertThat(result.exitCode())
                    .as("refused, as this machine cannot run a task")
                    .isNotZero();
        }
        assertThat(stock.left("p", PURPOSE))
                .extracting(KeyStock.Left::name)
                .as("the held name's key stayed, the other went back after the refusal")
                .containsExactlyInAnyOrder(held, other);
    }

    @Test
    void aStartWhoseOnlyKeyNamesAHeldReservationWaitsForThePerson() throws Exception {
        machine(1);
        final String held = stock.left("p", PURPOSE).get(0).name();
        try (TaskReservations.Lease ignored =
                new TaskReservations(context).start("p", held, "porelo-p_" + held)) {
            final TaskLaunch launch = launchWith(PURPOSE);

            final StartResult result = launch(launch);

            assertThat(launch.containerNameTaken()).isNull();
            assertThat(result.exitCode()).isEqualTo(StartRefusal.NO_CERTIFIED_KEY.exitCode());
            assertThat(stock.left("p", PURPOSE))
                    .extracting(KeyStock.Left::name)
                    .containsExactly(held);
        }
    }

    // Harm: a start that died holding a name, its key back in the stock, would leave that key
    // undrawable for good while the stock still counts it, and every start waits for a person.
    @Test
    void aKeyWhoseNameOnlyADeadStartHeldIsDrawnAgain() throws Exception {
        machine(1);
        final String held = stock.left("p", PURPOSE).get(0).name();
        new TaskReservations(context).start("p", held, "porelo-p_" + held).close();
        final TaskLaunch launch = launchWith(PURPOSE);

        launch(launch);

        assertThat(launch.noCertifiedKey()).as("the key is drawn, not passed over").isNull();
    }

    // Harm: a key released for one repository would let a start work on another, so a plan's keys
    // would reach repositories the person never released.
    @Test
    void aStartInARepositoryOutsideTheReleaseDrawsNoKey() throws Exception {
        machine(1, release(List.of("other"), false));
        final String name = stock.left("p", PURPOSE).get(0).name();
        final TaskLaunch launch = launchWith(PURPOSE);

        final StartResult result = launch(launch);

        assertThat(leftDuring).as("no key left the stock").doesNotContain(0);
        assertThat(heldDuring)
                .as("no task held a key")
                .allSatisfy(held -> assertThat(held).isEmpty());
        assertThat(result)
                .isInstanceOfSatisfying(
                        StartResult.Refused.class,
                        refused -> {
                            assertThat(refused.reason()).isEqualTo(StartRefusal.NOT_RELEASED);
                            assertThat(refused.detail())
                                    .containsExactly(
                                            "p is not released for \"nightly build\": the keys left"
                                                    + " are for other repositories. Certify keys"
                                                    + " for it first.");
                        });
        assertThat(result.exitCode()).isEqualTo(69);
        assertThat(launch.notReleased()).isNotNull();
        assertThat(launch.notReleased().project).isEqualTo("p");
        assertThat(launch.notReleased().purpose).isEqualTo(PURPOSE);
        assertThat(launch.notReleased().repository).isEqualTo("p");
        assertThat(launch.noCertifiedKey()).isNull();
        assertThat(launch.containerNameTaken()).isNull();
        assertThat(stock.left("p", PURPOSE)).as("the key is left").hasSize(1);
        try (TaskReservations.Lease free =
                new TaskReservations(context).start("p", name, "porelo-p_" + name)) {
            assertThat(free).as("no name was reserved").isNotNull();
        }
        assertThat(new CallerKeyClaims(context).claim("p", KEY, "porelo-p-other"))
                .as("the claim was freed")
                .isNotNull();
    }

    @Test
    void aSecondStartWithTheSameCallerKeyAfterARefusalOutsideTheReleaseFindsItsKeyFree()
            throws Exception {
        machine(1, release(List.of("other"), false));
        launch(launchWith(PURPOSE));

        final TaskLaunch again = launchWith(PURPOSE);
        final StartResult result = launch(again);

        assertThat(again.callerKeyUsed()).as("no claim of the first start is left").isNull();
        assertThat(result)
                .isInstanceOfSatisfying(
                        StartResult.Refused.class,
                        refused ->
                                assertThat(refused.reason()).isEqualTo(StartRefusal.NOT_RELEASED));
    }

    @Test
    void aStartWithNoKeyLeftAtAllIsStillRefusedNoCertifiedKey() throws Exception {
        machine(0);

        final TaskLaunch launch = launchWith(PURPOSE);
        launch(launch);

        assertThat(launch.notReleased()).isNull();
        assertThat(launch.noCertifiedKey()).isNotNull();
    }

    // Harm: state no task owns that holds every name would turn each key's skip into "the stock
    // holds no certified key", and the person certifies more keys that are skipped the same way.
    @Test
    void aStartWhoseKeysAreAllHeldByStateNoTaskOwnsIsRefusedForThatState() throws Exception {
        machine(2);
        final Path transport = context.paths().xdg().state().resolve("transport").resolve("x");
        Files.createDirectories(transport);
        Files.writeString(transport.resolve("addresses"), "marker");

        final TaskLaunch launch = launchWith(PURPOSE);
        launch(launch);

        assertThat(launch.noCertifiedKey()).as("not the stock's refusal").isNull();
        assertThat(launch.containerNameTaken())
                .as("the state's own refusal")
                .isNotNull()
                .satisfies(taken -> assertThat(taken.ownerTask).isNull());
        assertThat(stock.left("p", PURPOSE)).as("both keys stay in the stock").hasSize(2);
    }

    // Harm: a start judged by another repository than the one it is settled on would draw a key
    // released for a repository it does not work on, or refuse one that was.
    @Test
    void eachKindOfStartIsJudgedByWhatItNeedsOfTheRelease() throws Exception {
        record Case(
                String said,
                java.util.function.UnaryOperator<LaunchRequest.Builder> shape,
                KeyRelease release,
                boolean drawn) {}
        final List<Case> cases =
                List.of(
                        new Case("a workspace in p", b -> b, release(List.of("p"), false), true),
                        new Case(
                                "a workspace outside", b -> b, release(List.of("o"), false), false),
                        new Case(
                                "read-only in p",
                                b -> b.readOnly(true),
                                release(List.of("p"), false),
                                true),
                        new Case(
                                "read-only outside",
                                b -> b.readOnly(true),
                                release(List.of("o"), false),
                                false),
                        new Case(
                                "no gate naming none, on the project's own",
                                b -> b.noGate(true).repository(null),
                                release(List.of("p"), false),
                                true),
                        new Case(
                                "no gate naming none, outside",
                                b -> b.noGate(true).repository(null),
                                release(List.of("o"), false),
                                false),
                        new Case(
                                "every repository, released for the whole project",
                                b -> b.allRepositories(true).repository(null),
                                release(List.of("o"), true),
                                true),
                        new Case(
                                "every repository, released for p only",
                                b -> b.allRepositories(true).repository(null),
                                release(List.of("p"), false),
                                false),
                        new Case(
                                "a workspace in p where the whole project may be read",
                                b -> b,
                                release(List.of("o"), true),
                                false));
        machine(0);
        for (final Case each : cases) {
            stock.end("p", PURPOSE);
            certify(1, each.release());
            leftDuring.clear();
            final TaskLaunch launch = launchShaped(PURPOSE, each.shape());

            launch(launch);

            assertThat(leftDuring.contains(0)).as(each.said()).isEqualTo(each.drawn());
            assertThat(launch.notReleased() != null).as(each.said()).isEqualTo(!each.drawn());
            if (!each.drawn()) {
                assertThat(launch.notReleased().repository)
                        .as(each.said())
                        .isEqualTo(each.said().startsWith("every repository") ? null : "p");
            }
        }
    }

    @Test
    void aStartThatReadsTheWholeProjectOutsideItsReleaseReadsItsOwnSentence() throws Exception {
        machine(1, release(List.of("p"), false));
        final TaskLaunch launch =
                launchShaped(PURPOSE, b -> b.allRepositories(true).repository(null));

        final StartResult result = launch(launch);

        assertThat(result)
                .isInstanceOfSatisfying(
                        StartResult.Refused.class,
                        refused ->
                                assertThat(refused.detail())
                                        .containsExactly(
                                                "Reading the whole project is not released for"
                                                        + " \"nightly build\"."));
    }

    // Harm: a start that reads every repository and works in a new checkout of a repository
    // outside the release would carry a key released only to read the whole project into work on
    // that repository.
    @Test
    void aStartThatReadsEveryRepositoryInANewCheckoutDrawsNoKeyReleasedOnlyToReadTheWholeProject()
            throws Exception {
        machine(1, release(List.of(), true));
        final TaskLaunch launch =
                launchShaped(
                        PURPOSE,
                        b ->
                                b.allRepositories(true)
                                        .repository(null)
                                        .sources(List.of(new ChosenSource("p", null, null)))
                                        .checkout(new NewCheckout(null, "made")));

        final StartResult result = launch(launch);

        assertThat(result)
                .isInstanceOfSatisfying(
                        StartResult.Refused.class,
                        refused -> assertThat(refused.reason()).isEqualTo(StartRefusal.WRONG_USE));
        assertThat(leftDuring).as("no key left the stock").doesNotContain(0);
        assertThat(stock.left("p", PURPOSE)).as("the key is left").hasSize(1);
    }

    // Harm: one plan's releases for two repositories in one stock must not block each other, nor
    // hand a start a key released for the other repository.
    @Test
    void twoReleasesSideBySideInOneStockEachGiveTheStartsTheyCover() throws Exception {
        machine(1, release(List.of("other"), false));
        final String elsewhere = stock.left("p", PURPOSE).get(0).name();
        certify(1, release(List.of("p"), false));
        final List<String> names =
                stock.left("p", PURPOSE).stream().map(KeyStock.Left::name).toList();
        assertThat(names).as("both releases stand in the one stock").hasSize(2);
        final String here = names.get(1);
        assertThat(names.get(0)).as("the other release's key is the older").isEqualTo(elsewhere);

        final TaskLaunch launch = launchWith(PURPOSE);
        launch(launch);

        assertThat(leftDuring).as("the start drew a key").contains(1);
        assertThat(launch.notReleased()).isNull();
        assertThat(heldDuring)
                .as("the key it drew is the one released for its repository")
                .anySatisfy(
                        held ->
                                assertThat(held)
                                        .anySatisfy(entry -> assertThat(entry).contains(here)));
        assertThat(heldDuring)
                .allSatisfy(
                        held ->
                                assertThat(held)
                                        .noneSatisfy(
                                                entry -> assertThat(entry).contains(elsewhere)));
    }

    // Harm: keys certified before releases were signed in would stop every start until they end,
    // though the person released them for the whole project as it then was.
    @Test
    void aKeyCertifiedBeforeReleasesStartsATaskInAnyRepository() throws Exception {
        machine(0);
        final Instant until = Instant.now().plus(Duration.ofDays(1));
        final KeyStock.Wanted wanted =
                stock.keyStock("p", PURPOSE, release(List.of("other"), false), 1, until)
                        .wanted()
                        .get(0);
        final Path file = onlyStockFile(wanted.name());
        final String record = Files.readString(file);
        Files.writeString(
                file,
                record.substring(0, record.lastIndexOf('}'))
                        + ", \"certificate\": \""
                        + sign(wanted, until, null)
                        + "\"}\n");
        assertThat(stock.left("p", PURPOSE))
                .singleElement()
                .satisfies(
                        left ->
                                assertThat(left.cover())
                                        .isInstanceOf(KeyStock.Cover.Unreleased.class));

        final TaskLaunch launch = launchWith(PURPOSE);
        launch(launch);

        assertThat(launch.notReleased()).isNull();
        assertThat(leftDuring).as("the key was drawn").contains(0);
    }

    private Path onlyStockFile(final String name) throws IOException {
        try (java.util.stream.Stream<Path> files =
                Files.walk(context.paths().xdg().state().resolve("task-key-stocks"))) {
            return files.filter(each -> each.getFileName().toString().equals(name + ".json"))
                    .findFirst()
                    .orElseThrow();
        }
    }

    private List<String> heldByTasks() {
        return context.opener()
                .map(
                        opener ->
                                context.vault().read(opener).keySet().stream()
                                        .filter(each -> each.startsWith("task/porelo-"))
                                        .toList())
                .orElse(List.of());
    }

    private TaskLaunch launchWith(final String purpose) throws IOException {
        return launchWith(purpose, null, KEY, step -> {});
    }

    private TaskLaunch launchShaped(
            final String purpose,
            final java.util.function.UnaryOperator<LaunchRequest.Builder> shape)
            throws IOException {
        return launchWith(purpose, null, KEY, step -> {}, shape);
    }

    private TaskLaunch launchWith(
            final String purpose,
            final @Nullable String prompt,
            final String key,
            final java.util.function.Consumer<org.fuin.porelo.app.model.StartStep> seen)
            throws IOException {
        return launchWith(purpose, prompt, key, seen, builder -> builder);
    }

    private TaskLaunch launchWith(
            final String purpose,
            final @Nullable String prompt,
            final String key,
            final java.util.function.Consumer<org.fuin.porelo.app.model.StartStep> seen,
            final java.util.function.UnaryOperator<LaunchRequest.Builder> shape)
            throws IOException {
        return launchWith(purpose, prompt, key, seen, shape, null);
    }

    private TaskLaunch launchWith(
            final String purpose,
            final @Nullable String prompt,
            final String key,
            final java.util.function.Consumer<org.fuin.porelo.app.model.StartStep> seen,
            final java.util.function.UnaryOperator<LaunchRequest.Builder> shape,
            final StartSteps.@Nullable Whole whole)
            throws IOException {
        final Path file = Files.writeString(dir.resolve("project.yml"), projectFile);
        final LaunchRequest launchRequest =
                shape.apply(
                                LaunchRequest.builder()
                                        .task("shell")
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
                                        .repository("p")
                                        .prompt(prompt))
                        .build();
        final StartSteps steps =
                new StartSteps(
                        step -> {
                            leftDuring.add(stock.left("p", PURPOSE).size());
                            heldDuring.add(heldByTasks());
                            seen.accept(step);
                        },
                        new PrintWriter(new StringWriter()));
        return new TaskLaunch(
                context,
                launchRequest,
                whole == null ? steps : steps.within(whole),
                new HostPerson(context),
                null,
                org.fuin.porelo.app.account.OrganizationProjects.of(context),
                context::agents,
                LaunchOptions.builder(launchRequest).keyedBy(key).certifiedAhead(purpose).build());
    }

    private StartResult launch(final TaskLaunch launch) {
        return launch.launch(
                new PrintedNotices(
                        new PrintWriter(new StringWriter()), new PrintWriter(new StringWriter())),
                running -> {
                    throw new AssertionError("a refused start must never run");
                });
    }

    /**
     * An account with an open vault and a stock of {@code count} keys certified for a purpose,
     * released for the repository the starts work on.
     */
    private void machine(final int count) throws Exception {
        machine(count, release(List.of("p"), false));
    }

    private static KeyRelease release(final List<String> repositories, final boolean whole) {
        return new KeyRelease(PURPOSE, "", repositories, whole);
    }

    /** Has {@code count} more keys certified for the stock under a release. */
    private void certify(final int count, final KeyRelease release) throws Exception {
        final Instant until = Instant.now().plus(Duration.ofDays(1));
        final List<String> lines = new ArrayList<>();
        for (final KeyStock.Wanted each :
                stock.keyStock("p", PURPOSE, release, count, until).wanted()) {
            lines.add(sign(each, until, release));
        }
        stock.certify("p", PURPOSE, lines);
    }

    /**
     * An account with an open vault and a stock of {@code count} keys certified for a purpose under
     * a release.
     */
    private void machine(final int count, final @Nullable KeyRelease release) throws Exception {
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
        context =
                new PoreloContext(
                                runner,
                                new PoreloPaths(xdg, dir.resolve("bin")),
                                arguments -> {
                                    throw new AssertionError("a start refused must never attach");
                                })
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        Files.createDirectories(context.vault().path().getParent());
        context.vault().write(Map.of(), "passphrase".toCharArray());
        context.requireOpener(() -> Optional.of("passphrase".toCharArray()));
        certifier = keygen("certifier");
        stock = new KeyStock(context, Clock.systemUTC(), project -> List.of(certifier));
        if (count > 0) {
            final Instant until = Instant.now().plus(Duration.ofDays(1));
            final List<String> lines = new ArrayList<>();
            for (final KeyStock.Wanted each :
                    stock.keyStock(
                                    "p",
                                    PURPOSE,
                                    release == null ? release(List.of("p"), false) : release,
                                    count,
                                    until)
                            .wanted()) {
                lines.add(sign(each, until, release));
            }
            assertThat(stock.certify("p", PURPOSE, lines)).isEqualTo(count);
        }
    }

    private String sign(
            final KeyStock.Wanted wanted, final Instant until, final @Nullable KeyRelease release)
            throws IOException, InterruptedException {
        final Path work = Files.createTempDirectory(dir, "sign-");
        Files.writeString(work.resolve("key.pub"), wanted.key() + " stock\n");
        final List<String> command =
                new ArrayList<>(
                        List.of(
                                "ssh-keygen",
                                "-q",
                                "-s",
                                dir.resolve("certifier").toString(),
                                "-I",
                                wanted.keyId(),
                                "-n",
                                wanted.principal(),
                                "-V",
                                "-1m:"
                                        + DateTimeFormatter.ofPattern("uuuuMMddHHmmss")
                                                .withZone(ZoneOffset.UTC)
                                                .format(until)
                                        + "Z"));
        if (release != null) {
            command.addAll(
                    List.of("-O", "extension:" + KeyRelease.EXTENSION + "=" + release.value()));
        }
        command.add(work.resolve("key.pub").toString());
        run(command.toArray(String[]::new));
        return Files.readString(work.resolve("key-cert.pub")).strip();
    }

    private String keygen(final String name) throws IOException, InterruptedException {
        run(
                "ssh-keygen",
                "-q",
                "-t",
                "ed25519",
                "-N",
                "",
                "-C",
                name,
                "-f",
                dir.resolve(name).toString());
        final String[] fields = Files.readString(dir.resolve(name + ".pub")).strip().split(" ");
        return fields[0] + " " + fields[1];
    }

    private static void run(final String... command) throws IOException, InterruptedException {
        final Process process =
                new ProcessBuilder(command)
                        .redirectErrorStream(true)
                        .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                        .start();
        assertThat(process.waitFor()).as(String.join(" ", command)).isZero();
    }
}
