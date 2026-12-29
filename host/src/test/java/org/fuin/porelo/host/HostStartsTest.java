package org.fuin.porelo.host;

import static org.assertj.core.api.Assertions.*;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

/**
 * Pins {@code porelo-host starts hold} and {@code starts release}: whose starts a down holds, that
 * its release leaves a locked person's own reason, and that one person's failure is named without
 * keeping the others from being held.
 */
class HostStartsTest {
    @TempDir Path directory;
    FollowFixture f;

    @BeforeEach
    void host() throws Exception {
        f = new FollowFixture(directory);
    }

    private HostReadFixture.Answer run(String... arguments) {
        return run(0, Map.of(), arguments);
    }

    /** The runtime as the host's program hands it to a command: every step within a deadline. */
    private ProjectRuntime bounded() {
        return f.runtime.until(f.clock, f.now.plusSeconds(300));
    }

    private HostReadFixture.Answer run(
            long uid, Map<String, String> environment, String... arguments) {
        final var out = new StringWriter();
        final var err = new StringWriter();
        final int code =
                PoreloHost.run(
                        arguments,
                        environment,
                        () -> uid,
                        new PrintWriter(out, true),
                        new PrintWriter(err, true),
                        f.host,
                        ignored -> {
                            throw new AssertionError("The starts commands have no sudo person");
                        },
                        new HostSweep(f.host),
                        bounded(),
                        InputStream.nullInputStream(),
                        f.clock);
        return new HostReadFixture.Answer(code, out.toString(), err.toString());
    }

    private void record(String login, String members, boolean locked, boolean pending)
            throws IOException {
        f.write(
                "/etc/porelo-host/people/" + login + ".conf",
                members
                        + "locked="
                        + locked
                        + "\nssh="
                        + FollowFixture.key(2)
                        + "\nexpires=\n"
                        + (pending ? "lock=pending\n" : ""));
    }

    private List<List<String>> holdSteps() {
        return f.commands.stream()
                .filter(argv -> argv.contains("hold-starts") || argv.contains("release-starts"))
                .toList();
    }

    // Harm: a person's agent starts unattended while the host is down, or a locked person's
    // manager is brought up by a step that needs none.
    @Test
    void aHoldSetsDownForEveryPersonButAFinishedLockAndASecondRunIsSilent() throws Exception {
        record("bob", "", true, false);
        record("charlie", "member=alpha developer\n", true, true);
        record("dora", "", false, false);
        f.accounts.put("dora", 4242L);
        f.holds.put("bob", List.of("lock"));

        final var first = run("starts", "hold");

        assertThat(first.code()).as(first.err()).isZero();
        assertThat(first.out())
                .as("admitted, pending and membership-free persons are held, each named once")
                .isEqualTo("held: alice\nheld: charlie\nheld: dora\n");
        assertThat(f.holds)
                .as("a finished lock keeps its own reason and gains none")
                .containsEntry("alice", List.of("down"))
                .containsEntry("bob", List.of("lock"))
                .containsEntry("charlie", List.of("down"))
                .containsEntry("dora", List.of("down"));
        assertThat(holdSteps())
                .as("each step runs as the person's own account")
                .allSatisfy(argv -> assertThat(argv).containsSequence("runuser", "-u"))
                .noneMatch(argv -> argv.contains("bob"));
        assertThat(f.path(HostStarts.DOWN_FILE)).as("the down is recorded host-wide").exists();
        assertThat((int) Files.getAttribute(f.path(HostStarts.LOCK_FILE), "unix:mode") & 07777)
                .as("the one lock is root's private file")
                .isEqualTo(0600);

        final var second = run("starts", "hold");

        assertThat(second.code()).as(second.err()).isZero();
        assertThat(second.out()).as("an identical second run changes nobody").isEmpty();
        assertThat(second.err()).isEmpty();
    }

    // Harm: the end of a down lets a locked person's starts go.
    @Test
    void aReleaseTakesTheDownFromEveryoneAndLeavesALockedPersonsLock() throws Exception {
        run("starts", "hold");
        // Bob is locked during the down: his hold gains its own reason.
        record("bob", "", true, false);
        f.holds.put("bob", List.of("lock", "down"));

        final var first = run("starts", "release");

        assertThat(first.code()).as(first.err()).isZero();
        assertThat(first.out()).isEqualTo("released: alice\nreleased: bob\nreleased: charlie\n");
        assertThat(f.holds)
                .as("only the locked person's own reason is left")
                .isEqualTo(Map.of("bob", List.of("lock")));
        assertThat(f.path(HostStarts.DOWN_FILE)).as("the host-wide down is cleared").doesNotExist();

        final var second = run("starts", "release");

        assertThat(second.code()).as(second.err()).isZero();
        assertThat(second.out()).as("an identical second run changes nobody").isEmpty();
        assertThat(f.holds).isEqualTo(Map.of("bob", List.of("lock")));
    }

    // Harm: one account's failure keeps the others' starts going, or passes in silence.
    @Test
    void aPersonWhoseHoldFailsIsNamedAndTheOthersAreHeld() throws Exception {
        f.holdFailing.add("bob");

        final var answer = run("starts", "hold");

        assertThat(answer.code()).as("a failure for one person ends non-zero").isEqualTo(1);
        assertThat(answer.err().lines().toList())
                .as("one line, naming the person")
                .singleElement()
                .asString()
                .startsWith("porelo-host: starts hold: bob: ");
        assertThat(answer.out()).isEqualTo("held: alice\nheld: charlie\n");
        assertThat(f.holds).containsOnlyKeys("alice", "charlie");
        assertThat(f.path(HostStarts.DOWN_FILE))
                .as("the down stands, so a person admitted during it is held too")
                .exists();
    }

    // Harm: a person reaches the host's hold of everyone through sudo.
    @Test
    void theStartsCommandsAreRootsAloneAndNeverThroughSudo() {
        final var sudo = run(0, Map.of("SUDO_USER", "bob"), "starts", "release");
        final var person = run(1000, Map.of(), "starts", "release");

        assertThat(sudo.code()).as(sudo.err()).isNotZero();
        assertThat(person.code()).as(person.err()).isEqualTo(69);
        assertThat(holdSteps()).as("neither reaches any account").isEmpty();
    }

    // A down waits for an in-flight follow before changing any hold or recording down.
    @Test
    void aHoldWaitsForTheFollowFlockBeforeWritingDown() throws Exception {
        f.write(HostFollowLock.PATH, "");
        final var checked = new java.util.concurrent.CountDownLatch(1);
        f.hostInspection =
                path -> {
                    if (path.equals(f.path(HostFollowLock.PATH))) checked.countDown();
                };
        try (var executor = java.util.concurrent.Executors.newSingleThreadExecutor()) {
            final java.util.concurrent.Future<HostReadFixture.Answer> result;
            try (var following = HostFollowLock.acquire(f.path(HostFollowLock.PATH))) {
                result = executor.submit(() -> run("starts", "hold"));
                assertThat(checked.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
                assertThat(result.isDone()).as("the follow still owns the flock").isFalse();
                assertThat(f.path(HostStarts.DOWN_FILE)).doesNotExist();
            }
            final var answer = result.get(5, java.util.concurrent.TimeUnit.SECONDS);
            assertThat(answer.code()).as(answer.err()).isZero();
            assertThat(f.path(HostStarts.DOWN_FILE)).exists();
            assertThat(f.holds).containsEntry("alice", List.of("down"));
        }
    }

    // A wedged follow cannot leave a down hanging forever or partly holding its persons.
    @Test
    void aHoldNamesTheFollowWhenItsFlockBudgetExpires() throws Exception {
        f.write(HostFollowLock.PATH, "");
        final var err = new StringWriter();
        try (var following = HostFollowLock.acquire(f.path(HostFollowLock.PATH))) {
            final int code =
                    new HostStarts(f.host, bounded(), f.clock)
                            .hold(
                                    new PrintWriter(f.journal),
                                    new PrintWriter(err, true),
                                    java.time.Duration.ofMillis(80));
            assertThat(code).isEqualTo(1);
        }
        assertThat(err.toString()).contains("follow", HostFollowLock.PATH);
        assertThat(f.holds).isEmpty();
        assertThat(f.path(HostStarts.DOWN_FILE)).doesNotExist();
    }

    // Harm: a purge that broke off leaves the person expired, and Porelo can never be taken off
    // again.
    @Test
    void aHoldGetsPastAPersonWhosePurgeBrokeOffAndLeavesThemExpired() throws Exception {
        record("bob", "", true, true);
        final String unit = "user@" + f.accounts.get("bob") + ".service";
        final java.util.concurrent.atomic.AtomicBoolean expired =
                new java.util.concurrent.atomic.AtomicBoolean(true);
        f.before =
                argv -> {
                    if (argv.contains("--expiredate") && argv.contains("bob")) {
                        expired.set(argv.contains("1"));
                    }
                };
        f.override =
                argv ->
                        expired.get() && argv.contains("start") && argv.contains(unit)
                                ? new HostPrograms.Result(1, "", "Job for " + unit + " failed.\n")
                                : null;

        final var answer = run("starts", "hold");

        assertThat(answer.code()).as(answer.err()).isZero();
        assertThat(f.commands)
                .as("their tasks are ended")
                .anyMatch(a -> a.contains("bob") && a.contains("stop") && a.contains("--all"));
        assertThat(expired).as("nothing of theirs can start afterwards").isTrue();
        assertThat(f.holds.get("bob")).contains("down");
    }

    // Harm: a manager that does not start is refused without a word on which one, or why.
    @Test
    void aManagerThatDoesNotStartIsNamedWithWhatWasSaid() throws Exception {
        final String unit = "user@" + f.accounts.get("alice") + ".service";
        f.override =
                argv ->
                        argv.contains("start") && argv.contains(unit)
                                ? new HostPrograms.Result(1, "", "Job for " + unit + " failed.\n")
                                : null;

        final var answer = run("starts", "hold");

        assertThat(answer.code()).isEqualTo(1);
        assertThat(answer.err())
                .contains(
                        "alice: systemctl start "
                                + unit
                                + " failed (exit 1): Job for "
                                + unit
                                + " failed.");
    }

    // Only a read-back hold permits a manager to start, and the person's rewrite is repaired.
    @Test
    void aHoldStopsOnlyReadBackPersonsAndRestoresTheirHoldBeforeStoppingTheManager()
            throws Exception {
        f.holdFailing.add("bob");
        f.before =
                argv -> {
                    if (argv.contains("stop") && argv.contains("--all")) {
                        final String login = argv.get(argv.indexOf("-u") + 1);
                        assertThat(f.holds.get(login)).contains("down");
                        assertThat(HostFollowLock.live(f.path(HostFollowLock.PATH))).isTrue();
                        f.holds.remove(login);
                    }
                };

        final var answer = run("starts", "hold");

        assertThat(answer.code()).isEqualTo(1);
        assertThat(answer.err()).contains("bob");
        assertThat(f.commands)
                .doesNotContain(
                        List.of("loginctl", "enable-linger", "bob"),
                        List.of(
                                "systemctl",
                                "start",
                                "user@" + f.accounts.get("bob") + ".service"));
        for (String login : List.of("alice", "charlie")) {
            final var steps =
                    f.commands.stream()
                            .filter(
                                    a ->
                                            a.contains(login)
                                                    || a.contains(
                                                            "user@"
                                                                    + f.accounts.get(login)
                                                                    + ".service"))
                            .filter(a -> !a.getFirst().endsWith("/getent"))
                            .toList();
            // The last step is the look after the manager's stop: the hold returns only once it
            // answers inactive.
            assertThat(steps).hasSize(9);
            assertThat(steps.get(0)).contains("hold-starts", "down");
            assertThat(steps.get(1)).containsExactly("loginctl", "enable-linger", login);
            assertThat(steps.get(2))
                    .containsExactly(
                            "systemctl", "start", "user@" + f.accounts.get(login) + ".service");
            assertThat(steps.get(3)).containsSequence("porelo", "task", "stop", "--all");
            assertThat(steps.get(3)).containsSequence("runuser", "-u", login);
            assertThat(steps.get(4)).contains("hold-starts", "down");
            assertThat(steps.get(5)).containsExactly("loginctl", "disable-linger", login);
            assertThat(steps.get(6)).contains("systemctl", "show");
            assertThat(steps.get(7))
                    .containsExactly(
                            "systemctl", "stop", "user@" + f.accounts.get(login) + ".service");
            assertThat(steps.get(8))
                    .containsExactly(
                            "systemctl", "is-active", "user@" + f.accounts.get(login) + ".service");
            assertThat(f.holds.get(login)).containsExactly("down");
        }
        assertThat(f.linger).isEmpty();
    }

    // One failed stop or read-back cannot be hidden by later persons' success.
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"stop", "rehold"})
    void aFailedStopOrReholdNamesThePersonAndStillCleansUp(String fault) throws Exception {
        f.before =
                argv -> {
                    if (fault.equals("rehold")
                            && argv.contains("stop")
                            && argv.contains("--all")
                            && argv.contains("bob")) f.holdFailing.add("bob");
                };
        f.override =
                argv ->
                        argv.contains("bob")
                                        && argv.contains("stop")
                                        && argv.contains("--all")
                                        && fault.equals("stop")
                                ? new HostPrograms.Result(70, "")
                                : null;

        final var answer = run("starts", "hold");

        assertThat(answer.code()).isEqualTo(1);
        assertThat(answer.err()).contains("porelo-host: starts hold: bob:");
        assertThat(f.commands)
                .contains(
                        List.of("loginctl", "disable-linger", "bob"),
                        List.of("systemctl", "stop", "user@" + f.accounts.get("bob") + ".service"));
        assertThat(f.commands).anyMatch(a -> a.contains("charlie") && a.contains("--all"));
    }

    private long looks(String login) {
        return f.commands.stream()
                .filter(
                        a ->
                                a.equals(
                                        List.of(
                                                "systemctl",
                                                "is-active",
                                                "user@" + f.accounts.get(login) + ".service")))
                .count();
    }

    // Harm: the person's first command after the down's hold finds their runtime half torn down
    // (its RunRoot not writable, no OCI runtime), because the hold returned while their manager
    // and the runtime directory it brought were still going.
    @Test
    void aHoldReturnsOnlyOnceEachStoppedManagerAndTheRuntimeItBroughtAreGone() throws Exception {
        final String unit = "user@" + f.accounts.get("bob") + ".service";
        final Path bob = f.path("/run/user/" + f.accounts.get("bob"));
        final Path alice = f.path("/run/user/" + f.accounts.get("alice"));
        Files.createDirectories(alice);
        final var looked = new java.util.concurrent.atomic.AtomicInteger();
        f.before =
                argv -> {
                    if (argv.equals(List.of("systemctl", "start", unit))) {
                        Files.createDirectories(bob);
                    }
                    if (argv.equals(List.of("systemctl", "is-active", unit))
                            && looked.incrementAndGet() == 4) {
                        Files.delete(bob);
                    }
                };
        f.override =
                argv ->
                        argv.equals(List.of("systemctl", "is-active", unit)) && looked.get() <= 2
                                ? new HostPrograms.Result(3, "deactivating\n")
                                : null;

        final var answer = run("starts", "hold");

        assertThat(answer.code()).as(answer.err()).isZero();
        assertThat(bob).as("the runtime the hold's manager brought is gone again").doesNotExist();
        assertThat(looks("bob")).as("looked at until inactive and its runtime gone").isEqualTo(4);
        assertThat(f.commands.indexOf(List.of("systemctl", "is-active", unit)))
                .as("looked at only after the stop")
                .isGreaterThan(f.commands.lastIndexOf(List.of("systemctl", "stop", unit)));
        assertThat(alice).as("a runtime there before the hold stays").exists();
        assertThat(looks("alice")).as("an inactive manager is looked at once").isEqualTo(1);
    }

    // Harm: a person whose manager or runtime never goes is left half torn down while the down
    // goes on as though their state were as before.
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"manager", "runtime"})
    void aHeldPersonNotSettledByTheScaledDeadlineIsNamedWithExitOne(String left) throws Exception {
        final String unit = "user@" + f.accounts.get("bob") + ".service";
        final Path bob = f.path("/run/user/" + f.accounts.get("bob"));
        f.before =
                argv -> {
                    if (left.equals("runtime")
                            && argv.equals(List.of("systemctl", "start", unit))) {
                        Files.createDirectories(bob);
                    }
                };
        f.override =
                argv ->
                        left.equals("manager")
                                        && argv.equals(List.of("systemctl", "is-active", unit))
                                ? new HostPrograms.Result(0, "active\n")
                                : null;
        final var limits = org.fuin.porelo.wire.LimitFactors.parse("machines=0.1,polling=0.1");
        final var err = new StringWriter();
        final long started = System.nanoTime();

        final int code =
                new HostStarts(
                                f.host,
                                f.runtime.limited(limits).until(f.clock, f.now.plusSeconds(300)),
                                f.clock)
                        .hold(new PrintWriter(f.journal), new PrintWriter(err, true));

        final var took = java.time.Duration.ofNanos(System.nanoTime() - started);
        assertThat(code).as(err.toString()).isEqualTo(1);
        assertThat(err.toString())
                .contains(
                        "porelo-host: starts hold: bob: ",
                        left.equals("manager")
                                ? "the user manager of bob (" + unit + ") is still active"
                                : "/run/user/" + f.accounts.get("bob") + " of bob is still there")
                .doesNotContain("alice", "charlie");
        assertThat(took)
                .as("waited the whole deadline, scaled by the machines factor")
                .isGreaterThanOrEqualTo(limits.machines(HostRevocations.SETTLE));
        assertThat(looks("bob")).as("looked at again, not once").isGreaterThan(1);
    }

    // Release must not wait for every task stop, nor may a late re-hold undo that release.
    @Test
    void releaseDuringTheStopsDoesNotWaitAndTheReholdDoesNotRestoreDown() throws Exception {
        final var stopping = new java.util.concurrent.CountDownLatch(1);
        final var proceed = new java.util.concurrent.CountDownLatch(1);
        f.before =
                argv -> {
                    if (argv.contains("--all") && argv.contains("alice")) {
                        stopping.countDown();
                        try {
                            if (!proceed.await(5, java.util.concurrent.TimeUnit.SECONDS))
                                throw new IOException("the test did not release its stop");
                        } catch (InterruptedException ex) {
                            Thread.currentThread().interrupt();
                            throw new IOException(ex);
                        }
                    }
                };
        try (var executor = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            final var holding = executor.submit(() -> run("starts", "hold"));
            try {
                assertThat(stopping.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
                final var released =
                        executor.submit(() -> run("starts", "release"))
                                .get(2, java.util.concurrent.TimeUnit.SECONDS);
                assertThat(released.code()).as(released.err()).isZero();
                assertThat(f.path(HostStarts.DOWN_FILE)).doesNotExist();
            } finally {
                proceed.countDown();
            }
            assertThat(holding.get(5, java.util.concurrent.TimeUnit.SECONDS).code()).isZero();
        }
        assertThat(f.holds).as("release wins over the stop's later read-back").isEmpty();
    }

    private void remove() {
        f.answer.put("projects", List.of());
        f.next("b");
    }

    private void readmit(Map<String, Object> project) {
        f.answer.put("projects", List.of(project));
        f.next("c");
    }

    private boolean locked(String login) {
        return new HostRecords(f.host).read().get(login).locked();
    }

    // Harm: a locked person stays held after they are admitted again, or is marked admitted
    // while the host still holds them.
    @Test
    void anAdmissionTakesTheLockBeforeTheRecordSaysAdmitted() throws Exception {
        final var project = f.project();
        f.run();
        remove();
        f.run();
        assertThat(f.holds)
                .as("the lock held the members it locked")
                .containsEntry("bob", List.of("lock"));
        final List<Boolean> lockedAtTheLift = new ArrayList<>();
        f.before =
                argv -> {
                    if (argv.contains("release-starts") && argv.contains("bob")) {
                        lockedAtTheLift.add(locked("bob"));
                    }
                };
        readmit(project);

        f.run();

        assertThat(locked("bob")).isFalse();
        assertThat(lockedAtTheLift)
                .as("lifted while the record still said locked")
                .containsExactly(true);
        assertThat(f.holds)
                .as("nothing holds the persons admitted again")
                .doesNotContainKeys("bob", "charlie");
    }

    // Harm: a person held at a down, locked during it and admitted after it stays held, or the
    // release lets a locked person go.
    @Test
    void aPersonHeldAtTheDownLockedBeforeTheReleaseAndAdmittedAfterItIsNotHeld() throws Exception {
        final var project = f.project();
        f.run();
        assertThat(run("starts", "hold").code()).isZero();
        final var records = new HostRecords(f.host).read();
        new HostRevocations(f.host, bounded())
                .lock("bob", Objects.requireNonNull(records.get("bob")), records);
        assertThat(f.holds.get("bob")).containsExactly("lock", "down");

        assertThat(run("starts", "release").code()).isZero();
        assertThat(f.holds.get("bob")).as("the release leaves the lock").containsExactly("lock");
        readmit(project);
        f.run();

        assertThat(f.holds).doesNotContainKey("bob");
    }

    // Harm: an admission during a down lets the person's starts go before the host is up.
    @Test
    void anAdmissionDuringADownTakesTheLockAndKeepsTheDown() throws Exception {
        f.run();
        remove();
        f.run();
        assertThat(run("starts", "hold").code()).isZero();
        assertThat(f.holds.get("bob"))
                .as("a finished lock is left to its own reason")
                .containsExactly("lock");
        new HostStarts(f.host, bounded(), f.clock)
                .admit(
                        "bob",
                        () -> {
                            record("bob", "member=alpha project-admin\n", false, false);
                            return Boolean.TRUE;
                        });

        assertThat(locked("bob")).isFalse();
        assertThat(f.holds.get("bob")).containsExactly("down");
        assertThat(f.commands)
                .as("one write swaps them")
                .anySatisfy(
                        argv ->
                                assertThat(argv)
                                        .contains("bob")
                                        .containsSequence(
                                                "release-starts", "lock", "--hold", "down"));
    }

    // Harm: an admission whose lift failed leaves the record admitted while the hold says locked,
    // or the person admitted without anything having been lifted.
    @Test
    void anAdmissionWhoseLiftFailsLeavesThePersonLockedForTheNextFollow() throws Exception {
        final var project = f.project();
        f.run();
        remove();
        f.run();
        readmit(project);
        f.holdFailing.add("bob");

        catchThrowable(() -> f.run());

        assertThat(locked("bob")).as("the record stays locked").isTrue();
        assertThat(locked("charlie")).as("another person is admitted all the same").isFalse();

        f.holdFailing.clear();
        f.next("d");
        f.run();
        assertThat(locked("bob")).as("the next follow admits").isFalse();
        assertThat(f.holds).doesNotContainKey("bob");
    }

    // A newly admitted account must be held before any step starts its manager.
    @Test
    void aPersonNewlyAdmittedDuringADownIsHeld() throws Exception {
        assertThat(run("starts", "hold").code()).isZero();
        f.accounts.put("dora", 4242L);

        new HostStarts(f.host, bounded(), f.clock).due("dora", false);

        assertThat(f.holds.get("dora")).containsExactly("down");
    }

    // Harm: a down's hold waits forever on another run of the host's program.
    @Test
    void aHoldWhoseLockIsTakenEndsWithinItsDeadlineAndChangesNobody() throws Exception {
        final var taken = new java.util.concurrent.CountDownLatch(1);
        final var done = new java.util.concurrent.CountDownLatch(1);
        final Thread other =
                Thread.ofPlatform()
                        .start(
                                () -> {
                                    try {
                                        new HostStarts(f.host, f.runtime, f.clock)
                                                .serialized(
                                                        () -> {
                                                            taken.countDown();
                                                            try {
                                                                done.await();
                                                            } catch (InterruptedException ex) {
                                                                Thread.currentThread().interrupt();
                                                            }
                                                            return Boolean.TRUE;
                                                        });
                                    } catch (IOException ex) {
                                        taken.countDown();
                                    }
                                });
        try {
            assertThat(taken.await(30, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            final long start = System.nanoTime();

            final var held = run("starts", "hold");

            assertThat(held.code()).isEqualTo(1);
            assertThat(held.err()).contains("porelo-host: starts hold: the host's starts lock");
            assertThat(held.out()).isEmpty();
            assertThat((System.nanoTime() - start) / 1_000_000_000L).isLessThan(30);
        } finally {
            done.countDown();
            other.join(30_000);
        }
        assertThat(f.holds).as("nobody's hold changed").isEmpty();
        assertThat(f.path(HostStarts.DOWN_FILE)).doesNotExist();
    }
}
