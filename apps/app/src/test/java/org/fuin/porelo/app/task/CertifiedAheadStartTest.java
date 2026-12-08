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
import org.fuin.porelo.app.base.PoreloPaths;
import org.fuin.porelo.app.base.TaskReservations;
import org.fuin.porelo.app.messaging.HostPerson;
import org.fuin.porelo.app.model.StartSteps;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.TaskMode;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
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

    @AfterEach
    void forget() {
        PoreloContext.forgetAsked();
    }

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
        PoreloContext.forgetAsked();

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

    private TaskLaunch launchWith(
            final String purpose,
            final @Nullable String prompt,
            final String key,
            final java.util.function.Consumer<org.fuin.porelo.app.model.StartStep> seen)
            throws IOException {
        final Path file = Files.writeString(dir.resolve("project.yml"), PROJECT_FILE);
        return new TaskLaunch(
                        context,
                        TaskLaunch.Request.builder()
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
                                .prompt(prompt)
                                .build(),
                        new StartSteps(
                                step -> {
                                    leftDuring.add(stock.left("p", PURPOSE).size());
                                    heldDuring.add(heldByTasks());
                                    seen.accept(step);
                                },
                                new PrintWriter(new StringWriter())),
                        new HostPerson(context),
                        null)
                .keyedBy(key)
                .certifiedAhead(purpose);
    }

    private StartResult launch(final TaskLaunch launch) {
        return launch.launch(
                new PrintedNotices(
                        new PrintWriter(new StringWriter()), new PrintWriter(new StringWriter())),
                running -> {
                    throw new AssertionError("a refused start must never run");
                });
    }

    /** An account with an open vault and a stock of {@code count} keys certified for a purpose. */
    private void machine(final int count) throws Exception {
        PoreloContext.forgetAsked();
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
                        new FakeCommandRunner().answering("podman version", "5.8.1"),
                        new PoreloPaths(xdg, dir.resolve("bin")),
                        arguments -> {
                            throw new AssertionError("a start refused must never attach");
                        });
        Files.createDirectories(context.vault().path().getParent());
        context.vault().write(Map.of(), "passphrase".toCharArray());
        context.requireOpener(() -> Optional.of("passphrase".toCharArray()));
        certifier = keygen("certifier");
        stock = new KeyStock(context, Clock.systemUTC(), project -> List.of(certifier));
        if (count > 0) {
            final Instant until = Instant.now().plus(Duration.ofDays(1));
            final List<String> lines = new ArrayList<>();
            for (final KeyStock.Wanted each : stock.keyStock("p", PURPOSE, count, until).wanted()) {
                lines.add(sign(each, until));
            }
            assertThat(stock.certify("p", PURPOSE, lines)).isEqualTo(count);
        }
    }

    private String sign(final KeyStock.Wanted wanted, final Instant until)
            throws IOException, InterruptedException {
        final Path work = Files.createTempDirectory(dir, "sign-");
        Files.writeString(work.resolve("key.pub"), wanted.key() + " stock\n");
        run(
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
                        + "Z",
                work.resolve("key.pub").toString());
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
